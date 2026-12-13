package se.folkidentitet.tjipp;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.Locale;

// Optical input only. These checks do not establish authenticity.
final class PassportMRZ {
    private static boolean validDate(String s) {
        try {
            LocalDate.parse("20"+s.substring(0,2)+"-"+s.substring(2,4)+"-"+s.substring(4));
            return true;
        } catch (DateTimeException bad) {
            return false;
        }
    }

    private static boolean check(String field, char digit) {
        int sum = 0;
        int[] weights = {7, 3, 1};
        for (int i=0; i<field.length(); i++) {
            char c = field.charAt(i);
            sum += (c == '<' ? 0 : Character.digit(c,36)) * weights[i%3];
        }
        return sum%10 == digit-'0';
    }

    static String parse(String scan) {
        String found = null;
        for (String line : scan.toUpperCase(Locale.ROOT).split("\\R")) {
            String s = line.replaceAll("\\s", "");
            if (!s.matches("[A-Z0-9]+<*[0-9][A-Z<]{3}[0-9]{7}[MF<][0-9]{7}[A-Z0-9<]{15}[0-9]") || s.length()!=44) continue;
            String birth = s.substring(13,19), expiry = s.substring(21,27);
            if (!validDate(birth) || !validDate(expiry)
                || !check(s.substring(0,9),s.charAt(9)) || !check(birth,s.charAt(19))
                || !check(expiry,s.charAt(27))
                || !check(s.substring(0,10)+s.substring(13,20)+s.substring(21,43),s.charAt(43))) continue;
            if (found != null && !found.equals(s)) return null;
            found = s;
        }
        return found;
    }
}
