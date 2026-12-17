package se.folkidentitet.tjipp;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.nfc.NfcAdapter;
import android.os.Bundle;
import android.text.InputFilter;
import android.text.InputType;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.json.JSONObject;
import static java.nio.charset.StandardCharsets.UTF_8;
import static se.folkidentitet.tjipp.Enrollment.b64;
import static se.folkidentitet.tjipp.LabApi.Route.*;

public final class Registration extends Activity {
    private static final int NAVY=0xff070e3d, INK=0xff10343b, PAPER=0xfffaf8f2;
    private static final int CAMERA_REQUEST=12;
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private LinearLayout body;
    private Attempt current;
    private Attempt permission;
    private boolean stopped;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        home();
    }
    @Override protected void onStart() {
        super.onStart();
        if (stopped) { stopped=false; home(); }
    }
    @Override protected void onStop() {
        stopped=true;
        clear();
        body=null;
        setContentView(new View(this));
        super.onStop();
    }
    @Override protected void onDestroy() {
        clear();
        work.shutdownNow();
        super.onDestroy();
    }
    @Override public void onBackPressed() {
        if (current != null) home(); else super.onBackPressed();
    }
    private void clear() {
        permission=null;
        Attempt previous=current;
        current=null;
        if (previous != null) previous.close();
    }

    private int dp(int value) { return Math.round(value*getResources().getDisplayMetrics().density); }
    private void page(String title,String message) {
        ScrollView root=new ScrollView(this);
        root.setBackgroundColor(PAPER);
        root.setOnApplyWindowInsetsListener((v,i)->{
            v.setPadding(i.getSystemWindowInsetLeft(),i.getSystemWindowInsetTop(),
                i.getSystemWindowInsetRight(),i.getSystemWindowInsetBottom());
            return i;
        });
        body=new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(24),dp(28),dp(24),dp(32));
        body.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        root.addView(body);
        label("TJIPP    /    PRIVAT TESTMILJÖ",13);
        label(title,29).setAccessibilityHeading(true);
        if (!message.isEmpty()) label(message,17);
        setContentView(root);
    }

    private TextView label(String value,int size) {
        TextView t=new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(size==17 ? INK : NAVY);
        if (size!=17) t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0,dp(8),0,dp(10));
        t.setLineSpacing(dp(2),1);
        body.addView(t);
        return t;
    }

    private Button action(String title,boolean primary,Runnable run) {
        Button b=new Button(this);
        b.setAllCaps(false);
        b.setText(title);
        b.setTextSize(17);
        b.setMinHeight(dp(54));
        b.setPadding(dp(16),dp(12),dp(16),dp(12));
        b.setTextColor(primary ? Color.WHITE : NAVY);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setFilterTouchesWhenObscured(true);
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(primary ? NAVY : 0xffeae8f5);
        bg.setCornerRadius(dp(18));
        b.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x407974a2),bg,null));
        LinearLayout owner=body;
        b.setOnClickListener(v->{ if (!stopped && owner==body && b.isEnabled()) run.run(); });
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);
        params.topMargin=dp(12);
        body.addView(b,params);
        return b;
    }
    private EditText field(String name,int type,int limit) {
        TextView description=label(name,17);
        EditText input=new EditText(this);
        input.setId(View.generateViewId());
        description.setLabelFor(input.getId());
        input.setSaveEnabled(false);
        input.setSingleLine(true);
        input.setTextColor(INK);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setInputType(type);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
        body.addView(input);
        return input;
    }

    private CheckBox option(String title) {
        CheckBox b=new CheckBox(this);
        b.setText(title);
        b.setTextSize(16);
        b.setTextColor(INK);
        b.setMinHeight(dp(60));
        b.setSaveEnabled(false);
        b.setFilterTouchesWhenObscured(true);
        body.addView(b);
        return b;
    }

    private void home() {
        clear();
        page("Registrera ett test-ID","Här kan du prova registrering med ett testpass och en privat server. Du får ingen giltig e-legitimation.");
        if (BuildConfig.LAB_HOST.equals("unconfigured.invalid")) {
            label("Ingen testserver är vald. Installera ett labbbygge som är kopplat till din testmiljö.",17);
            return;
        }
        label("Anslutning till "+LabApi.ORIGIN,17);
        EditText code=field("Kopplingskod från testservern",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD,128);
        action("Läs villkoren",true,()->start(code,false));
        action("Test-ID och samtycken",false,()->start(code,true));
        label("Koden sparas inte. Du behöver den även när du vill återkalla ett samtycke.",17);
    }
    private void start(EditText code,boolean receipts) {
        String pairing=code.getText().toString();
        if (!pairing.matches("[A-Za-z0-9_-]{43,128}")) {
            code.setError("Kontrollera kopplingskoden."); return;
        }
        code.setText("");
        current=new Attempt(new LabApi(pairing));
        if (receipts) current.receipts(); else current.notice();
    }

    @Override public void onRequestPermissionsResult(int number,String[] names,int[] grants) {
        super.onRequestPermissionsResult(number,names,grants);
        if (number!=CAMERA_REQUEST || permission==null) return;
        Attempt attempt=permission;
        permission=null;
        if (attempt!=current) return;
        if (checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED) attempt.camera();
        else attempt.fail("Kameran behöver tillåtelse för att ta de tre bilderna.");
    }

    private interface Next<T> { void accept(T value) throws Exception; }
    private final class Attempt {
        final LabApi api;
        final LabKey key=new LabKey(Registration.this);
        final PassportReader reader=new PassportReader(Registration.this);
        final Enrollment flow=new Enrollment();
        CaptureCamera camera;
        ConsentNotice notice;
        List<String> poses;
        byte[] signing;
        List<byte[]> images;
        String step;
        Future<?> job;

        Attempt(LabApi api) { this.api=api; }
        void close() {
            if (job!=null) job.cancel(true);
            reader.cancel();
            if (camera!=null) camera.cancel();
            key.close();
            if (images!=null) wipe(images);
            if (signing!=null) Arrays.fill(signing,(byte)0);
            api.stop(flow.cancel());
        }
        void fail(String message) {
            if (current!=this) return;
            clear();
            page("Försöket avbröts",message);
            label("Om ett samtycke kan ha skickats kan du kontrollera kvittot under Test-ID och samtycken.",17);
            action("Till startsidan",true,Registration.this::home);
        }
        void error() { fail("Vi kunde inte slutföra steget ”"+step+"”. Kontrollera anslutningen och försök igen."); }
        void screen(String title,String detail) {
            step=title;
            page(title,detail);
        }
        void cancelButton() { action("Avbryt",false,Registration.this::home); }
        void waitFor(String title,String detail) {
            screen(title,detail);
            ProgressBar indicator=new ProgressBar(Registration.this);
            body.addView(indicator);
            cancelButton();
        }
        <T> Consumer<T> checked(Next<T> next) {
            return value->{
                if (current!=this) return;
                try { next.accept(value); } catch (Exception failure) { error(); }
            };
        }
        <T> void async(Callable<T> task,Next<T> next) {
            job=work.submit(()->{
                try {
                    T value=task.call();
                    runOnUiThread(()->{
                        if (current!=this && value instanceof byte[] data) Arrays.fill(data,(byte)0);
                        else checked(next).accept(value);
                    });
                } catch (Exception failure) { runOnUiThread(this::error); }
            });
        }
        void sign(String description,byte[] payload,Next<byte[]> next) {
            signing=payload;
            key.sign(description,payload,checked(signature->{
                signing=null;
                try { next.accept(signature); }
                finally { Arrays.fill(payload,(byte)0); }
            }),this::fail);
        }

        void notice() {
            waitFor("Hämtar villkoren",LabApi.ORIGIN);
            async(()->ConsentNotice.parse(api.post(NOTICE,new JSONObject())),value->{
                notice=value;
                screen("1 av 4 · Ditt samtycke",notice.text());
                CheckBox terms=option("Jag godkänner användarvillkoren.");
                CheckBox biometric=option("Jag samtycker till den biometriska kontrollen som beskrivs ovan.");
                Button go=action("Kontrollera telefonen",true,()->{
                    begin(terms.isChecked(),biometric.isChecked());
                });
                CompoundButton.OnCheckedChangeListener update=(v,on)->{
                    go.setEnabled(terms.isChecked() && biometric.isChecked());
                    go.setAlpha(go.isEnabled()?1f:0.45f);
                };
                terms.setOnCheckedChangeListener(update);
                biometric.setOnCheckedChangeListener(update);
                update.onCheckedChanged(terms,false);
                cancelButton();
            });
        }

        void begin(boolean terms,boolean biometric) {
            if (!terms || !biometric) return;
            try {
                NfcAdapter adapter=NfcAdapter.getDefaultAdapter(Registration.this);
                if (adapter==null || !adapter.isEnabled()) { fail("NFC saknas eller är avstängt."); return; }
                if (!getPackageManager().hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)) {
                    fail("Telefonen behöver en främre kamera."); return;
                }
            } catch (RuntimeException unavailable) { fail("Telefonens NFC kunde inte kontrolleras."); return; }
            waitFor("2 av 4 · Telefonens nyckel","Bekräfta först att du kan använda nyckeln och därefter ditt samtycke.");
            async(()->api.post(START,new JSONObject()),response->{
                String challenge=flow.start(response);
                key.enroll(challenge,checked(evidence->{
                    sign("Bekräfta nyckeln för testregistreringen.",challenge.getBytes(UTF_8),signature->{
                        JSONObject proof=flow.proof(evidence.publicKey,evidence.chain,signature);
                        async(()->api.post(ATTEST,proof),result->consent(result,evidence.credentialId,terms,biometric));
                    });
                }),this::fail);
            });
        }

        void consent(JSONObject registered,String credential,boolean terms,boolean biometric) throws Exception {
            String id=ConsentReceipt.generateId();
            byte[] data=flow.choice(registered,id,notice.acceptance(terms,biometric));
            sign("Godkänn villkoren och den biometriska kontrollen.",data,signature->{
                JSONObject choice=flow.signed(data,signature);
                key.retain();
                async(()->{
                    ConsentReceipt receipt=ConsentReceipt.submit(Registration.this,LabApi.ORIGIN,credential,notice,id);
                    JSONObject response=api.post(CONSENT,choice);
                    flow.accepted(response,id);
                    receipt.recorded(Registration.this,response);
                    return receipt;
                },receipt->documentFields());
            });
        }

        void documentFields() {
            screen("3 av 4 · Testpasset","Skriv av uppgifterna från testsidan med porträttet. Datumen skrivs med två siffror för år, månad och dag.");
            EditText number=field("Passnummer",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,9);
            EditText birth=field("Födelsedatum (ÅÅMMDD)",InputType.TYPE_CLASS_NUMBER,6);
            EditText expiry=field("Giltigt till (ÅÅMMDD)",InputType.TYPE_CLASS_NUMBER,6);
            action("Läs chipet",true,()->{
                String n=number.getText().toString(), b=birth.getText().toString(), e=expiry.getText().toString();
                if (!PassportReader.valid(n,b,e)) { expiry.setError("Kontrollera passnumret och båda datumen."); return; }
                number.setText(""); birth.setText(""); expiry.setText("");
                waitFor("Läser chipet","Håll telefonens baksida mot testpasset. Låt telefonen ligga stilla tills du får nästa instruktion.");
                async(()->flow.document(reader.read(n,b,e)),this::proveDocument);
            });
            cancelButton();
        }

        void proveDocument(byte[] payload) {
            waitFor("Kontrollerar testpasset","Lyft telefonen och bekräfta att du vill skicka passets signerade uppgifter och porträtt till testservern.");
            sign("Skicka testpassets uppgifter för kontroll.",payload,signature->{
                JSONObject document=flow.signed(payload,signature);
                async(()->api.post(DOCUMENT,document),initial->{
                    flow.chip(initial);
                    waitFor("Läs samma chip igen","Lägg tillbaka telefonen mot samma testpass. Vänta medan servern kontrollerar chipet.");
                    async(()->reader.relay(initial,request->api.post(RELAY,request)),result->{
                        poses=flow.capture(result);
                        screen("4 av 4 · Ansiktskontroll","Lägg undan passet. Följ anvisningarna för tre bilder i jämnt ljus. Du får bekräfta innan bilderna skickas till testservern.");
                        action("Öppna kameran",true,this::requestCamera);
                        cancelButton();
                    });
                });
            });
        }
        void requestCamera() {
            if (checkSelfPermission(Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED) camera();
            else if (permission==null) {
                permission=this;
                requestPermissions(new String[]{Manifest.permission.CAMERA},CAMERA_REQUEST);
            }
        }
        void camera() {
            waitFor("Ansiktskontroll","Följ instruktionerna i kameran.");
            camera=new CaptureCamera(Registration.this);
            camera.start(poses,(frames,message)->{
                if (frames==null) { fail(message); return; }
                if (current!=this) { wipe(frames); return; }
                images=frames;
                waitFor("Bekräfta bilderna","Bekräfta att de tre bilderna ska skickas till testservern för ansiktskontroll.");
                async(()->{
                    try { return flow.frames(frames); } finally { wipe(frames); }
                },payload->sign("Skicka bilderna för ansiktskontroll.",payload,signature->{
                    JSONObject request=flow.signed(payload,signature);
                    waitFor("Kontrollerar uppgifterna","Vänta på testserverns svar.");
                    async(()->api.post(FINISH,request),result->{
                        flow.finish(result);
                        clear();
                        page("Inväntar granskning","Testservern har tagit emot registreringen. Ingen e-legitimation har utfärdats.");
                        action("Till startsidan",true,Registration.this::home);
                    });
                }));
            });
        }
        void wipe(List<byte[]> images) { for (byte[] image:images) Arrays.fill(image,(byte)0); }

        void receipts() {
            waitFor("Hämtar kvitton","Kvittona läses från telefonen.");
            async(()->ConsentReceipt.read(Registration.this,LabApi.ORIGIN),items->{
                screen("Dina samtycken",items.isEmpty()?"Inga kvitton på den här telefonen.":"Välj ett kvitto för att läsa villkoren.");
                for (ConsentReceipt receipt:items) {
                    String state=receipt.state.equals("recorded")?"Registrerat":receipt.state.equals("withdrawn")?"Återkallat":"Obekräftat";
                    action(state+" · "+receipt.id.substring(0,10),false,()->{
                        screen("Samtycke",state+" · "+receipt.id+"\n\n"+receipt.notice.text());
                        action("Hämta status för test-ID",true,()->wallet(receipt,false));
                        action("Spärra test-ID",false,()->{
                            screen("Spärra test-ID?", "Du kan inte ångra spärren. Den gäller bara test-ID:t för kvitto "+receipt.id.substring(0,10)+". Ditt samtycke hanteras separat.");
                            action("Bekräfta spärr med biometri",true,()->wallet(receipt,true));
                            action("Avbryt",false,this::receipts);
                        });
                        if (!receipt.state.equals("withdrawn"))
                            action("Återkalla samtycket",false,()->withdraw(receipt));
                        action("Alla kvitton",false,this::receipts);
                    });
                }
                action("Till startsidan",true,Registration.this::home);
            });
        }
        void wallet(ConsentReceipt receipt,boolean revoke) {
            String title=revoke ? "Spärra test-ID" : "Hämta status";
            waitFor(title,"Bekräfta med telefonens biometri. Om registreringen aldrig slutfördes finns inget test-ID för kvittot.");
            LabWallet target=new LabWallet(LabApi.ORIGIN,receipt.keyAlias,revoke);
            key.restore(receipt.keyAlias,checked(spki->{
                async(()->api.post(CHALLENGE,target.request()),response->{
                    byte[] data=target.validate(response,System.currentTimeMillis()/1000);
                    sign(title+" för kvitto "+receipt.id.substring(0,10),data,signature->{
                        JSONObject request=target.execute(signature,System.currentTimeMillis()/1000);
                        async(()->api.post(EXECUTE,request),result->{
                            String status=target.state(result);
                            clear();
                            page(status,"Testserverns svar gäller kvitto "+receipt.id.substring(0,10)+".");
                            action("Till startsidan",true,Registration.this::home);
                        });
                    });
                });
            }),this::fail);
        }

        void withdraw(ConsentReceipt receipt) {
            waitFor("Återkalla samtycke","Bekräfta med den nyckel som användes när du gav samtycket.");
            key.restore(receipt.keyAlias,checked(spki->{
                byte[] payload=receipt.withdrawalPayload(LabApi.ORIGIN);
                sign("Återkalla samtycket för detta kvitto.",payload,signature->{
                    JSONObject request=new JSONObject().put("publicKey",b64(spki))
                        .put("payload",b64(payload)).put("signature",b64(signature));
                    async(()->{
                        JSONObject response=api.post(WITHDRAW,request);
                        receipt.withdrawn(Registration.this,response);
                        return response;
                    },response->{
                        clear();
                        page("Samtycket är återkallat","Testservern har bekräftat återkallelsen.");
                        action("Till startsidan",true,Registration.this::home);
                    });
                });
            }),this::fail);
        }
    }
}
