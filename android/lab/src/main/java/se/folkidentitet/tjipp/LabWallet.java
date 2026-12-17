package se.folkidentitet.tjipp;

import java.util.Base64;
import org.json.JSONObject;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Only the two holder operations supported in the private enrollment lab. */
final class LabWallet {
    private final String origin, credential, action;
    private String challenge;
    private long expiry;
    private boolean sent;

    LabWallet(String origin,String credential,boolean revoke) {
        this.origin=origin;
        this.credential=credential;
        action=revoke ? "revoke" : "snapshot";
        if (!credential.matches("[0-9a-f]{64}")) throw new IllegalArgumentException();
    }

    JSONObject request() throws Exception {
        return new JSONObject().put("action",action).put("credentialId",credential).put("requestId",JSONObject.NULL);
    }

    byte[] validate(JSONObject result,long now) throws Exception {
        if (challenge!=null || !(result.get("id") instanceof String id) || !id.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException();
        byte[] raw=Base64.getDecoder().decode(result.getString("signingInput"));
        if (raw.length>2048) throw new IllegalArgumentException();
        String text=new String(raw,UTF_8);
        long end;
        try { end=new JSONObject(text).getLong("expiresAt"); }
        catch (org.json.JSONException invalid) { throw new IllegalArgumentException(invalid); }
        // Server JSON is sorted and compact. Require exact bytes, including all nulls.
        String expected="{\"action\":\""+action+"\",\"challengeId\":\""+id+"\",\"code\":null,\"credentialId\":\""
            +credential+"\",\"expiresAt\":"+end+",\"origin\":\""+origin+"\",\"purpose\":null,"
            +"\"relyingParty\":null,\"requestId\":null,\"version\":1}";
        if (!expected.equals(text) || end<=now || end>now+90) throw new IllegalArgumentException();
        challenge=id;
        expiry=end;
        return raw;
    }

    JSONObject execute(byte[] signature,long now) throws Exception {
        if (sent || challenge==null || now>=expiry) throw new IllegalStateException();
        sent=true;
        return new JSONObject().put("challengeId",challenge).put("signature",Enrollment.b64(signature));
    }

    String state(JSONObject response) throws Exception {
        if (!sent || !credential.equals(response.get("credentialId"))
                || !"PRIVATE_PILOT".equals(response.get("environment"))
                || !Boolean.FALSE.equals(response.get("legalIdentityIssued")))
            throw new IllegalArgumentException();
        String status=response.getString("state");
        if ("revoke".equals(action) && !"REVOKED".equals(status)) throw new IllegalStateException();
        return switch (status) {
            case "PENDING_REVIEW" -> "Inväntar granskning";
            case "REVOKED" -> "Test-ID spärrat";
            case "EXPIRED" -> "Test-ID har gått ut";
            default -> throw new IllegalArgumentException();
        };
    }
}
