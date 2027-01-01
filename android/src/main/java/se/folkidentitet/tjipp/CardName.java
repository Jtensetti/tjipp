package se.folkidentitet.tjipp;

import android.content.SharedPreferences;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Locale;

/** Presentation only. Store indexes, never a second copy of the name. */
final class CardName {
    private final String key;
    final String[] words;
    final int given, family;

    CardName(String id, String name, SharedPreferences prefs) {
        try {
            key = "name." + id + "." + ConsentNotice.hex(MessageDigest.getInstance("SHA-256")
                .digest(name.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        words = name.trim().split(" +");
        for (int i = 0; i < words.length; i++) {
            words[i] = words[i].substring(0,1) + words[i].substring(1).toLowerCase(Locale.ROOT);
        }
        int saved = prefs.getInt(key,-1);
        family = saved % 100;
        given = saved >= 0 && saved/100 < family && family < words.length ? saved/100 : -1;
    }

    void select(SharedPreferences prefs, int first, int surname) {
        if (first < 0 || first >= surname || surname >= words.length) throw new IllegalArgumentException();
        prefs.edit().putInt(key, first*100 + surname).apply();
    }

    void reset(SharedPreferences prefs) { prefs.edit().remove(key).apply(); }
    String suffix(int index) { return String.join(" ",Arrays.copyOfRange(words,index,words.length)); }
    String front() { return given < 0 ? suffix(0) : words[given]+" "+suffix(family); }
    String greeting() {
        return given >= 0 ? "Hej, "+words[given]+"!" : words.length == 2 ? "Hej, "+words[0]+"!" : "Hej!";
    }
}
