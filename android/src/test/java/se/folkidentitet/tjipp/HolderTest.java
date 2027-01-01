package se.folkidentitet.tjipp;

import android.net.Uri;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk={28,35})
public class HolderTest {
    private static final String ORIGIN = "https://api.example.se", ID = "a".repeat(64), REQ = "b".repeat(64), CH = "c".repeat(64);
    private static final long NOW = 940;
    private static final Holder.Request LOGIN = new Holder.Request(REQ, "Åre kommun", "Logga in", "123456", 1200, null, null);

    // Byte for byte what the server's json.dumps(sort_keys=True, separators=(',', ':')) produces.
    private static String envelope(String action, String relyingParty) {
        return "{\"action\":\"" + action + "\",\"challengeId\":\"" + CH + "\",\"code\":\"123456\",\"credentialId\":\"" + ID
            + "\",\"expiresAt\":1000,\"origin\":\"" + ORIGIN + "\",\"purpose\":\"Logga in\",\"relyingParty\":\"" + relyingParty
            + "\",\"requestId\":\"" + REQ + "\",\"version\":1}";
    }
    private static JSONObject challenge(String body) throws Exception {
        return new JSONObject().put("id", CH).put("signingInput", Base64.getEncoder().encodeToString(body.getBytes(UTF_8)));
    }

    @Test public void signsOnlyWhatWasShown() throws Exception {
        String raw = envelope("approve", "\\u00c5re kommun");
        var op = new Holder.Operation(ORIGIN, ID, "approve", LOGIN, null);
        assertArrayEquals(raw.getBytes(UTF_8), op.validate(challenge(raw), NOW));
        for (String changed : new String[]{envelope("approve", "Annan kommun"), envelope("reject", "\\u00c5re kommun"),
                raw.replace(ORIGIN, "https://evil.example"), raw.replace("\"version\":1", "\"version\":2"),
                raw.replace("\"version\":1}", "\"version\":1,\"extra\":true}"), raw.replace("\"code\":\"123456\"", "\"code\":\"654321\""),
                raw.replace("\"expiresAt\":1000", "\"expiresAt\":1100"), raw.replace("\"version\":1}", "\"version\":1,\"version\":1}")})
            assertThrows(Exception.class, () -> new Holder.Operation(ORIGIN, ID, "approve", LOGIN, null).validate(challenge(changed), NOW));
        assertThrows(IllegalArgumentException.class, () -> op.validate(challenge(raw), NOW));
    }

    @Test public void loginAndSignatureCannotBeSwapped() {
        var signing = new Holder.Request(REQ, "Bank", "Skriv under avtal", "123456", 1200, "Jag godkänner avtalet.", null);
        assertThrows(IllegalArgumentException.class, () -> new Holder.Operation(ORIGIN, ID, "approve", signing, null));
        assertThrows(IllegalArgumentException.class, () -> new Holder.Operation(ORIGIN, ID, "sign", LOGIN, null));
        assertThrows(IllegalArgumentException.class, () -> new Holder.Operation(ORIGIN, ID, "approve", null, null));
        assertThrows(IllegalArgumentException.class, () -> new Holder.Operation(ORIGIN, ID, "inspect", null, "x"));
    }

    @Test public void codeTranscriptMatchesServer() throws Exception {
        byte[] raw = "{\"a\":1}".getBytes(UTF_8), nonce = new byte[32];
        for (int i = 0; i < 32; i++) nonce[i] = (byte) i;
        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        assertEquals("f5c8e135fc3c2a5542b3d6d5c4fb42d20fffc3637732490e01507058ece9198f",
            HexFormat.of().formatHex(sha.digest(Holder.Operation.codeBytes(raw, nonce, "135790", null))));
        assertEquals("a3a68c6034271f5d818e77807c6c3e3bca18ba602e1693117f83dc21521fec07",
            HexFormat.of().formatHex(sha.digest(Holder.Operation.codeBytes(raw, nonce, "135790", "482916"))));
        assertThrows(IllegalArgumentException.class, () -> Holder.Operation.codeBytes(raw, nonce, "12345", null));
    }

    @Test public void weakCodesMatchServer() {
        for (String weak : new String[]{"111111", "123456", "654321", "121212", "123123", "909090", "12345a"})
            assertTrue(weak, Holder.weakCode(weak));
        for (String fine : new String[]{"112233", "482916", "135790"}) assertFalse(fine, Holder.weakCode(fine));
    }

