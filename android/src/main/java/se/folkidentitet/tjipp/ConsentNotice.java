package se.folkidentitet.tjipp;

import android.util.JsonReader;
import android.util.JsonToken;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONObject;

/** The text on screen and the signed acceptance refer to the same immutable bytes. */
final class ConsentNotice {
    final String digest;
    final boolean meetingAvailable, manualAvailable;
    private final String encoded, display;
    private final long notBefore, notAfter;

    static ConsentNotice forRegistration(JSONObject envelope, boolean publicService) throws Exception {
        ConsentNotice notice = parse(envelope);
        if (publicService && !notice.manualAvailable) throw new IllegalArgumentException();
        return notice;
    }

    static ConsentNotice parse(JSONObject envelope) throws Exception {
        boolean meeting = Boolean.TRUE.equals(envelope.opt("meetingPortraitAvailable"));
        boolean manual = Boolean.TRUE.equals(envelope.opt("manualReviewAvailable"));
        if (envelope.length() != 2 + (meeting ? 1 : 0) + (manual ? 1 : 0)
                || !(envelope.get("digest") instanceof String digest)
                || !(envelope.get("noticeJSON") instanceof String json)) throw new IllegalArgumentException();
        ConsentNotice notice = new ConsentNotice(digest, json, meeting, manual);
        notice.requireCurrent();
        return notice;
    }

    // A previous receipt must remain readable after the notice expires.
    static ConsentNotice archived(JSONObject envelope) throws Exception {
        if (envelope.length() != 2 || !(envelope.get("digest") instanceof String)
                || !(envelope.get("noticeJSON") instanceof String)) throw new IllegalArgumentException();
        return new ConsentNotice(envelope.getString("digest"), envelope.getString("noticeJSON"), false, false);
    }

    private ConsentNotice(String digest, String encoded, boolean meeting, boolean manual) throws Exception {
        this.manualAvailable = manual;
        this.meetingAvailable = meeting;
        if (!digest.matches("[a-f0-9]{64}") || encoded.length() > 87384) throw new IllegalArgumentException();
        byte[] raw = Base64.getDecoder().decode(encoded);
        if (raw.length == 0 || raw.length > 65536 || !Base64.getEncoder().encodeToString(raw).equals(encoded)
                || !hex(MessageDigest.getInstance("SHA-256").digest(raw)).equals(digest))
            throw new IllegalArgumentException();

        String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
        Map<String,String> values = new HashMap<>();
        try (JsonReader input = new JsonReader(new StringReader(json))) {
            input.beginObject();
            while (input.hasNext()) {
                String name = input.nextName();
                boolean integer = name.equals("notBefore") || name.equals("notAfter");
                if (values.containsKey(name) || values.size() == 10
                        || input.peek() != (integer ? JsonToken.NUMBER : JsonToken.STRING))
                    throw new IllegalArgumentException();
                String value = input.nextString();
                if (integer && !value.matches("[0-9]{1,12}")) throw new IllegalArgumentException();
                values.put(name, value);
            }
            input.endObject();
            if (input.peek() != JsonToken.END_DOCUMENT || values.size() != 10) throw new IllegalArgumentException();
        }
        notBefore = Long.parseLong(values.get("notBefore"));
        notAfter = Long.parseLong(values.get("notAfter"));
        String version = values.get("version");
        if (!"sv-SE".equals(values.get("locale")) || version == null
                || !version.matches("[A-Za-z0-9][A-Za-z0-9_.-]{7,95}")
                || notBefore < 0 || notBefore >= notAfter || notAfter > 253402300799L)
            throw new IllegalArgumentException();
        this.digest = digest;
        this.encoded = encoded;
        display = "Ansvarig organisation\n" + plain(values.get("controller"), 1024)
            + "\n\nKontakt\n" + plain(values.get("contact"), 1024)
            + "\n\nVersion " + version
            + "\n\nAnvändarvillkor\n" + plain(values.get("terms"), 16384)
            + "\n\nSå behandlas dina personuppgifter\n" + plain(values.get("privacy"), 16384)
            + "\n\nBiometrisk identitetskontroll\n" + plain(values.get("biometrics"), 16384)
            + "\n\nÅterkalla samtycket\n" + plain(values.get("withdrawal"), 16384);
    }

    private static String plain(String value, int limit) {
        if (value == null || value.length() > limit || value.getBytes(StandardCharsets.UTF_8).length > limit)
            throw new IllegalArgumentException();
        boolean visible = false;
        for (int i = 0; i < value.length();) {
            int cp = value.codePointAt(i);
            i += Character.charCount(cp);
            if ((Character.isISOControl(cp) && cp != '\n' && cp != '\t') || (cp >= 0x2028 && cp <= 0x202e)
                    || (cp >= 0x2066 && cp <= 0x2069) || cp == 0xfeff || (cp >= 0xd800 && cp <= 0xdfff))
                throw new IllegalArgumentException();
            if (!Character.isWhitespace(cp) && !Character.isSpaceChar(cp) && Character.getType(cp) != Character.FORMAT)
                visible = true;
        }
        if (!visible) throw new IllegalArgumentException();
        return value;
    }

    static String hex(byte[] value) {
        String digits = "0123456789abcdef";
        StringBuilder text = new StringBuilder(value.length * 2);
        for (byte b : value) text.append(digits.charAt((b & 255) >>> 4)).append(digits.charAt(b & 15));
        return text.toString();
    }

    String text() { return display; }

    JSONObject envelope() throws Exception {
        return new JSONObject().put("digest", digest).put("noticeJSON", encoded);
    }

    void requireCurrent() {
        long now = Instant.now().getEpochSecond();
        if (now < notBefore || now >= notAfter) throw new IllegalArgumentException();
    }

    JSONObject acceptance(boolean terms, boolean biometrics) throws Exception {
        requireCurrent();
        if (!terms || (!biometrics && !manualAvailable)) throw new IllegalArgumentException();
        JSONObject consent = new JSONObject().put("policyDigest", digest)
                .put("termsAccepted", true).put("biometricsAccepted", biometrics);
        if (!biometrics) consent.put("manualReview", true);
        return consent;
    }
}
