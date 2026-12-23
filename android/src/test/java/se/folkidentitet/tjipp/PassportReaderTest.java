package se.folkidentitet.tjipp;

import java.io.IOException;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;
import net.sf.scuba.smartcards.CardService;
import net.sf.scuba.smartcards.CommandAPDU;
import net.sf.scuba.smartcards.ResponseAPDU;
import org.jmrtd.BACKey;
import org.jmrtd.lds.CardAccessFile;
import org.jmrtd.lds.PACEInfo;
import org.jmrtd.lds.SecurityInfo;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class PassportReaderTest {
    private static final String ID = "a".repeat(43), TOKEN = "b".repeat(43);
    private static final String AES = SecurityInfo.ID_PACE_ECDH_GM_AES_CBC_CMAC_128;
    private static final byte[] OK = {(byte)0x90, 0};

    @Test public void manualFieldsMatchIphoneFormat() {
        assertTrue(DocumentType.PASSPORT.validNumber("a1234<<<<"));
        assertTrue(DocumentType.PASSPORT.validNumber("A42"));
        for (String invalid : new String[]{null, "", "1234567890", "44 55", "4\n", "β", "ß", "<", "A<B"})
            assertFalse(DocumentType.PASSPORT.validNumber(invalid));
        for (String invalid : new String[]{null, "", "A42", "123456", "1234567", "12345678<", "1234567890", "ä12345678"})
            assertFalse(DocumentType.NATIONAL_ID.validNumber(invalid));
        assertTrue(DocumentType.validDate("000229"));
        for (String invalid : new String[]{null, "74081", "30101X", "310229", "310431", "311300"})
            assertFalse(DocumentType.validDate(invalid));
        assertThrows(IllegalArgumentException.class, () -> DocumentType.NATIONAL_ID.access("123456", "740812", "301016"));
    }

    @Test public void paceRequiresKnownParametersAndNeverSilentlyDowngrades() throws Exception {
        PACEInfo known = new PACEInfo(AES, 2, 12);
        PACEInfo oversized = new PACEInfo(AES, 2, new BigInteger("4294967308"));
        PACEInfo strong = new PACEInfo(SecurityInfo.ID_PACE_ECDH_GM_AES_CBC_CMAC_256, 2, 13);
        assertEquals(strong, PassportDocument.selectPACE(new CardAccessFile(Arrays.asList(known, strong))));
        for (PACEInfo unsupported : Arrays.asList(new PACEInfo(AES, 2, 9),
                new PACEInfo(SecurityInfo.ID_PACE_ECDH_GM_3DES_CBC_CBC, 2, 12))) {
            assertThrows(IOException.class, () -> PassportDocument.selectPACE(
                new CardAccessFile(Collections.singletonList(unsupported))));
        }
        assertEquals(known, PassportDocument.selectPACE(new CardAccessFile(Arrays.asList(oversized, known))));
        assertThrows(IOException.class, () -> PassportDocument.selectPACE(
            new CardAccessFile(Collections.singletonList(oversized))));
        assertThrows(IOException.class, () -> PassportDocument.selectPACE(
            new CardAccessFile(Collections.emptyList())));
    }

    @Test public void failedPaceClosesWithoutBacRetry() throws Exception {
        byte[] file = new CardAccessFile(Collections.singletonList(new PACEInfo(AES, 2, 12))).getEncoded();
        class Card extends CardService {
            boolean open, refused;
            public void open() { open = true; }
            public boolean isOpen() { return open; }
            public void close() { open = false; }
            public byte[] getATR() { return new byte[0]; }
            public boolean isConnectionLost(Exception e) { return false; }
            public ResponseAPDU transmit(CommandAPDU command) {
                assertFalse("Retried after refusing PACE", refused);
                switch (command.getINS()) {
                    case 0xA4: return new ResponseAPDU(OK);
                    case 0xB0:
                        int offset = (command.getP1() << 8) | command.getP2();
                        int count = Math.min(file.length - offset, command.getNe());
                        byte[] reply = Arrays.copyOfRange(file, offset, offset + count + 2);
                        System.arraycopy(OK, 0, reply, count, 2);
                        return new ResponseAPDU(reply);
                    case 0x22:
                        refused = true;
                        return new ResponseAPDU(new byte[]{0x69, (byte)0x82});
                    default: throw new AssertionError("Unexpected command");
                }
            }
        }
        for (DocumentType type : DocumentType.values()) {
            Card card = new Card();
            BACKey access = type.access("XA0000002", "820821", "270101");
            assertThrows(Exception.class, () -> PassportDocument.read(card, type, access));
            assertTrue(card.refused);
            assertFalse(card.isOpen());
        }
    }

    private JSONObject first() throws Exception {
        return new JSONObject().put("id", ID).put("chipToken", TOKEN)
            .put("type", "command").put("sequence", 0).put("command", "AKQAAA==");
    }

    private JSONObject verified() throws Exception {
        return new JSONObject().put("id", ID).put("type", "verified").put("nonce", "n".repeat(43))
            .put("frameCount", 3).put("poses", new JSONArray().put("left").put("front").put("right"));
    }

    @Test public void relayBindsSessionAndOnlyAcceptsOrderedResponses() throws Exception {
        AtomicInteger steps = new AtomicInteger();
        PassportRelay relay = new PassportRelay(first());
        JSONObject result = relay.exchange(bytes -> OK, request -> {
            int seq = steps.getAndIncrement();
            assertEquals(4, request.length());
            assertEquals(ID, request.getString("id"));
            assertEquals(TOKEN, request.getString("chipToken"));
            assertEquals(seq, request.getInt("sequence"));
            assertEquals("kAA=", request.getString("response"));
            return seq == 0 ? new JSONObject().put("type", "command").put("sequence", 1)
                .put("command", "ALAAAA==") : verified();
        });
        assertEquals("verified", result.getString("type"));
        assertEquals(2, steps.get());
        assertThrows(IOException.class, () -> relay.exchange(bytes -> OK, req -> verified()));
    }

    @Test public void rejectsWrongReplyBeforeForwardingAnotherCommand() throws Exception {
        for (JSONObject bad : new JSONObject[]{first(), first().put("sequence", true),
                first().put("sequence", "1"), first().put("id", TOKEN).put("sequence", 1),
                first().put("chipToken", ID).put("sequence", 1), verified().put("id", TOKEN),
                verified().put("nonce", "truncated"), verified().put("frameCount", "3"),
                verified().put("poses", new JSONArray().put("front").put("front").put("right"))}) {
            AtomicInteger calls = new AtomicInteger();
            assertThrows(IOException.class, () -> new PassportRelay(first()).exchange(bytes -> {
                assertEquals(0, calls.getAndIncrement());
                return OK;
            }, req -> bad));
            assertEquals(1, calls.get());
        }
    }
}
