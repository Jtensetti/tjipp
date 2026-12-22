package se.folkidentitet.tjipp;

import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.text.InputType;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import java.security.SecureRandom;
import java.text.DateFormat;
import java.util.Date;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;
import static se.folkidentitet.tjipp.Api.Route.CHALLENGE;
import static se.folkidentitet.tjipp.Api.Route.EXECUTE;

/** The holder's ID: status, login and signing approvals, security code and revocation. */
public final class Main extends Page {
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private Holder.Snapshot snapshot;
    private Holder.Request focused;
    private String pendingLink, message, codeMessage;
    private HolderKey key;
    private boolean busy;

    private interface Next<T> { void accept(T value) throws Exception; }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        link(getIntent());
        home();
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        link(intent);
        home();
    }
    @Override protected void onStart() {
        super.onStart();
        if (stopped) { stopped = false; home(); }
    }
    @Override protected void onStop() {
        stopped = true;
        // Hide the portrait and open requests when leaving; a write already sent still completes.
        if (!busy) { snapshot = null; focused = null; }
        super.onStop();
    }
    @Override protected void onDestroy() {
        if (key != null) key.close();
        work.shutdownNow();
        super.onDestroy();
    }
    @Override public void onBackPressed() {
        if (focused != null && !busy) { focused = null; home(); } else super.onBackPressed();
    }

    private String pairing() { return saved(this).getString("pairing", ""); }
    private String credential() { return saved(this).getString("credential", null); }
    private boolean revokedHere() {
        String id = credential();
        return id != null && id.equals(saved(this).getString("revoked", null));
    }
    private static long now() { return System.currentTimeMillis() / 1000; }

    private void link(Intent intent) {
        String id = intent == null ? null : Holder.requestLink(intent.getData());
        if (intent != null && intent.getData() != null && id == null) message = "Länken är inte en giltig Tjipp-begäran.";
        if (id != null) pendingLink = id;
    }

    // Screens

    private void home() {
        if (stopped) return;
        if (focused != null) { request(focused); return; }
        page("Mitt ID", "");
        if (!Api.configured()) {
            label("Den här versionen av Tjipp är inte kopplad till någon server. Du kan kontrollera telefonen under Inställningar.", 17);
            action("Inställningar", false, this::settings);
            return;
        }
        if (!Api.validPairing(pairing())) { pairingScreen(); return; }
        if (message != null) label(message, 17);
        String id = credential();
        if (id == null) {
            label("Du kan skaffa Tjipp med svenskt pass eller nationellt id-kort från Polisen. Du behöver NFC och kamera.", 17);
            action("Skaffa Tjipp", true, () -> startActivity(new Intent(this, Registration.class)));
        } else if (revokedHere()) {
            label("Ditt ID är spärrat permanent. Ta bort den spärrade nyckeln under Inställningar innan du registrerar ett nytt.", 17);
        } else if (busy) {
            body.addView(new ProgressBar(this));
        } else if (snapshot == null) {
            if (pendingLink != null) { inspect(); return; }
            action("Öppna Tjipp", true, () -> perform("snapshot", null, null, null, null, "Öppna ditt Tjipp"));
        } else status();
        if (!busy) {
            if (snapshot != null) action("Aktivitet", false, this::events);
            action("Inställningar", false, this::settings);
        }
    }

    private void status() {
        Holder.Identity person = snapshot.identity();
        if (person != null) {
            Bitmap portrait = person.portrait() == null ? null
                : BitmapFactory.decodeByteArray(person.portrait(), 0, person.portrait().length);
            if (portrait != null) {
                ImageView image = new ImageView(this);
                image.setImageBitmap(portrait);
                image.setAdjustViewBounds(true);
                image.setContentDescription("Passfoto");
                body.addView(image, new LinearLayout.LayoutParams(dp(120), -2));
            }
            label(person.name(), 22);
            String b = person.birthDateMrz();
            label("Född " + b.substring(4) + "/" + b.substring(2, 4) + " (" + b.substring(0, 2) + ") enligt id-handlingen", 15);
        }
        label(title(snapshot.state()), 20);
        label(guidance(snapshot.state()), 17);
        for (Holder.Request r : snapshot.requests()) {
            if (r.expired(now())) continue;
            action((r.signing() ? "Skriv under för " : "Legitimera hos ") + r.relyingParty(), true, () -> { focused = r; home(); });
        }
        action("Hämta status", false, () -> perform("snapshot", null, null, null, null, "Hämta status för ditt ID"));
    }

    private void request(Holder.Request r) {
        page(r.signing() ? "Skriv under" : "Legitimera", "");
        label(r.relyingParty(), 22);
        label(r.purpose(), 17);
        label("Kontrollkod " + r.code() + ". Fortsätt bara om samma kod visas hos tjänsten.", 17);
        if (r.signing()) {
            label("Det här skriver du under:", 15);
            label(r.signMessage(), 17);
        }
        if (message != null) label(message, 17);
        EditText pin = null;
        if (r.needsCode()) {
            pin = field("Tjänsten kräver din säkerhetskod", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD, 6);
            if (codeMessage != null) pin.setError(codeMessage);
        }
        if (busy) { body.addView(new ProgressBar(this)); return; }
        EditText code = pin;
        action(r.signing() ? "Skriv under" : "Godkänn", true, () -> {
            String value = code == null ? null : code.getText().toString();
            if (code != null) code.setText("");
            if (r.needsCode() && !Holder.validCode(value)) { codeMessage = "Skriv din säkerhetskod med sex siffror."; home(); return; }
            perform(r.signing() ? "sign" : "approve", r, null, value, null,
                (r.signing() ? "Skriv under för " : "Bekräfta ditt val för ") + r.relyingParty());
        });
        action("Neka", false, () -> perform("reject", r, null, null, null, "Neka begäran från " + r.relyingParty()));
        action("Tillbaka", false, () -> { focused = null; message = null; codeMessage = null; home(); });
    }

    private void events() {
        page("Aktivitet", snapshot == null || snapshot.events().isEmpty() ? "Inga händelser ännu." : "");
        DateFormat format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT);
        if (snapshot != null) for (Holder.Event e : snapshot.events())
            label(format.format(new Date(e.time() * 1000)) + "\n" + e.title(), 17);
        action("Tillbaka", true, this::home);
    }

    private void pairingScreen() {
        page("Anslut", "Ange kopplingskoden du har fått från Folkidentitet. Den sparas bara på telefonen.");
        EditText code = field("Kopplingskod", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD, 128);
        action("Spara", true, () -> {
            String value = code.getText().toString().trim();
            code.setText("");
            if (!Api.validPairing(value)) { code.setError("Kontrollera kopplingskoden."); return; }
            if (!saved(this).edit().putString("pairing", value).commit()) { code.setError("Koden kunde inte sparas."); return; }
            home();
        });
        if (Api.validPairing(pairing())) action("Avbryt", false, this::settings);
    }

    private void settings() {
        page("Inställningar", "");
        boolean ready = Api.configured() && Api.validPairing(pairing()) && credential() != null && !busy;
        if (Api.configured()) action("Kopplingskod", false, this::pairingScreen);
        if (ready && snapshot != null && !revokedHere() && (snapshot.active() || "PENDING_REVIEW".equals(snapshot.state()))
                && !snapshot.codeLocked())
            action(snapshot.codeSet() ? "Byt säkerhetskod" : "Välj säkerhetskod", false, this::codeScreen);
        if (Api.configured() && Api.validPairing(pairing()))
            action("Samtycken", false, () -> startActivity(new Intent(this, Registration.class).putExtra(Registration.RECEIPTS, true)));
        if (ready && !revokedHere() && (snapshot == null || !snapshot.revoked())) action("Spärra ID", false, this::revokeScreen);
        if (credential() != null && !busy && (revokedHere() || (snapshot != null && snapshot.revoked())))
            action("Ta bort spärrad nyckel", false, this::forget);
        action("Kontrollera telefonen", false, () -> {
            page("Kontrollera telefonen", DeviceCheck.capabilities(this));
            action("Prova nyckelskyddet", true, () -> new DeviceCheck(this, (check, result) -> {
                page("Kontrollera telefonen", result);
                action("Tillbaka", true, this::settings);
            }).start());
            action("Testa NFC", false, () -> new NfcCheck(this).start(result -> {
                page("Testa NFC", result);
                action("Tillbaka", true, this::settings);
            }));
            action("Tillbaka", false, this::settings);
        });
        label("Version " + BuildConfig.VERSION_NAME + (Api.configured() ? " · " + Api.ORIGIN : "")
            + "\nÖppen källkod, EUPL-1.2: github.com/Jtensetti/tjipp. Chipläsning med JMRTD och SCUBA (LGPL) och Bouncy Castle (MIT).", 15);
        action("Tillbaka", true, this::home);
    }

    private void codeScreen() {
        boolean change = snapshot.codeSet();
        page(change ? "Byt säkerhetskod" : "Välj säkerhetskod",
            "Tjänster kan kräva säkerhetskoden för stora åtaganden. Efter fem fel spärras koden och du behöver registrera om ditt ID.");
        if (codeMessage != null) label(codeMessage, 17);
        EditText current = change ? field("Nuvarande kod", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD, 6) : null;
        EditText chosen = field("Ny kod, sex siffror", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD, 6);
        action("Spara", true, () -> {
            String old = current == null ? null : current.getText().toString(), value = chosen.getText().toString();
            if (current != null) current.setText("");
            chosen.setText("");
            if ((old != null && !Holder.validCode(old)) || !Holder.validCode(value)) { codeMessage = "Koden ska vara sex siffror."; codeScreen(); return; }
            if (Holder.weakCode(value)) { codeMessage = refusal("PIN_WEAK", -1); codeScreen(); return; }
            codeMessage = null;
            perform("set-pin", null, null, old, value, "Spara säkerhetskoden för Tjipp");
        });
        action("Avbryt", false, () -> { codeMessage = null; settings(); });
    }

    private void revokeScreen() {
        page("Spärra ID?", "Spärren är permanent. Ditt ID kan inte användas igen och du behöver registrera ett nytt med pass eller nationellt id-kort.");
        action("Spärra permanent", true, this::revoke);
        action("Avbryt", false, this::settings);
    }

    private void forget() {
        String id = credential();
        try {
            HolderKey.forget(this, id);
            if (!saved(this).edit().remove("credential").remove("revocation").remove("revoked").commit()) throw new IllegalStateException();
            snapshot = null; message = null;
            home();
        } catch (Exception failure) {
            message = "Nyckeln kunde inte tas bort. Försök igen.";
            home();
        }
    }

    // Operations

    private <T> void async(Callable<T> task, Next<T> next) {
        work.execute(() -> {
            try {
                T value = task.call();
                runOnUiThread(() -> { try { next.accept(value); } catch (Exception failure) { failed(failure); } });
            } catch (Exception failure) { runOnUiThread(() -> failed(failure)); }
        });
    }

    private void inspect() {
        String id = pendingLink;
        perform("inspect", null, id, null, null, "Öppna begäran i Tjipp");
    }

    private String action;

    private void perform(String name, Holder.Request request, String inspect, String pin, String newPin, String reason) {
        String id = credential();
        if (busy || id == null || revokedHere()) return;
        if (request != null && request.expired(now())) {
            focused = null;
            message = "Begäran har gått ut. Starta en ny inloggning hos tjänsten.";
            home();
            return;
        }
        Holder.Operation op;
        try { op = new Holder.Operation(Api.ORIGIN, id, name, request, inspect); }
        catch (IllegalArgumentException invalid) {
            if (inspect != null) { pendingLink = null; home(); }
            return;
        }
        Api api = new Api(pairing());
        busy = true; action = name; message = null; codeMessage = null;
        key = new HolderKey(this);
        home();
        HolderKey used = key;
        used.restore(id, spki -> async(() -> api.post(CHALLENGE, op.challengeRequest()), challenge -> {
            byte[] raw = op.validate(challenge, now());
            byte[] nonce = op.usesCode() ? new byte[32] : null, signed = raw;
            if (nonce != null) {
                new SecureRandom().nextBytes(nonce);
                signed = Holder.Operation.codeBytes(raw, nonce, pin, newPin);
            }
            used.sign(reason, signed, signature -> async(
                () -> api.post(EXECUTE, op.execute(signature, nonce, pin, newPin, now())),
                result -> done(op, result)), this::cancelled);
        }), this::cancelled);
    }

    private void done(Holder.Operation op, JSONObject result) throws Exception {
        snapshot = op.result(result, now());
        finishOperation();
        String code = snapshot.revocationCode();
        if (code != null) saved(this).edit().putString("revocation", code).apply();
        switch (op.action) {
            case "approve" -> message = "Ditt godkännande har skickats. Gå tillbaka till tjänsten.";
            case "sign" -> message = "Din underskrift har skickats. Gå tillbaka till tjänsten.";
            case "reject" -> message = op.request.signing() ? "Du avböjde underskriften. Ingenting har skrivits under." : "Du nekade legitimeringen.";
            case "set-pin" -> message = "Din säkerhetskod är sparad.";
            case "revoke" -> {
                saved(this).edit().putString("revoked", op.credential).apply();
                message = "Ditt ID är spärrat permanent.";
            }
            default -> { }
        }
        focused = null;
        if (op.action.equals("inspect")) {
            if (op.inspect.equals(pendingLink)) pendingLink = null;
            for (Holder.Request r : snapshot.requests()) if (r.id().equals(op.inspect)) focused = r;
            if (focused == null) message = "Begäran är inte längre tillgänglig. Starta en ny inloggning hos tjänsten.";
        }
        home();
    }

    private void finishOperation() {
        busy = false;
        if (key != null) key.close();
        key = null;
    }

    private void cancelled(String reason) {
        boolean inspecting = "inspect".equals(action);
        finishOperation();
        if (inspecting) pendingLink = null;
        message = reason;
        home();
    }

    private void failed(Exception failure) {
        String name = action;
        finishOperation();
        if ("inspect".equals(name)) pendingLink = null;
        if (failure instanceof Api.Refused refused) {
            String text = refusal(refused.code, refused.remaining);
            if (refused.code.equals("PIN_LOCKED")) { focused = null; message = text; snapshot = null; }
            else if (name.equals("set-pin")) { codeMessage = text; codeScreen(); return; }
            else codeMessage = text;
            home();
            return;
        }
        if (name.equals("snapshot")) snapshot = null;
        focused = null;
        message = switch (name) {
            case "snapshot" -> "Kunde inte hämta aktuell status. Kontrollera internetanslutningen och försök igen.";
            case "inspect" -> "Begäran kunde inte öppnas. Den kan ha gått ut. Starta en ny inloggning hos tjänsten.";
            case "approve", "sign", "reject", "revoke", "set-pin" ->
                "Vi kunde inte bekräfta att ditt val registrerades. Hämta status och kontrollera Aktivitet innan du försöker igen.";
            default -> "Kunde inte nå tjänsten. Försök igen.";
        };
        home();
    }

    static String refusal(String code, int remaining) {
        return switch (code) {
            case "PIN_INCORRECT" -> "Fel säkerhetskod. Du har " + Math.max(remaining, 0) + " försök kvar innan koden spärras.";
            case "PIN_LOCKED" -> "Säkerhetskoden är spärrad efter för många fel. Registrera ditt ID på nytt med pass eller nationellt id-kort. Inloggning med biometri fungerar fortfarande.";
            case "PIN_WEAK" -> "Koden är för lätt att gissa. Undvik samma siffra, följder som 123456, upprepningar och ditt födelsedatum.";
            case "ATTEMPT_LIMIT" -> "Försöksgränsen är nådd. Försök igen senare.";
            default -> "Tjänsten kräver en säkerhetskod. Välj en under Inställningar och försök igen.";
        };
    }

    /** Uses the separate authority when the build has one and the code is saved; else the signed wallet action. */
    private void revoke() {
        String id = credential(), code = saved(this).getString("revocation", null);
        if (BuildConfig.REVOCATION_URL.isEmpty() || code == null || !code.startsWith(id + ".")) {
            perform("revoke", null, null, null, null, "Spärra ditt ID permanent");
            return;
        }
        if (busy) return;
        busy = true; action = "revoke"; message = null;
        key = new HolderKey(this);
        home();
        HolderKey used = key;
        byte[] presence = new byte[32];
        new SecureRandom().nextBytes(presence);
        // Biometric confirmation only; the signature itself is not sent anywhere.
        used.restore(id, spki -> used.sign("Spärra ditt ID permanent", presence, signature -> async(() -> {
            Api.revokeAtAuthority(id, code.substring(id.length() + 1));
            return Boolean.TRUE;
        }, ok -> {
            finishOperation();
            if (!saved(this).edit().putString("revoked", id).commit()) throw new IllegalStateException();
            snapshot = null; focused = null;
            message = "Ditt ID är spärrat permanent. Under Inställningar kan du ta bort den spärrade nyckeln.";
            home();
        }), this::cancelled), this::cancelled);
    }

    private static String title(String state) {
        return switch (state) {
            case "PENDING_REVIEW" -> "Inväntar aktivering";
            case "ACTIVE" -> "Aktivt";
            case "REVOKED" -> "Spärrat";
            default -> "Utgånget";
        };
    }

    private static String guidance(String state) {
        return switch (state) {
            case "PENDING_REVIEW" -> "Registreringen är klar och väntar på aktivering. Du behöver inte läsa chipet igen.";
            case "ACTIVE" -> "Starta en inloggning hos tjänsten och skanna QR-koden med telefonens kamera.";
            case "REVOKED" -> "Ditt ID är spärrat och kan inte användas. Ta bort den spärrade nyckeln under Inställningar.";
            default -> "Ditt ID har gått ut. Spärra det under Inställningar och registrera ett nytt.";
        };
    }
}
