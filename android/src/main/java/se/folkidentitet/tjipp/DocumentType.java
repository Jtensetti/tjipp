package se.folkidentitet.tjipp;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.Locale;
import net.sf.scuba.tlv.TLVInputStream;
import org.jmrtd.BACKey;
import org.jmrtd.lds.icao.MRZInfo;

/** Local input and chip consistency checks. Only the server authenticates and classifies DG1. */
enum DocumentType {
    PASSPORT, NATIONAL_ID;

    boolean validNumber(String number) {
        if (number == null) return false;
        if (this == NATIONAL_ID) return number.matches("[A-Za-z0-9]{8,9}");
        return number.length() <= 9 && number.matches("[A-Za-z0-9]+<*");
    }

    static boolean validDate(String date) {
        if (date == null || !date.matches("[0-9]{6}")) return false;
        try {
            // Validate month and day without inferring the holder's century.
            LocalDate.of(2000 + Integer.parseInt(date.substring(0, 2)),
                Integer.parseInt(date.substring(2, 4)), Integer.parseInt(date.substring(4)));
            return true;
        } catch (DateTimeException invalid) { return false; }
    }

    BACKey access(String number, String birth, String expiry) {
        if (!validNumber(number) || !validDate(birth) || !validDate(expiry))
            throw new IllegalArgumentException("Ogiltiga dokumentuppgifter");
        // JMRTD pads shorter numbers to nine characters and uses this MRZ key for PACE.
        return new BACKey(number.toUpperCase(Locale.ROOT), birth, expiry);
    }

    void checkDG1(byte[] data, BACKey access) throws IOException {
        int length = this == NATIONAL_ID ? 90 : 88;
        try (TLVInputStream input = new TLVInputStream(new ByteArrayInputStream(data))) {
            if (input.readTag() != 0x61 || input.readLength() != input.available()
                    || input.readTag() != 0x5F1F || input.readLength() != length || input.available() != length)
                throw new IOException("DG1 format");
        }
        String mrz = new String(data, data.length - length, length, StandardCharsets.US_ASCII);
        if (!mrz.matches("[A-Z0-9<]+")) throw new IOException("DG1 characters");
        boolean matches = this == NATIONAL_ID
            ? cardMatches(mrz, access)
            : mrz.startsWith("P") && accessMatches(mrz, access, 44, 57, 65);
        if (!matches) throw new IOException("DG1 mismatch");
    }

    private static boolean accessMatches(String mrz, BACKey access, int number, int birth, int expiry) {
        return checkedField(mrz, number, access.getDocumentNumber())
            && checkedField(mrz, birth, access.getDateOfBirth())
            && checkedField(mrz, expiry, access.getDateOfExpiry());
    }

    private static boolean checkedField(String mrz, int offset, String expected) {
        return mrz.startsWith(expected, offset)
            && MRZInfo.checkDigit(expected) == mrz.charAt(offset + expected.length());
    }

    // ICAO 9303 part 5, TD1. The composite digit covers both optional fields.
    private static boolean cardMatches(String mrz, BACKey access) {
        if (!mrz.startsWith("I<SWE") || !mrz.startsWith("SWE", 45)
                || !accessMatches(mrz, access, 5, 30, 38)) return false;
        String composite = mrz.substring(5, 30) + mrz.substring(30, 37)
            + mrz.substring(38, 45) + mrz.substring(48, 59);
        return MRZInfo.checkDigit(composite) == mrz.charAt(59);
    }
}
