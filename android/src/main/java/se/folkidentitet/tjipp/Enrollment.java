package se.folkidentitet.tjipp;

import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Session bindings shared by the UI and the protocol tests. */
final class Enrollment {
    private enum Stage { NEW, PROOF, CHOICE, DOCUMENT, RELAY, CAPTURE, FAILED, FINISHED }
    private boolean manual;
    private Stage stage = Stage.NEW;
    private String id, nonce, chipToken, publicKey, credentialId, documentExpiry;
    private final Set<String> seen = new HashSet<>();

    static String b64(byte[] value) { return Base64.getEncoder().encodeToString(value); }
    static byte[] bytes(JSONObject value) {
        return Objects.requireNonNull(value.toString()).getBytes(StandardCharsets.UTF_8);
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("Invalid enrollment response");
    }
    private String fresh(JSONObject response,String key) throws Exception {
        Object value = response.get(key);
        require(value instanceof String && ((String)value).matches("[a-zA-Z0-9_-]{43}"));
        require(seen.add((String)value));
        return (String)value;
    }
    private void bound(Stage expected,JSONObject response) throws Exception {
        require(stage == expected && id.equals(response.get("id")));
    }

    String start(JSONObject response) throws Exception {
        require(stage == Stage.NEW);
        id = fresh(response,"id");
        String challenge = fresh(response,"challenge");
        stage = Stage.PROOF;
        return challenge;
    }

    JSONObject proof(byte[] spki,byte[][] chain,byte[] signature) throws Exception {
        require(stage == Stage.PROOF && publicKey == null);
        JSONArray certs = new JSONArray();
        for (byte[] cert : chain) certs.put(b64(cert));
        publicKey = b64(spki);
        credentialId = KeyFormat.id(spki);
        return new JSONObject().put("id",id).put("platform","android")
            .put("certificateChain",certs).put("devicePublicKey",publicKey).put("proof",b64(signature));
    }

    byte[] choice(JSONObject response,String receipt,JSONObject acceptance) throws Exception {
        bound(Stage.PROOF,response);
        require(publicKey != null && receipt.matches("[0-9a-f]{64}"));
        manual = Boolean.TRUE.equals(acceptance.opt("manualReview"));
        require(Boolean.TRUE.equals(acceptance.opt("termsAccepted")));
        if (manual) require(Boolean.FALSE.equals(acceptance.opt("biometricsAccepted")));
        else require(!acceptance.has("manualReview") && Boolean.TRUE.equals(acceptance.opt("biometricsAccepted")));
        nonce = fresh(response,"nonce");
        stage = Stage.CHOICE;
        return bytes(new JSONObject().put("id",id).put("nonce",nonce).put("receipt",receipt)
            .put("devicePublicKey",publicKey).put("acceptance",acceptance));
    }

    JSONObject signed(byte[] payload,byte[] signature) throws Exception {
        require(stage == Stage.CHOICE || stage == Stage.DOCUMENT || stage == Stage.CAPTURE);
        JSONObject request = new JSONObject().put("id",id).put("payload",b64(payload))
            .put("assertion",b64(signature));
        if (stage == Stage.CHOICE) request.put("deviceProof",b64(signature));
        return request;
    }

    void accepted(JSONObject response,String receipt) throws Exception {
        bound(Stage.CHOICE,response);
        require(receipt.equals(response.get("receipt")));
        nonce = fresh(response,"nonce");
        stage = Stage.DOCUMENT;
    }

    byte[] document(JSONObject data) throws Exception { return document(data, false, null); }

    byte[] document(JSONObject data, boolean sharePortrait, String expiry) throws Exception {
        require(stage == Stage.DOCUMENT);
        JSONObject body = new JSONObject().put("id",id).put("nonce",nonce).put("devicePublicKey",publicKey);
        require(!sharePortrait || !manual);
        if (sharePortrait) body.put("meetingPortrait", true);
        for (String field : new String[]{"sod","dg1","dg2","dg14"}) {
            Object value = data.get(field);
            require(value instanceof String && !((String)value).isEmpty());
            body.put(field,value);
        }
        byte[] payload = bytes(body);
        require(payload.length <= 3_000_000);
        // The reader has matched this MRZ date with DG1. Keep it local to this attempt.
        documentExpiry = expiry;
        return payload;
    }

    void chip(JSONObject response) throws Exception {
        bound(Stage.DOCUMENT,response);
        require("command".equals(response.get("type")) && Integer.valueOf(0).equals(response.get("sequence")));
        chipToken = fresh(response,"chipToken");
        stage = Stage.RELAY;
    }

    JSONObject cancel() {
        if (chipToken == null || stage == Stage.FINISHED || stage == Stage.FAILED) return null;
        try { return new JSONObject().put("id",id).put("chipToken",chipToken); }
        catch (Exception invalid) { return null; }
    }

    List<String> capture(JSONObject response) throws Exception {
        bound(Stage.RELAY,response);
        require("verified".equals(response.get("type")) && Integer.valueOf(3).equals(response.get("frameCount")));
        JSONArray poses = response.getJSONArray("poses");
        require(manual ? Boolean.TRUE.equals(response.opt("manualReview")) : !response.has("manualReview"));
        require(poses.length() == 3);
        List<String> order = Arrays.asList(poses.getString(0),poses.getString(1),poses.getString(2));
        require(order.containsAll(Arrays.asList("front","left","right")));
        nonce = fresh(response,"nonce");
        stage = Stage.CAPTURE;
        return order;
    }

    byte[] frames(List<byte[]> images) throws Exception {
        require(stage == Stage.CAPTURE && images.size() == 3);
        JSONArray frames = new JSONArray();
        for (byte[] image : images) {
            require(image.length > 0 && image.length <= 2_000_000);
            frames.put(b64(image));
        }
        return bytes(new JSONObject().put("id",id).put("nonce",nonce).put("frames",frames));
    }

    String credential() {
        require(stage == Stage.FINISHED);
        return credentialId;
    }

    boolean finish(JSONObject response) throws Exception {
        return finish(response, Api.publicService(), System.currentTimeMillis() / 1000);
    }

    boolean finish(JSONObject response, boolean production, long now) throws Exception {
        require(stage == Stage.CAPTURE);
        stage = Stage.FAILED;
        for (String field : new String[]{"checksPassed","androidKeyAttestation","passiveAuthentication"})
            require(Boolean.TRUE.equals(response.get(field)));
        boolean active = production && !manual;
        require(Boolean.valueOf(active).equals(response.get("issuanceEnabled"))
                && "SERVER_VERIFIED_CA".equals(response.get("chipAuthentication")));
        if (manual) require(Boolean.TRUE.equals(response.opt("manualReview"))
                && "NOT_PERFORMED".equals(response.get("poseCheck")));
        else require(!response.has("manualReview") && "PASSED".equals(response.get("poseCheck")));
        JSONObject credential = response.getJSONObject("credential");
        require(credentialId.equals(credential.get("id")));
        if (active) {
            long end = Holder.timestamp(credential, "expiresAt");
            require("ACTIVE".equals(credential.get("state")) && end > now);
            require(Holder.lastDocumentDay(end).format(DateTimeFormatter.ofPattern("yyMMdd", Locale.ROOT))
                .equals(documentExpiry));
        } else {
            require("PENDING_REVIEW".equals(credential.get("state")));
        }
        stage = Stage.FINISHED;
        return active;
    }
}
