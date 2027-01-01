package se.folkidentitet.tjipp;

import java.io.ByteArrayOutputStream;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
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
    static final Set<String> ACTIONS = set("snapshot", "inspect", "approve", "sign", "reject", "revoke", "set-pin",
        "meeting-open", "meeting-status", "meeting-share", "meeting-cancel", "meeting-delete");
    private static final Set<String> DECISIONS = set("approve", "sign", "reject", "meeting-share");
    private static final Set<String> LOOKUPS = set("inspect", "meeting-status", "meeting-cancel");
    private static final String MEETING = "Dela namn och ansiktsbild för id-kontroll på plats";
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

    record Identity(String name, String birthDateMrz, byte[] portrait, String number) {}
    record Meeting(String id, long expiresAt, Request request) {
        String payload() { return "tjipp:meeting:v1:" + id; }
    }

    record Event(String kind, long time) {
        String title() {
            return switch (kind) {
                case "REVIEW_REQUESTED" -> "Manuell granskning begärd";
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
                case "MEETING_APPROVED" -> "Delning på plats godkänd";
                case "MEETING_SHARED" -> "Namn och ansiktsbild hämtade";
                case "REVOKED" -> "ID spärrat permanent";
                default -> "Status ändrad";
            };
        }
    }

    record Snapshot(String state, long expiresAt, Identity identity, List<Request> requests, List<Event> events,
                    String revocationCode, boolean codeSet, boolean codeLocked, int codeAttempts,
                    boolean hasMeetingPortrait, Meeting meeting, boolean issued) {
        boolean active() { return "ACTIVE".equals(state); }
        boolean validAt(long now) { return active() && expiresAt > now; }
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
        private final Meeting previous;

        Operation(String origin, String credential, String action, Request request, String inspect) {
            this(origin, credential, action, request, inspect, null);
        }

        Operation(String origin, String credential, String action, Request request, String inspect, Meeting previous) {
            if (!ACTIONS.contains(action) || !credential.matches(HEX)
                    || DECISIONS.contains(action) != (request != null)
                    || LOOKUPS.contains(action) != (inspect != null)
                    || (inspect != null && !inspect.matches(HEX))
                    || (action.equals("approve") && request.signing()) || (action.equals("sign") && !request.signing()))
                throw new IllegalArgumentException();
            if (action.equals("meeting-share") || LOOKUPS.contains(action) && !action.equals("inspect")) {
                require(previous != null && previous.id.equals(request == null ? inspect : request.id));
                if (request != null) require(request.equals(previous.request) && MEETING.equals(request.purpose)
                    && request.signMessage == null && request.verification == null);
            } else require(previous == null && (request == null || !MEETING.equals(request.purpose)));
            this.previous = previous;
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
                && (request == null || !request.expired(now))
                && (previous == null || previous.expiresAt > now));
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
            if (sent || challenge == null || now >= expiry || (request != null && request.expired(now))
                    || (previous != null && previous.expiresAt <= now)) throw new IllegalStateException();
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
            Snapshot value = walletSnapshot(response, credential, now, action, previous, Api.publicService());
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
        return snapshot(value, credential, now, "snapshot", null);
    }

    // Older registrations remain available for status, portrait deletion and revocation.
    // Keep them distinct from applications that are actually waiting for a reviewer.
    static Snapshot walletSnapshot(JSONObject value, String credential, long now, String action,
                                   Meeting previous, boolean publicService) throws Exception {
        Snapshot raw = snapshot(value, credential, now, action, previous);
        if (!publicService || raw.issued()) return raw;
        require("snapshot".equals(action) || "revoke".equals(action) || "meeting-delete".equals(action));
        if ("PRODUCTION".equals(value.get("environment")) || raw.revoked() || "EXPIRED".equals(raw.state()))
            return raw;
        return new Snapshot("EARLIER_REGISTRATION", 0, null, Collections.emptyList(), raw.events(),
            raw.revocationCode(), false, false, 0, raw.hasMeetingPortrait(), null, false);
    }

    // The exclusive expiry is midnight in Sweden, including across daylight saving changes.
    static LocalDate lastDocumentDay(long endExclusive) {
        require(endExclusive > 0 && endExclusive <= 253402300799L);
        var end = Instant.ofEpochSecond(endExclusive).atZone(ZoneId.of("Europe/Stockholm"));
        require(end.toLocalTime().toSecondOfDay() == 0);
        return end.toLocalDate().minusDays(1);
    }

    static long timestamp(JSONObject value, String field) throws Exception {
        Object raw = value.get(field);
        require(raw instanceof Long || raw instanceof Integer);
        long seconds = ((Number)raw).longValue();
        require(seconds > 0 && seconds <= 253402300799L);
        return seconds;
    }

    private static boolean validLabel(String text, int limit) {
        return !text.isEmpty() && text.length() <= limit && text.trim().equals(text)
            && text.codePoints().noneMatch(c -> Character.isISOControl(c)
            || Character.getType(c) == Character.FORMAT || c == 0x2028 || c == 0x2029);
    }

    static Snapshot snapshot(JSONObject value, String credential, long now, String action, Meeting previous) throws Exception {
        boolean production = "PRODUCTION".equals(value.get("environment"));
        boolean issued = Boolean.TRUE.equals(value.opt("tjippIssued"));
        require(credential.equals(value.get("credentialId")) && Boolean.FALSE.equals(value.get("legalIdentityIssued")));
        if (production) require(value.get("tjippIssued") instanceof Boolean);
        else require("PRIVATE_PILOT".equals(value.get("environment"))
            && (!value.has("tjippIssued") || Boolean.FALSE.equals(value.get("tjippIssued"))));
        String state = value.getString("state");
        require(STATES.contains(state) && !(issued && state.equals("PENDING_REVIEW")));
        if (production && state.equals("ACTIVE")) require(issued);
        long expires = value.isNull("expiresAt") ? 0 : timestamp(value, "expiresAt");
        if (state.equals("ACTIVE")) {
            require(expires > now);
            if (production) {
                require(expires > timestamp(value, "createdAt"));
                lastDocumentDay(expires);
            }
        }
        JSONArray rawRequests = value.getJSONArray("requests"), rawEvents = value.getJSONArray("events");
        require(rawRequests.length() <= 5 && rawEvents.length() <= 50
            && (state.equals("ACTIVE") || rawRequests.length() == 0));
        Identity identity = null;
        if (!value.isNull("identity") && value.has("identity")) {
            require(state.equals("ACTIVE") || state.equals("PENDING_REVIEW"));
            JSONObject person = value.getJSONObject("identity");
            String name = person.getString("displayName"), birth = person.getString("birthDateMrz");
            require(name.matches("[A-Z ]{1,89}") && !name.trim().isEmpty() && birth.matches("[0-9]{6}"));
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
            identity = new Identity(name, birth, portrait, number instanceof String n ? n : null);
        }
        List<Request> requests = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < rawRequests.length(); i++) {
            JSONObject r = rawRequests.getJSONObject(i);
            Request request = new Request(r.getString("id"), r.getString("relyingParty"), r.getString("purpose"),
                r.getString("code"), timestamp(r, "expiresAt"), text(r, "signMessage"), text(r, "verification"));
            require(request.id.matches(HEX) && ids.add(request.id) && validLabel(request.relyingParty, 100)
                && validLabel(request.purpose, 200) && !MEETING.equals(request.purpose) && request.code.matches("[0-9]{6}")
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
        boolean stored = Boolean.TRUE.equals(value.opt("hasMeetingPortrait"));
        if (identity != null && identity.portrait == null) require(!stored && !action.startsWith("meeting-"));
        Meeting meeting = null;
        if ("meeting-open".equals(action) || "meeting-status".equals(action)) {
            require(stored && state.equals("ACTIVE"));
            JSONObject data = value.getJSONObject("meeting");
            String id = data.getString("id");
            long end = timestamp(data, "expiresAt");
            require(id.matches(HEX) && !id.equals(credential) && end > now && end <= now + 90 && end <= expires);
            Request request = null;
            if (data.has("request")) {
                JSONObject r = data.getJSONObject("request");
                require(r.length() == 5 && id.equals(r.get("id")) && end == timestamp(r, "expiresAt")
                    && MEETING.equals(r.get("purpose")) && r.getString("code").matches("[0-9]{6}")
                    && r.getString("relyingParty").matches("[A-Za-zÅÄÖåäöÉé0-9][A-Za-zÅÄÖåäöÉé0-9 .&'()-]{0,99}")
                    && !r.getString("relyingParty").endsWith(" "));
                request = new Request(id, r.getString("relyingParty"), MEETING, r.getString("code"), end, null, null);
            }
            if (action.equals("meeting-open")) require(previous == null && request == null);
            else require(previous != null && previous.id.equals(id) && previous.expiresAt == end
                && (previous.request == null || previous.request.equals(request)));
            meeting = new Meeting(id, end, request);
        } else {
            require(!value.has("meeting"));
            if ("meeting-delete".equals(action)) require(Boolean.FALSE.equals(value.get("hasMeetingPortrait")));
            if ("meeting-share".equals(action)) require(state.equals("ACTIVE") && !events.isEmpty()
                && events.get(0).kind.equals("MEETING_APPROVED"));
        }
        if (state.equals("PENDING_REVIEW")) identity = null;
        return new Snapshot(state, expires, identity, Collections.unmodifiableList(requests),
            Collections.unmodifiableList(events), revocation, set, locked, attempts, stored, meeting, issued);
    }

    /** openid://request/<id> from a QR code or link. */
    static String requestLink(android.net.Uri uri) {
        return uri == null ? null : requestId(uri.toString());
    }

    static String requestId(String text) {
        String prefix = "openid://request/";
        return text != null && text.length() == prefix.length() + 64 && text.startsWith(prefix)
            && text.substring(prefix.length()).matches(HEX) ? text.substring(prefix.length()) : null;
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
