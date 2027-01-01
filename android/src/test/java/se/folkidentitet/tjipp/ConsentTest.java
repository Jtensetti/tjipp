package se.folkidentitet.tjipp;

import java.io.File;
import java.nio.file.Files;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Base64;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class ConsentTest {
    private static final String ORIGIN = "https://issuer.example";
    private static final String TEXT = "{\"version\":\"2026-lab\",\"locale\":\"sv-SE\","
        + "\"notBefore\":0,\"notAfter\":253402300799,\"controller\":\"Exempel\",\"contact\":\"kontakt\","
        + "\"terms\":\"Villkor\",\"privacy\":\"Ändamål\",\"biometrics\":\"Ansiktskontroll\","
        + "\"withdrawal\":\"Återkalla här\"}";

    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static JSONObject envelope(String json) throws Exception {
        byte[] raw = json.getBytes(UTF_8);
        return new JSONObject().put("noticeJSON", Base64.getEncoder().encodeToString(raw))
                .put("digest", ConsentNotice.hex(MessageDigest.getInstance("SHA-256").digest(raw)));
    }

    @Test public void choicesReferToDisplayedBytes() throws Exception {
        JSONObject source = envelope(TEXT);
        ConsentNotice notice = ConsentNotice.parse(source);
        assertTrue(notice.text().contains("Ändamål"));
        assertTrue(notice.text().contains("Återkalla här"));
        source.put("noticeJSON", envelope(TEXT.replace("Villkor", "Annat")).get("noticeJSON"));
        assertThrows(IllegalArgumentException.class, () -> ConsentNotice.parse(source));
        assertThrows(IllegalArgumentException.class, () -> notice.acceptance(false, true));
        assertThrows(IllegalArgumentException.class, () -> notice.acceptance(true, false));
        JSONObject acceptance = notice.acceptance(true, true);
        assertEquals(3, acceptance.length());
        assertEquals(source.get("digest"), acceptance.get("policyDigest"));
        assertEquals(Boolean.TRUE, acceptance.get("termsAccepted"));
        assertEquals(Boolean.TRUE, acceptance.get("biometricsAccepted"));
    }

    @Test public void publicRegistrationRequiresExplicitManualReviewAvailability() throws Exception {
        JSONObject old = envelope(TEXT);
        assertThrows(IllegalArgumentException.class, () -> ConsentNotice.forRegistration(old,true));
        assertFalse(ConsentNotice.forRegistration(old,false).manualAvailable);
        assertTrue(ConsentNotice.archived(old).text().contains("Villkor"));
        for (Object invalid : new Object[] {false, "true", 1, JSONObject.NULL}) {
            JSONObject source = envelope(TEXT).put("manualReviewAvailable",invalid);
            assertThrows(IllegalArgumentException.class, () -> ConsentNotice.forRegistration(source,true));
        }
        var notice = ConsentNotice.forRegistration(envelope(TEXT).put("manualReviewAvailable",true),true);
        assertTrue(notice.acceptance(true,false).getBoolean("manualReview"));
        assertTrue(notice.acceptance(true,true).getBoolean("biometricsAccepted"));
    }

    @Test public void manualChoiceIsExplicitAndSurvivesRestart() throws Exception {
        var notice=ConsentNotice.parse(envelope(TEXT).put("manualReviewAvailable",true).put("meetingPortraitAvailable",true));
        var accepted=notice.acceptance(true,false);
        assertEquals(Boolean.FALSE,accepted.get("biometricsAccepted"));
        assertEquals(Boolean.TRUE,accepted.get("manualReview"));
        assertFalse(notice.acceptance(true,true).has("manualReview"));
        assertThrows(IllegalArgumentException.class,()->notice.acceptance(false,false));
        SecretKey key=KeyGenerator.getInstance("AES").generateKey();
        File dir=temp.newFolder();
        ConsentReceipt.Store store=new ConsentReceipt.Store(dir,ORIGIN,key);
        String id=ConsentReceipt.generateId();
        var receipt=store.submit(ConsentReceipt.generateId(),notice,id,true);
        store.update(receipt,new JSONObject().put("receipt",id),false);
        var restored=new ConsentReceipt.Store(dir,ORIGIN,key).read().get(0);
        assertTrue(restored.manual);
        assertEquals("recorded",restored.state);
        store.update(restored,new JSONObject().put("receipt",id).put("withdrawn",true),true);
        assertEquals("withdrawn",store.read().get(0).state);
    }

    @Test public void malformedAndOutdatedNoticesCannotBeAccepted() throws Exception {
        for (String invalid : new String[] {
                TEXT.replace("sv-SE", "en-US"), TEXT.replace("2026-lab", "bad"),
                TEXT.replace("Ändamål", "  "), TEXT.replace("Ändamål", "\\u202eX"),
                TEXT.replace("Villkor", "å".repeat(8193)), TEXT.replace("0,", "\"0\","),
                TEXT.replace("0,", "1.5,"), TEXT.replace("0,", "253402300700,"),
                TEXT.replace("}", ",\"locale\":\"sv-SE\"}"), TEXT.replace("}", ",\"extra\":1}") }) {
            JSONObject source = envelope(invalid);
            assertThrows(Exception.class, () -> ConsentNotice.parse(source));
        }
        JSONObject expired = envelope(TEXT.replace("253402300799", "100"));
        assertThrows(IllegalArgumentException.class, () -> ConsentNotice.parse(expired));
        ConsentNotice old = ConsentNotice.archived(expired);
        assertTrue(old.text().contains("Ändamål"));
        assertThrows(IllegalArgumentException.class, () -> old.acceptance(true, true));
    }

    @Test public void uncertainSubmissionCanBeWithdrawnAfterRestart() throws Exception {
        SecretKey key = KeyGenerator.getInstance("AES").generateKey();
        File dir = temp.newFolder();
        ConsentReceipt.Store store = new ConsentReceipt.Store(dir, ORIGIN, key);
        String id = ConsentReceipt.generateId(), alias = ConsentReceipt.generateId();
        ConsentNotice notice = ConsentNotice.parse(envelope(TEXT));
        store.submit(alias, notice, id);
        assertThrows(IllegalStateException.class, () -> store.submit(alias, notice, id));
        ConsentReceipt.Store restored = new ConsentReceipt.Store(dir, ORIGIN, key);
        ConsentReceipt pending = restored.read().get(0);
        assertEquals("submitted", pending.state);
        assertEquals(alias, pending.keyAlias);
        assertEquals(notice.text(), pending.notice.text());
        assertTrue(new ConsentReceipt.Store(dir, "https://other.example", key).read().isEmpty());
        assertThrows(IllegalStateException.class, () -> pending.withdrawalPayload("https://other.example"));
        JSONObject request = new JSONObject(new String(pending.withdrawalPayload(ORIGIN), UTF_8));
        assertEquals("withdraw-enrollment-consent", request.get("action"));
        assertEquals(ORIGIN, request.get("origin"));
        assertEquals(id, request.get("receipt"));
        JSONObject reply = new JSONObject().put("receipt", id).put("withdrawn", "true");
        assertThrows(IllegalArgumentException.class, () -> restored.update(pending, reply, true));
        restored.update(pending, reply.put("withdrawn", true), true);
        assertThrows(IllegalStateException.class, () -> restored.update(pending, reply, false));
        assertEquals("withdrawn", restored.read().get(0).state);
    }

    @Test public void recordingBindsReceiptAndCorruptionFailsClosed() throws Exception {
        SecretKey key = KeyGenerator.getInstance("AES").generateKey();
        File dir = temp.newFolder();
        ConsentReceipt.Store store = new ConsentReceipt.Store(dir, ORIGIN, key);
        ConsentReceipt pending = store.submit(ConsentReceipt.generateId(), ConsentNotice.parse(envelope(TEXT)),
                ConsentReceipt.generateId());
        JSONObject reply = new JSONObject().put("receipt", ConsentReceipt.generateId());
        assertThrows(IllegalArgumentException.class, () -> store.update(pending, reply, false));
        store.update(pending, reply.put("receipt", pending.id), false);
        assertEquals("recorded", store.read().get(0).state);
        File file = dir.listFiles()[0];
        byte[] saved = Files.readAllBytes(file.toPath());
        assertFalse(new String(saved, UTF_8).contains(pending.id));
        saved[saved.length-1] ^= 1;
        Files.write(file.toPath(), saved);
        assertThrows(GeneralSecurityException.class, store::read);
    }
}
