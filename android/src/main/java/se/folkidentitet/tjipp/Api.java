package se.folkidentitet.tjipp;

import java.io.*;
import java.net.URL;
import android.util.JsonReader;
import android.util.JsonToken;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Arrays;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONObject;

/** One client. The build fixes the server and pins its public key. */
final class Api {
    static final String ORIGIN = BuildConfig.ORIGIN;
    static final int LIMIT = 262144;
    private final String pairing;
    private volatile HttpsURLConnection active;
    private volatile boolean closed;

    /** A decision the holder may see, such as a wrong security code. */
    static final class Refused extends IOException {
        final String code;
        final int remaining;
        Refused(String code, int remaining) { super(code); this.code = code; this.remaining = remaining; }
    }

    static boolean configured() { return !ORIGIN.isEmpty(); }
    static boolean publicService() { return "https://api.folkidentitet.se".equals(ORIGIN); }
    static boolean validPairing(String pairing) {
        return publicService() ? "".equals(pairing) : pairing != null && pairing.matches("[A-Za-z0-9_-]{43,128}");
    }
    static String pairing(android.content.Context host) {
        return publicService() ? "" : Page.saved(host).getString("pairing", "");
    }

    Api(String pairing) {
        if (!configured() || !validPairing(pairing)) throw new IllegalArgumentException();
        this.pairing = pairing;
    }

    enum Route {
        NOTICE("notice"), START("start"), ATTEST("attest"), CONSENT("consent"),
        DOCUMENT("chip/start"), RELAY("chip/step"), FINISH("finish"),
        CANCEL("cancel"), WITHDRAW("withdraw"),
        CHALLENGE("/wallet/challenge"), EXECUTE("/wallet/execute");
        final String path;
        Route(String suffix) { path = suffix.startsWith("/") ? suffix : "/native/" + suffix; }
    }

    JSONObject post(Route route, JSONObject json) throws Exception {
        byte[] body = Enrollment.bytes(json);
        try {
            if (body.length > 14_000_000) throw new IOException();
            HttpsURLConnection conn = (HttpsURLConnection)new URL(ORIGIN + route.path).openConnection();
            active = conn;
            try {
                if (closed) throw new InterruptedIOException();
                conn.setRequestMethod("POST");
                conn.setDoOutput(true);
                conn.setInstanceFollowRedirects(false);
                conn.setUseCaches(false);
                conn.setConnectTimeout(12000);
                conn.setReadTimeout(route == Route.RELAY ? 10000 : 60000);
                conn.setFixedLengthStreamingMode(body.length);
                conn.setRequestProperty("Content-Type","application/json");
                conn.setRequestProperty("Accept","application/json");
                conn.setRequestProperty("Origin", ORIGIN);
                if (!publicService()) conn.setRequestProperty("X-CSRF-Token",pairing);
                try (OutputStream output = conn.getOutputStream()) {
                    if (closed) throw new InterruptedIOException();
                    output.write(body);
                }
                int status = conn.getResponseCode();
                if (status == 403 && !closed) refused(conn);
                if (status != 200 || closed || conn.getContentLengthLong() > LIMIT ||
                    conn.getContentType() == null ||
                    !"application/json".equalsIgnoreCase(conn.getContentType().split(";",2)[0].trim()))
                    throw new IOException();
                try (InputStream input = conn.getInputStream()) { return read(input); }
            } finally {
                active = null;
                conn.disconnect();
            }
        } finally { Arrays.fill(body,(byte)0); }
    }

    /** Permanent revocation at the separate authority, which works while the wallet server is down. */
    static void revokeAtAuthority(String credential, String token) throws Exception {
        if (BuildConfig.REVOCATION_URL.isEmpty() || !credential.matches("[0-9a-f]{64}") || !token.matches("[A-Za-z0-9_-]{43}"))
            throw new IllegalArgumentException();
        byte[] body = new JSONObject().put("credential", credential).put("token", token).put("confirm", true)
            .toString().getBytes(StandardCharsets.UTF_8);
        HttpsURLConnection conn = (HttpsURLConnection)new URL(BuildConfig.REVOCATION_URL).openConnection();
        try {
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(20000);
            conn.setFixedLengthStreamingMode(body.length);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Accept", "application/json");
            try (OutputStream output = conn.getOutputStream()) { output.write(body); }
            if (conn.getResponseCode() != 200) throw new IOException();
            JSONObject receipt;
            try (InputStream input = conn.getInputStream()) { receipt = read(input); }
            if (!credential.equals(receipt.opt("credential")) || !"REVOKED".equals(receipt.opt("state"))) throw new IOException();
        } finally { conn.disconnect(); }
    }

    private static void refused(HttpsURLConnection conn) throws Exception {
        JSONObject body;
        try (InputStream error = conn.getErrorStream()) {
            if (error == null) return;
            body = read(error);
        } catch (Exception unreadable) { return; }
        Object code = body.opt("error"), left = body.opt("attemptsRemaining");
        if (code instanceof String name && name.matches("PIN_(REQUIRED|INCORRECT|LOCKED|WEAK)|ATTEMPT_LIMIT"))
            throw new Refused(name, left instanceof Integer n && n >= 0 && n <= 5 ? n : -1);
    }

    /** Strict JSON: one object, no duplicate keys, nothing after it. */
    static JSONObject parse(byte[] data) throws Exception {
        if (data.length > LIMIT) throw new IOException();
        return read(new ByteArrayInputStream(data));
    }

    static JSONObject read(InputStream input) throws Exception {
        byte[] buf = new byte[LIMIT+1];
        try {
            int used = 0;
            while (used < buf.length) {
                int count = input.read(buf,used,buf.length-used);
                if (count < 0) {
                    String json=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(buf,0,used)).toString();
                    try (JsonReader reader=new JsonReader(new StringReader(json))) {
                        if (reader.peek()!=JsonToken.BEGIN_OBJECT) throw new IOException();
                        validate(reader,0);
                        if (reader.peek()!=JsonToken.END_DOCUMENT) throw new IOException();
                    }
                    return new JSONObject(json);
                }
                used += count;
            }
            throw new IOException();
        } finally { Arrays.fill(buf,(byte)0); }
    }

    // Android JSONObject alone accepts duplicate keys and trailing data.
    private static void validate(JsonReader reader,int depth) throws IOException {
        if (depth>12) throw new IOException();
        switch (reader.peek()) {
            case BEGIN_OBJECT:
                reader.beginObject();
                HashSet<String> names=new HashSet<>();
                while (reader.hasNext()) {
                    if (!names.add(reader.nextName())) throw new IOException();
                    validate(reader,depth+1);
                }
                reader.endObject();
                break;
            case BEGIN_ARRAY:
                reader.beginArray();
                while (reader.hasNext()) validate(reader,depth+1);
                reader.endArray();
                break;
            case STRING: case BOOLEAN: case NUMBER: case NULL:
                reader.skipValue();
                break;
            default: throw new IOException();
        }
    }

    void stop(JSONObject chip) {
        closed = true;
        HttpsURLConnection conn = active;
        if (conn != null || chip != null) new Thread(() -> {
            if (conn != null) conn.disconnect();
            if (chip != null) try { new Api(pairing).post(Route.CANCEL,chip); }
            catch (Exception ignored) { /* Server also expires abandoned sessions. */ }
        }, "tjipp-cancel").start();
    }
}
