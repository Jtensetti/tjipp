package se.folkidentitet.tjipp;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.Base64;
import net.sf.scuba.smartcards.CardFileInputStream;
import net.sf.scuba.smartcards.CardService;
import org.jmrtd.BACKey;
import org.jmrtd.PassportService;
import org.jmrtd.lds.CardAccessFile;
import org.jmrtd.lds.PACEInfo;
import org.jmrtd.lds.SecurityInfo;
import org.json.JSONObject;

/** Return the exact signed files to the verifier, never locally extracted identity claims. */
final class PassportDocument {
    static JSONObject read(CardService card, DocumentType type, BACKey access) throws Exception {
        PassportService passport = new PassportService(card, PassportService.NORMAL_MAX_TRANSCEIVE_LENGTH,
            PassportService.NORMAL_MAX_TRANSCEIVE_LENGTH, PassportService.DEFAULT_MAX_BLOCKSIZE, false, true);
        try {
            passport.open();
            authenticate(passport, access);
            byte[] dg1 = bytes(passport, PassportService.EF_DG1, 4096);
            String encodedDG1;
            try {
                type.checkDG1(dg1, access);
                encodedDG1 = Base64.getEncoder().encodeToString(dg1);
            } finally { Arrays.fill(dg1, (byte) 0); }
            return new JSONObject()
                .put("sod", encoded(passport, PassportService.EF_SOD, 65536))
                .put("dg1", encodedDG1)
                .put("dg14", encoded(passport, PassportService.EF_DG14, 16384))
                .put("dg2", encoded(passport, PassportService.EF_DG2, 2_000_000));
        } finally {
            passport.close();
        }
    }

    private static void authenticate(PassportService passport, BACKey access) throws Exception {
        passport.sendSelectMF();
        byte[] file = bytes(passport, PassportService.EF_CARD_ACCESS, 4096);
        ByteArrayInputStream input = new ByteArrayInputStream(file);
        PACEInfo pace = selectPACE(new CardAccessFile(input));
        if (input.available() != 0) throw new IOException("Trailing CardAccess data");
        BigInteger parameters = pace.getParameterId();
        passport.doPACE(access, pace.getObjectIdentifier(), PACEInfo.toParameterSpec(parameters), parameters);
        passport.sendSelectApplet(true);
    }

    // Match the server's second reading. BAC-only documents cannot complete that step.
    static PACEInfo selectPACE(CardAccessFile file) throws IOException {
        PACEInfo best = null;
        for (SecurityInfo info : file.getSecurityInfos()) {
            if (!(info instanceof PACEInfo pace) || pace.getVersion() != 2) continue;
            BigInteger parameter = pace.getParameterId();
            if (parameter == null || parameter.compareTo(BigInteger.valueOf(12)) < 0
                    || parameter.compareTo(BigInteger.valueOf(18)) > 0) continue;
            String oid = pace.getObjectIdentifier();
            if (!SecurityInfo.ID_PACE_ECDH_GM_AES_CBC_CMAC_128.equals(oid)
                && !SecurityInfo.ID_PACE_ECDH_GM_AES_CBC_CMAC_192.equals(oid)
                && !SecurityInfo.ID_PACE_ECDH_GM_AES_CBC_CMAC_256.equals(oid)) continue;
            if (best == null || PACEInfo.toKeyLength(oid) > PACEInfo.toKeyLength(best.getObjectIdentifier()))
                best = pace;
        }
        if (best == null) throw new IOException("PACE unavailable");
        return best;
    }

    private static String encoded(PassportService passport, short file, int maximum) throws Exception {
        byte[] data = bytes(passport, file, maximum);
        try { return Base64.getEncoder().encodeToString(data); }
        finally { Arrays.fill(data, (byte) 0); }
    }

    private static byte[] bytes(PassportService passport, short file, int maximum) throws Exception {
        try (CardFileInputStream stream = passport.getInputStream(file, PassportService.DEFAULT_MAX_BLOCKSIZE)) {
            int length = stream.getLength();
            if (length < 1 || length > maximum) throw new IOException("Document file size");
            byte[] data = new byte[length];
            try {
                new DataInputStream(stream).readFully(data);
                return data;
            } catch (IOException failure) {
                Arrays.fill(data, (byte) 0);
                throw failure;
            }
        }
    }
}
