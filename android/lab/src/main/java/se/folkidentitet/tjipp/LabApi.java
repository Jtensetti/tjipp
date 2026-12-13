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

/** One paired session. The build fixes the host and pins its public key. */
final class LabApi {
    static final String ORIGIN = "https://" + BuildConfig.LAB_HOST + (BuildConfig.LAB_PORT==443 ? "" : ":" + BuildConfig.LAB_PORT);
    static final int LIMIT = 262144;
    private final String pairing;
    private volatile HttpsURLConnection active;
    private volatile boolean closed;

    LabApi(String pairing) {
        if (BuildConfig.LAB_HOST.equals("unconfigured.invalid") ||
                !pairing.matches("[A-Za-z0-9_-]{43,128}")) throw new IllegalArgumentException();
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
                conn.setRequestProperty("X-CSRF-Token",pairing);
                try (OutputStream output = conn.getOutputStream()) {
                    if (closed) throw new InterruptedIOException();
                    output.write(body);
                }
                int status = conn.getResponseCode();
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
            if (chip != null) try { new LabApi(pairing).post(Route.CANCEL,chip); }
            catch (Exception ignored) { /* Server also expires abandoned sessions. */ }
        }, "tjipp-cancel").start();
    }
}
