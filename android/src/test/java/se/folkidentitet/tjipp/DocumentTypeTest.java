package se.folkidentitet.tjipp;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.jmrtd.BACKey;
import org.junit.Test;
import static org.junit.Assert.*;
import static se.folkidentitet.tjipp.DocumentType.*;

public class DocumentTypeTest {
    // Official Swedish specimen cards SWE-BO-04001 (2022) and SWE-BO-03002 (2021).
    private static final String TOP = "I<SWEXA00000023198208212384<<<";
    private static final String MIDDLE = "8208215F2701013SWE<<<<<<<<<<<2";
    private static final String NAME = "SPECIMEN<<SVEA<<<<<<<<<<<<<<<<";

    private byte[] dg1(String mrz) {
        byte[] raw = mrz.getBytes(StandardCharsets.US_ASCII);
        byte[] data = {0x61, (byte)(raw.length + 3), 0x5F, 0x1F, (byte)raw.length};
        data = Arrays.copyOf(data, raw.length + 5);
        System.arraycopy(raw, 0, data, 5, raw.length);
        return data;
    }

    @Test public void supportsBothSwedishCardNumberFormatsWithoutChangingDg1() throws Exception {
        BACKey access = NATIONAL_ID.access("xa0000002", "820821", "270101");
        assertEquals("XA0000002", access.getDocumentNumber());
        byte[] data = dg1(TOP + MIDDLE + NAME);
        byte[] original = data.clone();
        NATIONAL_ID.checkDG1(data, access);
        assertArrayEquals(original, data);

        BACKey shorter = NATIONAL_ID.access("59000002", "820821", "260709");
        assertEquals("59000002<", shorter.getDocumentNumber());
        NATIONAL_ID.checkDG1(dg1("I<SWE59000002<8198208212384<<<" + "8208215F2607090SWE<<<<<<<<<<<2" + NAME), shorter);
    }

    @Test public void rejectsWrongCardDetailsAndChecksAllFourDigits() throws Exception {
        String mrz = TOP + MIDDLE + NAME;
        BACKey access = NATIONAL_ID.access("XA0000002", "820821", "270101");
        for (int position : new int[]{14, 36, 44, 59, 15, 48}) {
            char[] bad = mrz.toCharArray();
            bad[position] = bad[position] == '1' ? '2' : '1';
            assertThrows(IOException.class, () -> NATIONAL_ID.checkDG1(dg1(new String(bad)), access));
        }
        for (String invalid : new String[]{mrz.replace("I<SWE", "IDSWE"), mrz.replace("I<SWE", "I<NOR"),
                mrz.replace("3SWE", "3NOR"), mrz.substring(1), mrz + "<", mrz.replace("SVEA", "SVE!")})
            assertThrows(IOException.class, () -> NATIONAL_ID.checkDG1(dg1(invalid), access));
        for (BACKey other : new BACKey[]{NATIONAL_ID.access("XA0000001", "820821", "270101"),
                NATIONAL_ID.access("XA0000002", "820822", "270101"), NATIONAL_ID.access("XA0000002", "820821", "270102")})
            assertThrows(IOException.class, () -> NATIONAL_ID.checkDG1(dg1(mrz), other));
        for (int index : new int[]{0, 1, 2, 3, 4}) {
            byte[] malformed = dg1(mrz);
            malformed[index]++;
            assertThrows(IOException.class, () -> NATIONAL_ID.checkDG1(malformed, access));
        }
        byte[] trailing = Arrays.copyOf(dg1(mrz), 96);
        assertThrows(IOException.class, () -> NATIONAL_ID.checkDG1(trailing, access));
    }

    @Test public void preservesPassportAndRejectsCrossDocumentMixups() throws Exception {
        byte[] passport = dg1("P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<"
                + "L898902C36UTO7408122F1204159ZE184226B<<<<<10");
        BACKey access = PASSPORT.access("L898902C3", "740812", "120415");
        PASSPORT.checkDG1(passport, access);
        assertThrows(IOException.class, () -> NATIONAL_ID.checkDG1(passport, access));
        assertThrows(IOException.class, () -> PASSPORT.checkDG1(dg1(TOP + MIDDLE + NAME),
            PASSPORT.access("XA0000002", "820821", "270101")));
    }
}
