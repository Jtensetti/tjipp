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
        assertTrue(PassportReader.valid("a1234<<<<", "740812", "301016"));
        assertTrue(PassportReader.valid("A42", "740812", "301016"));
        for (String invalid : new String[]{null, "", "1234567890", "44 55", "4\n", "β", "ß"})
            assertFalse(PassportReader.valid(invalid, "740812", "301016"));
        assertFalse(PassportReader.valid("A42", "74081", "301016"));
        assertFalse(PassportReader.valid("A42", "740812", "30101X"));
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
        Card card = new Card();
        assertThrows(Exception.class, () -> PassportDocument.read(card, new BACKey("A42", "740812", "301016")));
        assertTrue(card.refused);
        assertFalse(card.isOpen());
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