    private static JSONObject snapshot() throws Exception {
        byte[] jpeg = {(byte) 0xff, (byte) 0xd8, 1, 2, (byte) 0xff, (byte) 0xd9};
        return new JSONObject().put("credentialId", ID).put("state", "ACTIVE").put("createdAt", 1).put("expiresAt", 5000)
            .put("environment", "PRIVATE_PILOT").put("legalIdentityIssued", false)
            .put("identity", new JSONObject().put("displayName", "ANNA ANDERSSON").put("birthDateMrz", "900101")
                .put("portraitJpeg", Base64.getEncoder().encodeToString(jpeg)))
            .put("requests", new JSONArray().put(new JSONObject().put("id", REQ).put("relyingParty", "Åre kommun")
                .put("purpose", "Logga in").put("code", "123456").put("expiresAt", 1200).put("verification", "pin")))
            .put("events", new JSONArray().put(new JSONObject().put("id", "1").put("kind", "ACTIVATED").put("time", 10)))
            .put("revocationCode", ID + "." + "x".repeat(43))
            .put("securityCode", new JSONObject().put("set", true).put("locked", false).put("attemptsRemaining", 5));
    }

    @Test public void snapshotIsCheckedLikeOnIphone() throws Exception {
        Holder.Snapshot value = Holder.snapshot(snapshot(), ID, NOW);
        assertTrue(value.active() && value.codeSet() && value.requests().get(0).needsCode());
        assertEquals("ANNA ANDERSSON", value.identity().name());
        assertEquals("ID aktiverat", value.events().get(0).title());
        for (JSONObject bad : new JSONObject[]{snapshot().put("legalIdentityIssued", true), snapshot().put("credentialId", "d".repeat(64)),
                snapshot().put("state", "PENDING_REVIEW"), snapshot().put("revocationCode", "d".repeat(64) + "." + "x".repeat(43)),
                snapshot().put("environment", "PRODUCTION"), snapshot().put("meeting", new JSONObject())})
            assertThrows(Exception.class, () -> Holder.snapshot(bad, ID, NOW));
        JSONObject portrait = snapshot();
        portrait.getJSONObject("identity").put("portraitJpeg", Base64.getEncoder().encodeToString(new byte[]{1, 2, 3, 4, 5}));
        assertThrows(IllegalArgumentException.class, () -> Holder.snapshot(portrait, ID, NOW));
    }

    @Test public void onlyNationalIdOmitsThePortraitAndCannotIncludeOne() throws Exception {
        JSONObject data = snapshot();
        JSONObject identity = data.getJSONObject("identity");
        assertNotNull(Holder.snapshot(data, ID, NOW).identity().portrait());
        identity.put("documentType", "SWEDISH_NATIONAL_ID");
        assertThrows(IllegalArgumentException.class, () -> Holder.snapshot(data, ID, NOW));
        identity.put("portraitJpeg", JSONObject.NULL);
        assertThrows(IllegalArgumentException.class, () -> Holder.snapshot(data, ID, NOW));
        identity.remove("portraitJpeg");
        Holder.Identity card = Holder.snapshot(data, ID, NOW).identity();
        assertNull(card.portrait());
        assertEquals("ANNA ANDERSSON", card.name());
        assertEquals("900101", card.birthDateMrz());
        identity.put("passportPersonalNumber", "199001010000");
        assertNull(Holder.snapshot(data, ID, NOW).identity().portrait());
        identity.put("passportPersonalNumber", "9001010000");
        assertThrows(IllegalArgumentException.class, () -> Holder.snapshot(data, ID, NOW));
        identity.remove("passportPersonalNumber");
        for (Object bad : new Object[]{"PASSPORT", "ID", JSONObject.NULL, true}) {
            identity.put("documentType", bad);
            assertThrows(IllegalArgumentException.class, () -> Holder.snapshot(data, ID, NOW));
        }
        identity.remove("documentType");
        assertThrows(Exception.class, () -> Holder.snapshot(data, ID, NOW));
    }

