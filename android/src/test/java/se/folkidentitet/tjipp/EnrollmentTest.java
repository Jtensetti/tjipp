package se.folkidentitet.tjipp;

import java.util.Arrays;
import java.util.Base64;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class EnrollmentTest {
    private static final long END = java.time.Instant.parse("2030-05-16T22:00:00Z").getEpochSecond();
    private static final String SESSION="s".repeat(43), RECEIPT="b".repeat(64);
    private static final byte[] KEY={8,7,6};
    private final Enrollment flow=new Enrollment();

    private JSONObject bound() throws Exception { return new JSONObject().put("id",SESSION); }

    private void attest() throws Exception {
        assertEquals("a".repeat(43),flow.start(bound().put("challenge","a".repeat(43))));
        JSONObject proof=flow.proof(KEY,new byte[][]{{3},{4}},new byte[]{5});
        assertEquals("android",proof.get("platform"));
        assertEquals(Enrollment.b64(KEY),proof.get("devicePublicKey"));
        assertEquals(2,proof.getJSONArray("certificateChain").length());
        assertFalse(proof.has("keyId"));
    }

    private void choice() throws Exception { choice(false); }

    private void choice(boolean manual) throws Exception {
        attest();
        JSONObject accept=new JSONObject().put("termsAccepted",true).put("biometricsAccepted",!manual);
        if (manual) accept.put("manualReview",true);
        byte[] raw=flow.choice(bound().put("nonce","n".repeat(43)),RECEIPT,accept);
        JSONObject request=flow.signed(raw,new byte[]{9});
        assertEquals(request.get("assertion"),request.get("deviceProof"));
        assertArrayEquals(raw,Base64.getDecoder().decode(request.getString("payload")));
    }

    private void relay() throws Exception { relay(false); }

    private void relay(boolean manual) throws Exception {
        choice(manual);
        flow.accepted(bound().put("receipt",RECEIPT).put("nonce","d".repeat(43)),RECEIPT);
        JSONObject files=new JSONObject();
        for (String field:new String[]{"dg1","dg2","dg14","sod"}) files.put(field,"YQ==");
        // The signed DG1, never a client-provided type, determines what the server verifies.
        files.put("documentType","SWEDISH_NATIONAL_ID");
        JSONObject document=flow.signed(flow.document(files,false,"300516"),new byte[]{6});
        assertFalse(document.has("deviceProof"));
        JSONObject body=new JSONObject(new String(Base64.getDecoder().decode(document.getString("payload")),UTF_8));
        assertFalse(body.has("documentType"));
        assertEquals("d".repeat(43),body.get("nonce"));
        assertEquals(Enrollment.b64(KEY),body.get("devicePublicKey"));
        flow.chip(bound().put("type","command").put("sequence",0).put("chipToken","t".repeat(43)));
        assertEquals(SESSION,flow.cancel().get("id"));
    }

    private JSONObject verified() throws Exception {
        return bound().put("type","verified").put("nonce","p".repeat(43)).put("frameCount",3)
            .put("poses",new JSONArray().put("left").put("right").put("front"));
    }

    private JSONObject result() throws Exception {
        relay();
        assertEquals("left",flow.capture(verified()).get(0));
        JSONObject request=flow.signed(flow.frames(Arrays.asList(new byte[]{1},new byte[]{2},new byte[]{3})),new byte[]{7});
        assertFalse(request.has("deviceProof"));
        return new JSONObject().put("checksPassed",true).put("androidKeyAttestation",true)
            .put("passiveAuthentication",true).put("chipAuthentication","SERVER_VERIFIED_CA")
            .put("poseCheck","PASSED").put("issuanceEnabled",false)
            .put("credential",new JSONObject().put("id",KeyFormat.id(KEY)).put("state","PENDING_REVIEW"));
    }

    @Test public void legacyModeAcceptsOnlyPendingAndStopsOnce() throws Exception {
        JSONObject valid=result();
        assertFalse(flow.finish(valid,false,1));
        assertNull(flow.cancel());
        assertThrows(IllegalArgumentException.class,()->flow.finish(valid));
    }
    @Test public void rejectsActiveCredential() throws Exception {
        JSONObject active=result();
        active.getJSONObject("credential").put("state","ACTIVE");
        assertThrows(IllegalArgumentException.class,()->flow.finish(active));
    }
    @Test public void rejectsOtherKey() throws Exception {
        JSONObject wrong=result();
        wrong.getJSONObject("credential").put("id",RECEIPT);
        assertThrows(IllegalArgumentException.class,()->flow.finish(wrong));
    }
    @Test public void rejectsMissingAndroidCheck() throws Exception {
        JSONObject wrong=result().put("androidKeyAttestation","true").put("appAttest",true);
        assertThrows(IllegalArgumentException.class,()->flow.finish(wrong));
    }
    @Test public void rejectsSessionReceiptOrNonceMismatch() throws Exception {
        choice();
        JSONObject ok=bound().put("nonce","d".repeat(43)).put("receipt",RECEIPT);
        assertThrows(IllegalArgumentException.class,()->flow.accepted(ok,"c".repeat(64)));
        assertThrows(IllegalArgumentException.class,()->flow.accepted(ok.put("id","q".repeat(43)),RECEIPT));
        assertThrows(IllegalArgumentException.class,()->flow.accepted(ok.put("id",SESSION).put("nonce","n".repeat(43)),RECEIPT));
        assertThrows(IllegalArgumentException.class,()->flow.document(new JSONObject()));
    }
    @Test public void rejectsPoseRepeatsAndSessionSwap() throws Exception {
        relay();
        assertThrows(IllegalArgumentException.class,()->flow.capture(verified().put("id","x".repeat(43))));
        assertThrows(IllegalArgumentException.class,()->flow.capture(verified()
            .put("poses",new JSONArray().put("left").put("left").put("right"))));
        assertThrows(IllegalArgumentException.class,()->flow.capture(verified().put("nonce","n".repeat(43))));
    }
    @Test public void productionRequiresMatchingActiveUnexpiredCredential() throws Exception {
        JSONObject active=result().put("issuanceEnabled",true);
        active.getJSONObject("credential").put("state","ACTIVE").put("expiresAt",END);
        assertTrue(flow.finish(active,true,END-1));
        assertEquals(KeyFormat.id(KEY),flow.credential());
    }

    @Test public void expiredApprovalDoesNotSaveAKey() throws Exception {
        JSONObject active=result().put("issuanceEnabled",true);
        active.getJSONObject("credential").put("state","ACTIVE").put("expiresAt",END);
        assertThrows(IllegalArgumentException.class,()->flow.finish(active,true,END));
        assertThrows(IllegalArgumentException.class,flow::credential);
    }

    @Test public void activeResponseMustMatchTheDateReadFromTheChip() throws Exception {
        JSONObject active=result().put("issuanceEnabled",true);
        active.getJSONObject("credential").put("state","ACTIVE").put("expiresAt",END + 86400);
        assertThrows(IllegalArgumentException.class,()->flow.finish(active,true,END-1));
        assertThrows(IllegalArgumentException.class,flow::credential);
    }

    @Test public void activeResponseMustEndAtMidnightInSweden() throws Exception {
        JSONObject active=result().put("issuanceEnabled",true);
        active.getJSONObject("credential").put("state","ACTIVE").put("expiresAt",END-1);
        assertThrows(IllegalArgumentException.class,()->flow.finish(active,true,END-2));
        assertThrows(IllegalArgumentException.class,flow::credential);
    }

    @Test public void productionNeverFallsBackToReviewAfterAutomaticChoice() throws Exception {
        JSONObject pending=result();
        assertThrows(IllegalArgumentException.class,()->flow.finish(pending,true,1));
    }

    @Test public void manualChoiceCannotBeSwitchedToAutomation() throws Exception {
        relay(true);
        assertThrows(IllegalArgumentException.class,()->flow.capture(verified()));
    }

    @Test public void automaticChoiceCannotBeSwitchedToManual() throws Exception {
        relay();
        assertThrows(IllegalArgumentException.class,()->flow.capture(verified().put("manualReview",true)));
    }

    private JSONObject manualResult() throws Exception {
        relay(true);
        assertEquals(3,flow.capture(verified().put("manualReview",true)).size());
        assertThrows(IllegalArgumentException.class,()->flow.frames(java.util.Collections.emptyList()));
        byte[] bytes=flow.frames(Arrays.asList(new byte[]{1},new byte[]{2},new byte[]{3}));
        JSONObject data=new JSONObject(new String(bytes,UTF_8));
        assertEquals(3,data.getJSONArray("frames").length());
        assertFalse(data.has("manualReview"));
        return new JSONObject().put("checksPassed",true).put("androidKeyAttestation",true)
            .put("passiveAuthentication",true).put("chipAuthentication","SERVER_VERIFIED_CA")
            .put("poseCheck","NOT_PERFORMED").put("manualReview",true).put("issuanceEnabled",false)
            .put("credential",new JSONObject().put("id",KeyFormat.id(KEY)).put("state","PENDING_REVIEW"));
    }

    @Test public void threeManualPicturesNeverImplyActivation() throws Exception {
        JSONObject result=manualResult();
        assertFalse(flow.finish(result,true,1));
        assertEquals(KeyFormat.id(KEY),flow.credential());
    }

    @Test public void manualAnswerCannotClaimAnAutomaticCheck() throws Exception {
        JSONObject wrong=manualResult().put("poseCheck","PASSED");
        assertThrows(IllegalArgumentException.class,()->flow.finish(wrong,true,1));
    }

    @Test public void cannotPairDefaultBuild() {
        if (!Api.configured())
            assertThrows(IllegalArgumentException.class,()->new Api("x".repeat(43)));
        assertThrows(IllegalArgumentException.class,()->new Api("x".repeat(42)));
        assertThrows(IllegalArgumentException.class,()->new Api("x".repeat(43)+"\n"));
    }
}
