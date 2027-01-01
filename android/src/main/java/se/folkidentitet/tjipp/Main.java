package se.folkidentitet.tjipp;

import android.content.ComponentName;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.graphics.Bitmap;
import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.TextView;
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
    private Api activeApi;
    private boolean busy;

    private interface Next<T> { void accept(T value) throws Exception; }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        link(getIntent());
        home();
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (busy || focused != null || scanner != null || (snapshot != null && snapshot.meeting()!=null)) return;
        link(intent);
        home();
    }
    @Override protected void onStart() {
        super.onStart();
        if (stopped) { stopped = false; home(); }
    }
    @Override protected void onStop() {
        stopped = true;
        // An operation already sent can finish, but never re-open the card after backgrounding.
        obscured = busy;
        stopScanner();
        timer.removeCallbacks(expire);
        snapshot = null; focused = null; pendingLink = message = codeMessage = null;
        tab=0;
        body=null;
        setContentView(new View(this));
        super.onStop();
    }
    @Override protected void onDestroy() {
        if (key != null) key.close();
        work.shutdownNow();
        super.onDestroy();
    }
    @Override public void onBackPressed() {
        if (busy) { cancelRead(); return; }
        if (snapshot != null && snapshot.meeting()!=null) {
            perform("meeting-cancel",null,snapshot.meeting().id(),null,null,"Avsluta id-kontrollen på plats");
        } else if (focused != null || child) { focused = null; codeMessage = null; home(); }
        else if (tab!=0) select(0);
        else super.onBackPressed();
    }

    private String pairing() { return Api.pairing(this); }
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
        if (intent != null) intent.setData(null);
    }

    // Screens

    private static final String[] TABS = {"Mitt ID", "Legitimera", "Aktivitet", "Inställningar"};
    private static final int[] ICONS = {R.drawable.card, R.drawable.scan, R.drawable.clock, R.drawable.sliders};
    private static final int CAMERA = 15;
    private int tab;
    private boolean awaitingCamera, child, obscured;
    private CaptureCamera scanner;
    private final Handler timer = new Handler(Looper.getMainLooper());
    private final Runnable expire = () -> {
        if (stopped || busy || snapshot == null) return;
        if (!snapshot.validAt(now())) {
            snapshot = null;
            focused = null;
            message = "Hämta aktuell status för ditt ID.";
        } else if (snapshot.meeting() != null && snapshot.meeting().expiresAt() <= now()) {
            snapshot = null;
            message = "QR-koden har gått ut. Öppna ditt ID för att visa en ny kod.";
        } else if (focused != null && focused.expired(now())) {
            focused = null;
            message = "Begäran har gått ut.";
        }
        stopScanner();
        home();
    };

    private void stopScanner() {
        awaitingCamera = false;
        if (scanner != null) scanner.cancel();
        scanner = null;
    }

    private void select(int selected) {
        if (stopped || busy) return;
        tab = selected;
        message = codeMessage = null;
        focused = null;
        home();
    }

    private void navigation() {
        LinearLayout bar = new LinearLayout(this);
        bar.setBackgroundColor(theme.surface);
        bar.setPadding(0,dp(8),0,dp(6));
        for (int i=0;i<TABS.length;i++) {
            int target=i;
            Button item = new Button(this);
            item.setText(TABS[i]);
            item.setAllCaps(false);
            item.setTextSize(11);
            item.setPadding(0,dp(4),0,dp(4));
            item.setMinWidth(0);
            item.setMinHeight(dp(52));
            item.setBackgroundColor(Color.TRANSPARENT);
            item.setSelected(i==tab);
            item.setTextColor(i==tab ? theme.accent : theme.muted);
            var icon = getDrawable(ICONS[i]).mutate();
            icon.setTint(item.getCurrentTextColor());
            item.setCompoundDrawablesWithIntrinsicBounds(null,icon,null,null);
            item.setCompoundDrawablePadding(dp(4));
            item.setFilterTouchesWhenObscured(true);
            item.setOnClickListener(v -> select(target));
            bar.addView(item,new LinearLayout.LayoutParams(0,-2,1));
        }
        frame.addView(bar,new LinearLayout.LayoutParams(-1,-2));
    }

    private void home() {
        if (stopped || isDestroyed()) return;
        timer.removeCallbacks(expire);
        child = false;
        if (!busy && snapshot != null && snapshot.active()) {
            if (!snapshot.validAt(now())) {
                snapshot = null;
                focused = null;
                message = "Giltighetstiden är slut. Hämta aktuell ID-status.";
            } else {
                long end = snapshot.expiresAt();
                if (snapshot.meeting()!=null) end=Math.min(end,snapshot.meeting().expiresAt());
                if (focused!=null) end=Math.min(end,focused.expiresAt());
                timer.postDelayed(expire,Math.max(1,end*1000-System.currentTimeMillis()));
            }
        }
        if (busy) {
            page(TABS[tab], reading() ? "Hämtar status…" : "Vänta medan Tjipp bekräftar ditt val.");
            body.addView(new ProgressBar(this));
            if (reading()) action("Avbryt hämtningen",false,this::cancelRead);
            return;
        }
        if (focused != null) { request(focused); return; }
        if (snapshot != null && snapshot.meeting() != null) { meeting(snapshot.meeting()); return; }
        String id = credential();
        if (id!=null && !Api.ORIGIN.equals(saved(this).getString("origin",Api.ORIGIN))) {
            page("Mitt ID","Ditt ID hör till en annan anslutning. Kontakta Folkidentitet för att få hjälp.");
            return;
        }
        if (Api.configured() && !Api.validPairing(pairing())) { pairingScreen(); return; }
        if (pendingLink != null && Api.configured() && id != null && !revokedHere()) {
            tab = 1;
            inspect();
            return;
        }
        if (tab == 3) { settings(); navigation(); return; }
        if (tab == 2 && snapshot != null) { events(); navigation(); return; }
        CardName name = name();
        page(tab == 0 && name != null ? name.greeting() : TABS[tab], "");
        navigation();
        if (message != null) label(message,17);
        if (!Api.configured()) {
            label("Tjipp är inte tillgängligt just nu.",17);
            action("Så fungerar Tjipp",false,this::guide);
            return;
        }
        if (id == null) {
            if (tab!=0) {
                label("Du behöver registrera ett ID först.",17);
                action("Till Mitt ID",true,() -> select(0));
                return;
            }
            body.addView(new WalletCard(this,"",null,null,null));
            action("Registrera med pass eller nationellt id-kort", true,
                () -> startActivity(new Intent(this, Registration.class)));
            action("Så fungerar Tjipp",false,this::guide);
        } else if (revokedHere()) {
            label("Ditt ID är spärrat permanent. Ta bort nyckeln under Inställningar innan du registrerar ett nytt.",17);
            action("Förbered ett nytt ID",true,() -> select(3));
        } else if (snapshot == null) {
            if (tab == 0) body.addView(new WalletCard(this,"Låst",null,id,null));
            else label(tab==1 ? "Lås upp för att se dina begäranden." : "Lås upp för att se din aktivitet.",17);
            action("Öppna Tjipp",true,this::refresh);
            if (tab==0) action("Så fungerar Tjipp",false,this::guide);
        } else if (!snapshot.active()) {
            label(title(snapshot.state()),22);
            label(guidance(snapshot.state()),17);
            if (tab==1) action("Till Mitt ID",true,() -> select(0));
            else if (!"PENDING_REVIEW".equals(snapshot.state())) action("Förbered ett nytt ID",true,() -> select(3));
        } else if (tab == 1) {
            requests();
        } else {
            body.addView(new WalletCard(this,"✓  Aktivt",snapshot,id,name));
            if (snapshot.hasMeetingPortrait())
                action("Vänd kortet för id-kontroll på plats",false,() ->
                    perform("meeting-open",null,null,null,null,"Visa QR-kod för id-kontroll på plats"));
        }
    }

    private void refresh() {
        perform("snapshot",null,null,null,null,"Öppna ditt Tjipp");
    }

    private boolean reading() {
        return "snapshot".equals(action) || "inspect".equals(action);
    }

    private void cancelRead() {
        // A write may already have reached the server and must finish normally.
        if (!busy || !reading()) return;
        activeApi.stop(null);
        finishOperation();
        pendingLink = null;
        focused = null;
        message = "Hämtningen avbröts. Ingen ny status har hämtats.";
        home();
    }

    private CardName name() {
        if (snapshot == null || snapshot.identity()==null || !snapshot.validAt(now())) return null;
        return new CardName(credential(),snapshot.identity().name(),saved(this));
    }

    private void requests() {
        action("Skanna QR-kod",true,this::scan);
        label("Skanna koden där du själv startade ärendet. Kontrollera vem som frågar innan du godkänner.",15);
        for (Holder.Request r : snapshot.requests()) {
            if (r.expired(now())) continue;
            action((r.signing() ? "Skriv under för " : "Legitimera hos ") + r.relyingParty()
                + "\nKod " + r.code(),false,() -> { focused = r; home(); });
        }
        action("Öppna en länk i stället",false,() -> {
            child = true;
            page("Öppna begäran","Klistra in en Tjipp-länk från tjänsten.");
            EditText field = field("Länk till legitimering",InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,1024);
            action("Öppna begäran",true,() -> {
                String id = Holder.requestId(field.getText().toString());
                field.setText("");
                if (id == null) { field.setError("Länken är inte en giltig Tjipp-begäran."); return; }
                pendingLink = id;
                home();
            });
            action("Avbryt",false,this::home);
        });
    }

    private void scan() {
        if (scanner!=null || awaitingCamera || busy || stopped || snapshot==null || !snapshot.validAt(now())) return;
        tab=1;
        if (checkSelfPermission(Manifest.permission.CAMERA)!=PackageManager.PERMISSION_GRANTED) {
            awaitingCamera=true;
            requestPermissions(new String[]{Manifest.permission.CAMERA},CAMERA);
            return;
        }
        scanner=new CaptureCamera(this);
        scanner.scan((id,error) -> {
            scanner=null;
            if (stopped) return;
            message=error;
            pendingLink=id;
            home();
        });
    }

    @Override public void onRequestPermissionsResult(int number,String[] names,int[] grants) {
        super.onRequestPermissionsResult(number,names,grants);
        if (number!=CAMERA || !awaitingCamera) return;
        awaitingCamera=false;
        if (checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED) scan();
        else {
            message="Tillåt kameran i telefonens inställningar eller öppna en länk från tjänsten.";
            home();
        }
    }

    private void meeting(Holder.Meeting meeting) {
        page("ID på plats","");
        if (message != null) label(message,17);
        Holder.Request r=meeting.request();
        if (r==null) {
            int size=640;
            ImageView image=new ImageView(this);
            image.setImageBitmap(Bitmap.createBitmap(WalletQR.render(meeting.payload(),size),size,size,Bitmap.Config.ARGB_8888));
            image.setContentDescription("Tillfällig QR-kod för id-kontroll på plats");
            body.addView(image,new LinearLayout.LayoutParams(-1,dp(265)));
            label("Låt kontrollanten skanna koden. Ingen bild delas innan du har godkänt.",17);
            action("Hämta begäran",true,() ->
                perform("meeting-status",null,meeting.id(),null,null,"Kontrollera vem som skannat koden"));
        } else {
            label(r.relyingParty(),22);
            label(r.purpose(),17);
            label(r.code(),30).setTypeface(Typeface.MONOSPACE);
            label("Dela bara om mottagaren stämmer och båda skärmarna visar samma kod.",17);
            action("Dela namn och ansiktsbild",true,() ->
                perform("meeting-share",r,null,null,null,"Dela namn och ansiktsbild med "+r.relyingParty()));
        }
        action("Avbryt",false,() ->
            perform("meeting-cancel",null,meeting.id(),null,null,"Avsluta id-kontrollen på plats"));
    }

    private void request(Holder.Request r) {
        page(r.signing() ? "Skriv under" : "Legitimera", "");
        label(r.relyingParty(), 22);
        label(r.purpose(), 17);
        label("Kontrollkod",15);
        label(r.code(),30).setTypeface(Typeface.MONOSPACE);
        label("Fortsätt bara om samma kod visas hos tjänsten.",17);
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
        page("Aktivitet", snapshot.events().isEmpty() ? "Inga händelser ännu. Här visas dina legitimeringar och underskrifter." : "");
        if (message!=null) label(message,17);
        if (!revokedHere()) action("Hämta senaste aktivitet",false,this::refresh);
        DateFormat format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT);
        for (Holder.Event e : snapshot.events())
            label(format.format(new Date(e.time() * 1000)) + "\n" + e.title(), 17);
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
        if (Api.validPairing(pairing())) action("Avbryt", false, this::home);
    }

    private void settings() {
        page("Inställningar", "");
        boolean ready = Api.configured() && Api.validPairing(pairing()) && credential() != null && !busy;
        if (message!=null) label(message,17);
        if (ready && !revokedHere()) {
            CardName name = name();
            if (name != null && name.words.length>2)
                action("Tilltalsnamn",false,() -> chooseName(name,name.given<0 ? name.words.length-1 : name.family));
            action(snapshot==null ? "Lås upp Tjipp" : "Hämta ID-status",false,this::refresh);
            if (snapshot != null) {
                action("Lås appen",false,() -> { snapshot=null; select(0); });
                if (snapshot.active() && !snapshot.codeLocked()) {
                    action(snapshot.codeSet() ? "Byt säkerhetskod" : "Välj säkerhetskod", false, this::codeScreen);
                    if (snapshot.codeSet() && snapshot.codeAttempts()<5)
                        label(snapshot.codeAttempts()+" försök kvar innan koden spärras.",15);
                }
                if (snapshot.codeLocked()) label(refusal("PIN_LOCKED",0),15);
                if (snapshot.hasMeetingPortrait())
                    action("Radera originalbilden för id-kontroller på plats",false,() -> {
                        child=true;
                        page("Radera originalbilden?","Du kan fortfarande logga in och skriva under. För att dela bilden på plats igen måste du registrera ett nytt ID.");
                        action("Radera originalbilden",true,() ->
                            perform("meeting-delete",null,null,null,null,"Radera originalbilden för id-kontroller på plats"));
                        action("Avbryt",false,this::home);
                    });
                if (snapshot.revocationCode()!=null && !snapshot.revoked()) {
                    action("Spara din spärrkod",false,() -> {
                        child=true;
                        page("Spärrkod","Spara koden på en säker plats utanför telefonen. Med koden kan du spärra ditt ID om du förlorar telefonen.");
                        label(snapshot.revocationCode(),17).setTypeface(Typeface.MONOSPACE);
                        revocationLink();
                        action("Tillbaka",false,this::home);
                    });
                }
            }
        }
        if (Api.configured() && !Api.publicService()) action("Kopplingskod",false,this::pairingScreen);
        if (Api.configured() && Api.validPairing(pairing()))
            action("Dina samtycken",false,() -> startActivity(new Intent(this,Registration.class)
                .putExtra(Registration.RECEIPTS,true)));
        if (ready && !revokedHere() && (snapshot == null || !snapshot.revoked()))
            action("Spärra mitt ID",false,this::revokeScreen);
        if (ready && (revokedHere() || (snapshot != null && snapshot.revoked())))
            action("Ta bort nyckeln från telefonen",false,() -> {
                child=true;
                page("Ta bort nyckeln?","Ditt ID är spärrat. Du behöver registrera ett nytt ID för att använda Tjipp igen.");
                action("Ta bort nyckeln",true,this::forget);
                action("Avbryt",false,this::home);
            });
        if (Api.configured()) action("Jag har förlorat min telefon",false,this::recovery);
        action("Färg och mönster",false,this::appearance);
        action("Så fungerar Tjipp",false,this::guide);
        action("Kontrollera telefonen",false,() -> {
            child=true;
            page("Kontrollera telefonen",DeviceCheck.capabilities(this));
            action("Tillbaka",true,this::home);
        });
        if (Api.configured()) action("Användarvillkor och personuppgifter",false,() ->
            startActivity(new Intent(this,Registration.class).putExtra(Registration.INFORMATION,true)));
        label("Version "+BuildConfig.VERSION_NAME+"\nÖppen källkod · EUPL-1.2\ngithub.com/Jtensetti/tjipp\nJMRTD och SCUBA (LGPL), Bouncy Castle (MIT), ZXing (Apache 2.0).",15);
    }

    private void revocationLink() {
        if (BuildConfig.REVOCATION_URL.isEmpty()) return;
        // Never put the holder's revocation code or credential in the browser intent.
        action("Öppna spärrsidan",false,() -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse(BuildConfig.REVOCATION_URL))
                    .addCategory(Intent.CATEGORY_BROWSABLE));
            } catch (ActivityNotFoundException | SecurityException unavailable) {
                label("Öppna spärrsidan i en webbläsare på en annan enhet.",17);
                label(BuildConfig.REVOCATION_URL,15);
            }
        });
    }

    private void recovery() {
        child=true;
        page("Förlorad telefon","");
        label("Spärra först",20);
        label("Har du sparat din spärrkod kan du använda spärrsidan från en annan telefon eller dator. Om du saknar koden eller inte fått en bekräftelse, kontakta den ansvariga i ditt registreringskvitto. Att radera appen spärrar inte ditt ID.",17);
        revocationLink();
        label("Ny telefon",20);
        label("Installera Tjipp och registrera dig på nytt med pass eller nationellt id-kort. Nyckeln kan inte flyttas mellan telefoner eller återställas från en säkerhetskopia.",17);
        action("Tillbaka",false,this::home);
    }

    private void guide() {
        child=true;
        page("Så fungerar Tjipp","");
        label("Registrera ditt ID",20);
        label("Skanna passets fotosida eller id-kortets baksida. Du kan också fylla i uppgifterna själv. Läs chipet två gånger med NFC och ta tre bilder. Du väljer om bilderna ska jämföras automatiskt eller av en handläggare.",17);
        label("När kontrollerna har godkänts blir ditt ID aktivt. Det gäller till och med handlingens sista giltighetsdag om du inte spärrar det tidigare. Du ser datumet i Mitt ID.",17);
        label("Legitimera eller skriv under",20);
        label("Starta själv ärendet hos tjänsten. Skanna QR-koden eller öppna länken. Kontrollera mottagaren och de sex siffrorna. Läs hela texten innan du godkänner med biometri.",17);
        label("ID på plats",20);
        label("Om du valt att spara passets originalbild kan du vända kortet under Mitt ID. Låt kontrollanten skanna din kod. Kontrollera mottagaren och jämför koden på båda skärmarna innan du delar bilden.",17);
        label("Om du blir avbruten",20);
        label("Lås upp Tjipp för att uppdatera statusen. Om du redan godkänt, kontrollera Aktivitet innan du börjar om. Om QR-koden har gått ut startar du en ny inloggning hos tjänsten.",17);
        label("Förlorad telefon",20);
        label("Spara spärrkoden utanför telefonen. Du kan spärra ditt ID under Inställningar. Spärren är permanent. Att radera appen spärrar inte ditt ID.",17);
        action("Klart",true,this::home);
    }

    private void chooseName(CardName name, int family) {
        child=true;
        page("Tilltalsnamn","Valet ändrar bara hälsningen och kortet på den här telefonen.");
        label("Efternamn",20);
        for (int i=1;i<name.words.length;i++) {
            int index=i;
            action(name.suffix(i),i==family,() -> chooseName(name,index));
        }
        label("Namn på kortet",20);
        for (int i=0;i<family;i++) {
            int index=i;
            action(name.words[i]+" "+name.suffix(family),name.given==i && name.family==family,() -> {
                name.select(saved(this),index,family);
                select(0);
            });
        }
        action("Hela namnet",name.given<0,() -> { name.reset(saved(this)); select(0); });
        action("Tillbaka",false,this::home);
    }

    private void launcher(int selected) {
        PackageManager manager=getPackageManager();
        try {
            // Enable the new launcher before disabling the old one, also on Android 9–12.
            for (int step=0;step<TjippTheme.COLORS.length;step++) {
                int i=(selected+step)%TjippTheme.COLORS.length;
                ComponentName icon=new ComponentName(this,getPackageName()+".Icon"+TjippTheme.COLORS[i]);
                int current=manager.getComponentEnabledSetting(icon);
                boolean enabled=current==PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    || current==PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && i==0;
                if (enabled!=(i==selected))
                    manager.setComponentEnabledSetting(icon,i==selected ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                        : PackageManager.COMPONENT_ENABLED_STATE_DISABLED,PackageManager.DONT_KILL_APP);
            }
        } catch (IllegalArgumentException | SecurityException unavailable) {
            android.widget.Toast.makeText(this,"Det gick inte att byta appikon.",android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private void appearance() {
        child=true;
        page("Ditt uttryck","Välj färg och mönster. Ditt val sparas på den här telefonen.");
        LinearLayout preview = new LinearLayout(this);
        preview.setGravity(Gravity.CENTER_VERTICAL);
        preview.setBackground(theme.card(this));
        preview.setPadding(dp(20),dp(22),dp(20),dp(22));
        preview.addView(theme.symbol(this,theme.color),dp(64),dp(64));
        TextView sample=new TextView(this);
        sample.setText(getString(R.string.appearance,TjippTheme.COLORS[theme.color],TjippTheme.PATTERNS[theme.pattern]));
        sample.setTextSize(17);
        sample.setTextColor(theme.ink);
        sample.setPadding(dp(12),0,0,0);
        preview.addView(sample);
        body.addView(preview,new LinearLayout.LayoutParams(-1,-2));
        label("Färg",20);
        int columns=getResources().getConfiguration().screenWidthDp>=360 ? 3 : 2;
        LinearLayout row=null;
        for (int i=0;i<TjippTheme.COLORS.length;i++) {
            int index=i;
            if (i%columns==0) {
                row=new LinearLayout(this);
                row.setWeightSum(columns);
                body.addView(row,new LinearLayout.LayoutParams(-1,-2));
            }
            LinearLayout choice=new LinearLayout(this);
            choice.setOrientation(LinearLayout.VERTICAL);
            choice.setGravity(Gravity.CENTER);
            choice.setSelected(theme.color==i);
            choice.setFilterTouchesWhenObscured(true);
            choice.setPadding(dp(4),dp(12),dp(4),dp(12));
            choice.addView(theme.symbol(this,i),dp(42),dp(42));
            TextView title=new TextView(this);
            title.setText(theme.color==i ? getString(R.string.selected_color,TjippTheme.COLORS[i]) : TjippTheme.COLORS[i]);
            title.setTextColor(theme.ink);
            title.setPadding(0,dp(6),0,0);
            choice.addView(title);
            choice.setOnClickListener(v -> {
                if (!stopped) {
                    saved(this).edit().putInt("color",index).apply();
                    launcher(index);
                    appearance();
                }
            });
            row.addView(choice,new LinearLayout.LayoutParams(0,-2,1));
        }
        label("Mönster",20);
        for (int i=0;i<TjippTheme.PATTERNS.length;i++) {
            int index=i;
            action(TjippTheme.PATTERNS[i],i==theme.pattern,() -> {
                saved(this).edit().putInt("pattern",index).apply();
                appearance();
            });
        }
        action("Klart",false,this::home);
    }

    private void codeScreen() {
        child = true;
        boolean change = snapshot.codeSet();
        page(change ? "Byt säkerhetskod" : "Välj säkerhetskod",
            "Tjänster kan kräva säkerhetskoden för stora åtaganden. Efter fem fel spärras koden och du behöver registrera om ditt ID.");
        if (codeMessage != null) label(codeMessage, 17);
        EditText current = change ? field("Nuvarande kod", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD, 6) : null;
        EditText chosen = field("Ny kod, sex siffror", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD, 6);
        EditText again = field("Upprepa koden", InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD, 6);
        action("Spara", true, () -> {
            String old = current == null ? null : current.getText().toString(), value = chosen.getText().toString();
            if (current != null) current.setText("");
            chosen.setText("");
            boolean equal = value.equals(again.getText().toString());
            again.setText("");
            if (!equal) { codeMessage="Koderna är olika. Försök igen."; codeScreen(); return; }
            if ((old != null && !Holder.validCode(old)) || !Holder.validCode(value)) { codeMessage = "Koden ska vara sex siffror."; codeScreen(); return; }
            if (Holder.weakCode(value)) { codeMessage = refusal("PIN_WEAK", -1); codeScreen(); return; }
            codeMessage = null;
            perform("set-pin", null, null, old, value, "Spara säkerhetskoden för Tjipp");
        });
        action("Avbryt", false, () -> { codeMessage = null; home(); });
    }

    private void revokeScreen() {
        child = true;
        page("Spärra ID?", "Spärren är permanent. Ditt ID kan inte användas igen och du behöver registrera ett nytt med pass eller nationellt id-kort.");
        action("Spärra permanent", true, this::revoke);
        action("Avbryt", false, this::home);
    }

    private void forget() {
        String id = credential();
        try {
            HolderKey.forget(this, id);
            var clear = saved(this).edit();
            for (String field : saved(this).getAll().keySet()) if (field.startsWith("name."+id+".")) clear.remove(field);
            if (!clear.remove("origin").remove("credential").remove("revocation").remove("revoked").commit()) throw new IllegalStateException();
            snapshot = null; message = null;
            select(0);
        } catch (Exception failure) {
            message = "Nyckeln kunde inte tas bort. Försök igen.";
            home();
        }
    }

    // Operations

    private <T> void async(Callable<T> task, Next<T> next) {
        // Each operation owns a fresh key handle. Ignore a late reply from a cancelled read.
        HolderKey owner = key;
        work.execute(() -> {
            try {
                T value = task.call();
                runOnUiThread(() -> {
                    if (owner!=key) return;
                    try { next.accept(value); } catch (Exception failure) { failed(failure); }
                });
            } catch (Exception failure) { runOnUiThread(() -> { if (owner==key) failed(failure); }); }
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
        try { op = new Holder.Operation(Api.ORIGIN, id, name, request, inspect, snapshot==null ? null : snapshot.meeting()); }
        catch (IllegalArgumentException invalid) {
            if (inspect != null) { pendingLink = null; home(); }
            return;
        }
        Api api = new Api(pairing());
        activeApi = api;
        obscured = false;
        busy = true; action = name; message = null; codeMessage = null;
        key = new HolderKey(this);
        home();
        HolderKey used = key;
        used.restore(id, spki -> async(() -> api.post(CHALLENGE, op.challengeRequest()), challenge -> {
            if (obscured || stopped || isDestroyed()) { cancelled("Åtgärden avbröts."); return; }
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
        if (code != null) saved(this).edit().putString("revocation", code)
            .putString("authority", BuildConfig.REVOCATION_URL).apply();
        if (snapshot.revoked()) saved(this).edit().putString("revoked",op.credential).apply();
        switch (op.action) {
            case "approve" -> message = "Ditt godkännande har skickats. Gå tillbaka till tjänsten.";
            case "sign" -> message = "Din underskrift har skickats. Gå tillbaka till tjänsten.";
            case "reject" -> message = op.request.signing() ? "Du avböjde underskriften. Ingenting har skrivits under." : "Du nekade legitimeringen.";
            case "meeting-share" -> message = "Du har godkänt att mottagaren får hämta ditt namn och din bild.";
            case "meeting-delete" -> message = "Originalbilden har raderats.";
            case "set-pin" -> message = "Din säkerhetskod är sparad.";
            case "revoke" -> {
                saved(this).edit().putString("revoked", op.credential).apply();
                message = "Ditt ID är spärrat permanent.";
            }
            default -> { }
        }
        focused = null;
        if (obscured || stopped) { snapshot=null; home(); return; }
        if (op.action.equals("inspect")) {
            if (op.inspect.equals(pendingLink)) pendingLink = null;
            for (Holder.Request r : snapshot.requests()) if (r.id().equals(op.inspect)) focused = r;
            if (focused == null) message = "Begäran är inte längre tillgänglig. Starta en ny inloggning hos tjänsten.";
        }
        home();
    }

    private void finishOperation() {
        busy = false;
        activeApi = null;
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
        if (obscured || stopped) { snapshot=null; focused=null; home(); return; }
        if (failure instanceof Api.Refused refused) {
            String text = refusal(refused.code, refused.remaining);
            if (refused.code.equals("PIN_LOCKED")) { focused = null; message = text; snapshot = null; }
            else if (name.equals("set-pin")) { codeMessage = text; codeScreen(); return; }
            else codeMessage = text;
            home();
            return;
        }
        if (name.equals("snapshot") || name.startsWith("meeting-") || name.equals("revoke")) snapshot = null;
        focused = null;
        message = switch (name) {
            case "snapshot" -> "Kunde inte hämta aktuell status. Kontrollera internetanslutningen och försök igen.";
            case "inspect" -> "Begäran kunde inte öppnas. Den kan ha gått ut. Starta en ny inloggning hos tjänsten.";
            case "approve", "sign", "reject", "revoke", "set-pin", "meeting-share", "meeting-delete" ->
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
        if (BuildConfig.REVOCATION_URL.isEmpty() || code == null || !code.startsWith(id + ".")
                || !BuildConfig.REVOCATION_URL.equals(saved(this).getString("authority",null))) {
            perform("revoke", null, null, null, null, "Spärra ditt ID permanent");
            return;
        }
        if (busy) return;
        obscured = false;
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
            case "EARLIER_REGISTRATION" -> "Tidigare registrering";
            case "PENDING_REVIEW" -> "Inväntar granskning";
            case "ACTIVE" -> "Aktivt";
            case "REVOKED" -> "Spärrat";
            default -> "Utgånget";
        };
    }

    private static String guidance(String state) {
        return switch (state) {
            case "EARLIER_REGISTRATION" -> "Den här registreringen är inte aktiv. Spärra den under Inställningar och ta bort nyckeln för att registrera ett nytt ID.";
            case "PENDING_REVIEW" -> "Din ansökan väntar på manuell granskning. Välj Hämta ID-status under Inställningar för att följa ärendet. Där kan du också avbryta det under Dina samtycken.";
            case "ACTIVE" -> "Starta själv ärendet hos tjänsten och välj Skanna QR-kod.";
            case "REVOKED" -> "Ditt ID är spärrat och kan inte användas. Ta bort den spärrade nyckeln under Inställningar.";
            default -> "Ditt ID har gått ut. Spärra det under Inställningar och registrera ett nytt.";
        };
    }
}
