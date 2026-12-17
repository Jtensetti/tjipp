package se.folkidentitet.tjipp;

import org.json.JSONObject;
import org.junit.Test;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

public class LabWalletTest {
    static final String ORIGIN="https://lab.example.test:8765", ID="1".repeat(64), CHALLENGE="2".repeat(64);
    static final String DATA="{\"action\":\"snapshot\",\"challengeId\":\""+CHALLENGE
        +"\",\"code\":null,\"credentialId\":\""+ID+"\",\"expiresAt\":160,\"origin\":\""+ORIGIN
        +"\",\"purpose\":null,\"relyingParty\":null,\"requestId\":null,\"version\":1}";
    private JSONObject challenge(String raw) throws Exception {
        return new JSONObject().put("id",CHALLENGE).put("signingInput",Enrollment.b64(raw.getBytes(UTF_8)));
    }
    @Test public void separateActionsAndConsumeOnce() throws Exception {
        LabWallet w=new LabWallet(ORIGIN,ID,false);
        assertEquals("snapshot",w.request().get("action"));
        assertArrayEquals(DATA.getBytes(UTF_8),w.validate(challenge(DATA),100));
        assertEquals(CHALLENGE,w.execute(new byte[]{1},120).get("challengeId"));
        assertThrows(IllegalStateException.class,()->w.execute(new byte[]{1},121));
        assertThrows(IllegalArgumentException.class,()->new LabWallet(ORIGIN,ID,true).validate(challenge(DATA),100));
    }
    @Test public void rejectAmbiguityAndMismatches() {
        for (String text:new String[]{DATA.replace("snapshot","approve"),DATA.replace("lab.","other."),
            DATA.replace(ID,"3".repeat(64)),DATA.replace(CHALLENGE,"4".repeat(64)),
            DATA.replace("{","{\"action\":\"sign\","),DATA.replace("160","99"),DATA.replace("160","500")})
            assertThrows(IllegalArgumentException.class,()->new LabWallet(ORIGIN,ID,false).validate(challenge(text),100));
    }
    @Test public void revokeRequiresServerConfirmation() throws Exception {
        LabWallet w=new LabWallet(ORIGIN,ID,true);
        w.validate(challenge(DATA.replace("snapshot","revoke")),100);
        w.execute(new byte[]{1},101);
        JSONObject reply=new JSONObject().put("environment","PRIVATE_PILOT").put("legalIdentityIssued",false)
            .put("credentialId",ID).put("state","PENDING_REVIEW");
        assertThrows(IllegalStateException.class,()->w.state(reply));
        assertEquals("Test-ID spärrat",w.state(reply.put("state","REVOKED")));
    }
}