    @Test public void issuedCredentialExpiresAtExclusiveBoundary() throws Exception {
        long end = java.time.Instant.parse("2030-05-16T22:00:00Z").getEpochSecond();
        JSONObject data=snapshot().put("environment","PRODUCTION").put("tjippIssued",true).put("expiresAt",end);
        assertTrue(Holder.snapshot(data,ID,NOW).validAt(end-1));
        assertFalse(Holder.snapshot(data,ID,NOW).validAt(end));
        assertThrows(IllegalArgumentException.class,()->Holder.snapshot(data,ID,end));
        assertThrows(IllegalArgumentException.class,()->Holder.snapshot(data.put("expiresAt",end+1),ID,NOW));
        data.put("expiresAt",end);
        data.put("tjippIssued",false);
        assertThrows(IllegalArgumentException.class,()->Holder.snapshot(data,ID,NOW));
        data.put("state","PENDING_REVIEW").put("requests",new JSONArray()).put("expiresAt",JSONObject.NULL);
        var pending=Holder.snapshot(data,ID,NOW);
        assertFalse(pending.active());
        assertNull(pending.identity());
        data.put("tjippIssued",true);
        assertThrows(IllegalArgumentException.class,()->Holder.snapshot(data,ID,NOW));
        for (String state : new String[]{"EXPIRED","REVOKED"}) {
            data.put("state",state).remove("identity");
            assertFalse(Holder.snapshot(data,ID,NOW).active());
        }
    }

    @Test public void earlierRegistrationsAreNeverActiveOrInManualReviewInThePublicWallet() throws Exception {
        JSONObject data=snapshot();
        var old=Holder.walletSnapshot(data,ID,NOW,"snapshot",null,true);
        assertEquals("EARLIER_REGISTRATION",old.state());
        assertFalse(old.active());
        assertNull(old.identity());
        assertTrue(old.requests().isEmpty());
        assertNotNull(old.revocationCode());
        assertThrows(IllegalArgumentException.class,()->Holder.walletSnapshot(data,ID,NOW,"inspect",null,true));
        data.put("state","PENDING_REVIEW").put("requests",new JSONArray()).put("expiresAt",JSONObject.NULL);
        assertEquals("EARLIER_REGISTRATION",Holder.walletSnapshot(data,ID,NOW,"snapshot",null,true).state());
        data.put("environment","PRODUCTION").put("tjippIssued",false);
        assertEquals("PENDING_REVIEW",Holder.walletSnapshot(data,ID,NOW,"snapshot",null,true).state());
        data.put("environment","PRIVATE_PILOT").put("state","REVOKED").remove("identity");
        assertTrue(Holder.walletSnapshot(data,ID,NOW,"revoke",null,true).revoked());
    }

    @Test public void meetingCannotAuthorizeLoginAndMustRemainBound() throws Exception {
        String key="e".repeat(64);
        JSONObject meeting=new JSONObject().put("id",key).put("expiresAt",NOW+80);
        JSONObject data=snapshot().put("hasMeetingPortrait",true).put("meeting",meeting);
        var opened=Holder.snapshot(data,ID,NOW,"meeting-open",null).meeting();
        assertEquals("tjipp:meeting:v1:"+key,opened.payload());
        assertThrows(Exception.class,()->Holder.snapshot(data,ID,NOW));
        JSONObject request=new JSONObject().put("id",key).put("expiresAt",NOW+80).put("code","123456")
            .put("purpose","Dela namn och ansiktsbild för id-kontroll på plats").put("relyingParty","Åre kommun");
        meeting.put("request",request);
        var claimed=Holder.snapshot(data,ID,NOW,"meeting-status",opened).meeting();
        assertThrows(IllegalArgumentException.class,()->new Holder.Operation(ORIGIN,ID,"approve",claimed.request(),null));
        assertThrows(IllegalArgumentException.class,()->new Holder.Operation(ORIGIN,ID,"meeting-share",LOGIN,null,claimed));
        new Holder.Operation(ORIGIN,ID,"meeting-share",claimed.request(),null,claimed);
        request.put("code","654321");
        assertThrows(IllegalArgumentException.class,()->Holder.snapshot(data,ID,NOW,"meeting-status",claimed));
    }

    @Test public void requestLinks() {
        assertEquals(REQ, Holder.requestLink(Uri.parse("openid://request/" + REQ)));
        for (String bad : new String[]{"https://request/" + REQ, "openid://other/" + REQ, "openid://request/" + REQ + "?x=1",
                "openid://request/" + REQ.substring(1), "openid://user@request/" + REQ, "openid://request/%62"+REQ.substring(1),
                "openid://request/"+REQ+"#x", "openid://request/"+REQ+"/"})
            assertNull(bad, Holder.requestLink(Uri.parse(bad)));
    }
}
