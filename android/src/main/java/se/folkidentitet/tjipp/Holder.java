package se.folkidentitet.tjipp;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Holder operations on /wallet. Same checks as the iPhone app: sign only what was shown. */
final class Holder {
    // minSdk 28: no Set.of, List.copyOf, String.strip or writeBytes(byte[]).
    static final Set<String> ACTIONS = set("snapshot", "inspect", "approve", "sign", "reject", "revoke", "set-pin");
    private static final Set<String> DECISIONS = set("approve", "sign", "reject");
    private static final Set<String> ENVELOPE = set("version", "origin", "credentialId", "action", "requestId",
        "challengeId", "expiresAt", "relyingParty", "purpose", "code", "signMessage", "verification");
    private static final Set<String> STATES = set("PENDING_REVIEW", "ACTIVE", "REVOKED", "EXPIRED");

    private static Set<String> set(String... items) { return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(items))); }
    private static final String HEX = "[0-9a-f]{64}";

    record Request(String id, String relyingParty, String purpose, String code, long expiresAt,
                   String signMessage, String verification) {
        boolean signing() { return signMessage != null; }
        boolean needsCode() { return "pin".equals(verification); }
        boolean expired(long now) { return expiresAt <= now; }
    }

    record Identity(String name, String birthDateMrz, byte[] portrait) {}

    record Event(String kind, long time) {
        String title() {
            return switch (kind) {
                case "CAPTURE_VERIFIED" -> "Identitetskontroll slutförd";
                case "ACTIVATED" -> "ID aktiverat";
                case "REQUESTED" -> "Ny begäran om legitimering";
                case "APPROVED" -> "Begäran godkänd";
                case "SIGNED" -> "Underskrift godkänd";
                case "SECURITY_CODE_SET" -> "Säkerhetskod vald";
                case "SECURITY_CODE_FAILED" -> "Fel säkerhetskod angiven";
                case "SECURITY_CODE_LOCKED" -> "Säkerhetskoden spärrad";
                case "REJECTED" -> "Begäran nekad";
                case "AUTHENTICATED" -> "Inloggning genomförd";
                case "REVOKED" -> "ID spärrat permanent";
                default -> "Status ändrad";
            };
        }
    }

    record Snapshot(String state, long expiresAt, Identity identity, List<Request> requests, List<Event> events,
                    String revocationCode, boolean codeSet, boolean codeLocked, int codeAttempts) {
        boolean active() { return "ACTIVE".equals(state); }
        boolean revoked() { return "REVOKED".equals(state); }
    }

    /** One challenge/execute exchange. */
    static final class Operation {
        final String origin, credential, action;
        final Request request;
        final String inspect;
        private String challenge;
        private long expiry;
        private boolean sent;

        Operation(String origin, String credential, String action, Request request, String inspect) {
            if (!ACTIONS.contains(action) || !credential.matches(HEX)
                    || DECISIONS.contains(action) != (request != null)
                    || action.equals("inspect") != (inspect != null)
                    || (inspect != null && !inspect.matches(HEX))
                    || (action.equals("approve") && request.signing()) || (action.equals("sign") && !request.signing()))
                throw new IllegalArgumentException();
            this.origin = origin; this.credential = credential; this.action = action;
            this.request = request; this.inspect = inspect;
        }

        boolean usesCode() {
            return action.equals("set-pin") || ((action.equals("approve") || action.equals("sign")) && request.needsCode());
        }

        JSONObject challengeRequest() throws Exception {
            Object id = request != null ? request.id : inspect != null ? inspect : JSONObject.NULL;
            return new JSONObject().put("credentialId", credential).put("action", action).put("requestId", id);
        }

        /** The exact bytes the server will verify, after checking they say what the holder saw. */
        byte[] validate(JSONObject response, long now) throws Exception {
            if (challenge != null || !(response.opt("id") instanceof String id) || !id.matches(HEX))
                throw new IllegalArgumentException();
            byte[] raw = Base64.getDecoder().decode(response.getString("signingInput"));
            if (raw.length > 4096) throw new IllegalArgumentException();
            JSONObject value = Api.parse(raw);
            for (Iterator<String> keys = value.keys(); keys.hasNext();) require(ENVELOPE.contains(keys.next()));
            long end = value.getLong("expiresAt");
            require(value.getInt("version") == (usesCode() ? 2 : 1)
                && origin.equals(value.get("origin")) && credential.equals(value.get("credentialId"))
                && action.equals(value.get("action")) && id.equals(value.get("challengeId"))
                && Objects.equals(request != null ? request.id : inspect, text(value, "requestId"))
                && end > now && end <= now + 90
                && Objects.equals(request == null ? null : request.relyingParty, text(value, "relyingParty"))
                && Objects.equals(request == null ? null : request.purpose, text(value, "purpose"))
                && Objects.equals(request == null ? null : request.code, text(value, "code"))
                && Objects.equals(request == null ? null : request.signMessage, text(value, "signMessage"))
                && Objects.equals(request == null ? null : request.verification, text(value, "verification"))
                && (request == null || !request.expired(now)));
            challenge = id;
            expiry = end;
            return raw;
        }

        /** Code-bound transcript, identical to the server's execution_bytes. */
        static byte[] codeBytes(byte[] raw, byte[] nonce, String pin, String newPin) {
            if (nonce.length != 32 || (pin != null && !validCode(pin)) || (newPin != null && !validCode(newPin)))
                throw new IllegalArgumentException();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            for (byte[] part : new byte[][]{"Tjipp-Wallet-Code-v2\0".getBytes(UTF_8), raw, {0}, nonce, {0},
                    (pin == null ? "" : pin).getBytes(UTF_8), {0}, (newPin == null ? "" : newPin).getBytes(UTF_8)})
                out.write(part, 0, part.length);
            return out.toByteArray();
        }

        JSONObject execute(byte[] signature, byte[] nonce, String pin, String newPin, long now) throws Exception {
            if (sent || challenge == null || now >= expiry) throw new IllegalStateException();
            sent = true;
            JSONObject body = new JSONObject().put("challengeId", challenge).put("signature", Enrollment.b64(signature));
            if (usesCode()) {
                body.put("codeNonce", ConsentNotice.hex(nonce));
                if (pin != null) body.put("pin", pin);
                if (newPin != null) body.put("newPin", newPin);
            } else if (pin != null || newPin != null) throw new IllegalStateException();
            return body;
        }

        Snapshot result(JSONObject response, long now) throws Exception {
            require(sent);
            Snapshot value = snapshot(response, credential, now);
            if (action.equals("revoke")) require(value.revoked());
            return value;
        }
    }

    static boolean validCode(String code) { return code != null && code.matches("[0-9]{6}"); }

    /** Same simple rules as the server, which also refuses the birth date on the document. */
    static boolean weakCode(String code) {
        if (!validCode(code)) return true;
        int[] d = code.chars().map(c -> c - '0').toArray();
        Set<Integer> steps = new HashSet<>();
        for (int i = 0; i < 5; i++) steps.add(d[i + 1] - d[i]);
        if (code.chars().distinct().count() <= 2 || steps.equals(Collections.singleton(1))
                || steps.equals(Collections.singleton(-1))) return true;
        return code.substring(0, 3).equals(code.substring(3))
            || (code.substring(0, 2).equals(code.substring(2, 4)) && code.substring(2, 4).equals(code.substring(4)));
    }

    static boolean validSignMessage(String text) {
        if (text.isEmpty() || text.codePointCount(0, text.length()) > 400
                || Character.isWhitespace(text.codePointAt(0)) || Character.isWhitespace(text.codePointBefore(text.length()))
                || text.chars().filter(c -> c == '\n').count() > 12) return false;
        return text.codePoints().noneMatch(c -> (c < 32 && c != 10) || (c >= 127 && c < 160)
            || c == 0x2028 || c == 0x2029 || (c >= 0x202a && c <= 0x202e) || (c >= 0x2066 && c <= 0x2069) || c == 0xfeff);
    }

    static Snapshot snapshot(JSONObject value, String credential, long now) throws Exception {
        require(credential.equals(value.get("credentialId")) && "PRIVATE_PILOT".equals(value.get("environment"))
            && Boolean.FALSE.equals(value.get("legalIdentityIssued")) && !value.has("meeting"));
        String state = value.getString("state");
        require(STATES.contains(state));
        JSONArray rawRequests = value.getJSONArray("requests"), rawEvents = value.getJSONArray("events");
        require(rawRequests.length() <= 5 && rawEvents.length() <= 50
            && (state.equals("ACTIVE") || rawRequests.length() == 0));
        Identity identity = null;
        if (!value.isNull("identity") && value.has("identity")) {
            require(state.equals("ACTIVE") || state.equals("PENDING_REVIEW"));
            JSONObject person = value.getJSONObject("identity");
            String name = person.getString("displayName"), birth = person.getString("birthDateMrz");
            require(name.matches("[A-Z ]{1,89}") && birth.matches("[0-9]{6}"));
            byte[] portrait = null;
            boolean card = person.has("documentType");
            if (card) {
                require("SWEDISH_NATIONAL_ID".equals(person.get("documentType")) && !person.has("portraitJpeg"));
            } else {
                // Older passport profiles have no type field and must always include their portrait.
                portrait = Base64.getDecoder().decode(person.getString("portraitJpeg"));
                require(portrait.length <= 24000 && portrait.length > 4
                    && (portrait[0] & 255) == 0xff && (portrait[1] & 255) == 0xd8
                    && (portrait[portrait.length - 2] & 255) == 0xff && (portrait[portrait.length - 1] & 255) == 0xd9);
            }
            Object number = person.opt("passportPersonalNumber");
            require(number == null || number == JSONObject.NULL
                || (number instanceof String n && n.matches(card ? "[0-9]{12}" : "[0-9]{10}|[0-9]{12}")));
            identity = new Identity(name, birth, portrait);
        }
        List<Request> requests = new ArrayList<>();
        for (int i = 0; i < rawRequests.length(); i++) {
            JSONObject r = rawRequests.getJSONObject(i);
            Request request = new Request(r.getString("id"), r.getString("relyingParty"), r.getString("purpose"),
                r.getString("code"), r.getLong("expiresAt"), text(r, "signMessage"), text(r, "verification"));
            require(request.id.matches(HEX) && !request.relyingParty.isEmpty() && request.relyingParty.length() <= 100
                && !request.purpose.isEmpty() && request.purpose.length() <= 200 && request.code.matches("[0-9]{6}")
                && (request.signMessage == null || (validSignMessage(request.signMessage) && request.purpose.startsWith("Skriv under")))
                && (request.verification == null || request.verification.equals("pin")));
            requests.add(request);
        }
        List<Event> events = new ArrayList<>();
        for (int i = 0; i < rawEvents.length(); i++) {
            JSONObject e = rawEvents.getJSONObject(i);
            events.add(new Event(e.getString("kind"), e.getLong("time")));
        }
        String revocation = text(value, "revocationCode");
        require(revocation == null || revocation.matches(credential + "\\.[A-Za-z0-9_-]{43}"));
        boolean set = false, locked = false;
        int attempts = 0;
        if (value.has("securityCode") && !value.isNull("securityCode")) {
            JSONObject code = value.getJSONObject("securityCode");
            set = code.getBoolean("set"); locked = code.getBoolean("locked"); attempts = code.getInt("attemptsRemaining");
            require(attempts >= 0 && attempts <= 5 && (!locked || attempts == 0));
        }
        long expires = value.isNull("expiresAt") ? 0 : value.getLong("expiresAt");
        return new Snapshot(state, expires, identity, Collections.unmodifiableList(requests),
            Collections.unmodifiableList(events), revocation, set, locked, attempts);
    }

    /** openid://request/<id> from a QR code or link. */
    static String requestLink(android.net.Uri uri) {
        if (uri == null || !"openid".equals(uri.getScheme()) || !"request".equals(uri.getHost())
                || uri.getUserInfo() != null || uri.getPort() != -1 || uri.getQuery() != null || uri.getFragment() != null)
            return null;
        String path = uri.getPath();
        return path != null && path.matches("/" + HEX) ? path.substring(1) : null;
    }

    private static String text(JSONObject value, String key) {
        Object item = value.opt(key);
        if (item == null || item == JSONObject.NULL) return null;
        require(item instanceof String);
        return (String) item;
    }

    private static void require(boolean valid) {
        if (!valid) throw new IllegalArgumentException("Invalid wallet response");
    }
}
