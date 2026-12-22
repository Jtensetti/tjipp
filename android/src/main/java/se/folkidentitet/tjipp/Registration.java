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
import static se.folkidentitet.tjipp.Api.Route.*;

public final class Registration extends Page {
    static final String RECEIPTS="receipts";
    private static final int CAMERA_REQUEST=12;
    private final ExecutorService work = Executors.newSingleThreadExecutor();
    private Attempt current;
    private Attempt permission;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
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
        clear();
        finish();
    }
    private void clear() {
        permission=null;
        Attempt previous=current;
        current=null;
        if (previous != null) previous.close();
    }

    private void home() {
        clear();
        String pairing=saved(this).getString("pairing","");
        if (!Api.configured() || !Api.validPairing(pairing)) { finish(); return; }
        current=new Attempt(new Api(pairing));
        if (getIntent().getBooleanExtra(RECEIPTS,false)) current.receipts(); else current.notice();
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
        final Api api;
        final HolderKey key=new HolderKey(Registration.this);
        final PassportReader reader=new PassportReader(Registration.this);
        final Enrollment flow=new Enrollment();
        CaptureCamera camera;
        ConsentNotice notice;
        List<String> poses;
        byte[] signing;
        List<byte[]> images;
        String step;
        Future<?> job;

        Attempt(Api api) { this.api=api; }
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
            label("Om ett samtycke kan ha skickats finns kvittot under Inställningar → Samtycken.",17);
            action("Tillbaka",true,Registration.this::finish);
        }
        void error() { fail("Vi kunde inte slutföra steget ”"+step+"”. Kontrollera anslutningen och försök igen."); }
        void screen(String title,String detail) {
            step=title;
            page(title,detail);
        }
        void cancelButton() { action("Avbryt",false,()->{ clear(); finish(); }); }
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
            waitFor("Hämtar villkoren",Api.ORIGIN);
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
                    sign("Bekräfta nyckeln för registreringen.",challenge.getBytes(UTF_8),signature->{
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
                    ConsentReceipt receipt=ConsentReceipt.submit(Registration.this,Api.ORIGIN,credential,notice,id);
                    JSONObject response=api.post(CONSENT,choice);
                    flow.accepted(response,id);
                    receipt.recorded(Registration.this,response);
                    return receipt;
                },receipt->documentFields());
            });
        }

        void documentFields() {
            screen("3 av 4 · Välj id-handling","Använd ditt svenska pass eller nationella id-kort från Polisen. Du behöver läsa chipet två gånger.");
            action("Pass",true,()->documentFields(DocumentType.PASSPORT));
            action("Nationellt id-kort",true,()->documentFields(DocumentType.NATIONAL_ID));
            cancelButton();
        }

        void documentFields(DocumentType type) {
            boolean card=type==DocumentType.NATIONAL_ID;
            screen(card ? "3 av 4 · Nationellt id-kort" : "3 av 4 · Pass",
                card ? "Skriv av kortnumret och datumen på framsidan. Kortnumret har åtta eller nio tecken. Använd inte personnumret eller CAN-koden."
                     : "Skriv av passnumret och datumen från sidan med porträttet.");
            // Leave room to reject a pasted personal number or long date instead of silently truncating it.
            EditText number=field(card ? "Kortnummer" : "Passnummer",
                InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS,12);
            EditText birth=field("Födelsedatum (ÅÅMMDD)",InputType.TYPE_CLASS_NUMBER,8);
            EditText expiry=field("Giltigt till (ÅÅMMDD)",InputType.TYPE_CLASS_NUMBER,8);
            action("Läs chipet",true,()->{
                String n=number.getText().toString(), b=birth.getText().toString(), e=expiry.getText().toString();
                if (!type.validNumber(n)) {
                    number.setError(card ? "Ange kortnumrets åtta eller nio tecken." : "Kontrollera passnumret.");
                    number.requestFocus(); return;
                }
                if (!DocumentType.validDate(b)) { birth.setError("Skriv födelsedatumet som ÅÅMMDD."); birth.requestFocus(); return; }
                if (!DocumentType.validDate(e)) { expiry.setError("Skriv sista giltighetsdagen som ÅÅMMDD."); expiry.requestFocus(); return; }
                number.setText(""); birth.setText(""); expiry.setText("");
                waitFor("Läser chipet",card ? "Lägg kortet på ett bord och håll telefonens baksida stilla mot kortet."
                    : "Håll telefonens baksida stilla mot passet tills du får nästa instruktion.");
                async(()->flow.document(reader.read(type,n,b,e)),payload->proveDocument(type,payload));
            });
            action("Byt id-handling",false,()->{
                number.setText(""); birth.setText(""); expiry.setText("");
                documentFields();
            });
            cancelButton();
        }

        void proveDocument(DocumentType type,byte[] payload) {
            boolean card=type==DocumentType.NATIONAL_ID;
            waitFor(card ? "Kontrollerar id-kortet" : "Kontrollerar passet",
                card ? "Lyft telefonen och bekräfta att du vill skicka kortets signerade uppgifter och porträtt till servern. Porträttet används bara för identitetskontrollen och visas inte i Mitt ID."
                     : "Lyft telefonen och bekräfta att du vill skicka passets signerade uppgifter och porträtt till servern.");
            sign(card ? "Skicka id-kortets uppgifter för kontroll." : "Skicka passets uppgifter för kontroll.",payload,signature->{
                JSONObject document=flow.signed(payload,signature);
                async(()->api.post(DOCUMENT,document),initial->{
                    flow.chip(initial);
                    waitFor("Läs samma chip igen","Lägg tillbaka telefonen mot "+(card ? "samma kort" : "samma pass")+". Vänta medan servern kontrollerar chipet.");
                    async(()->reader.relay(initial,request->api.post(RELAY,request)),result->{
                        poses=flow.capture(result);
                        screen("4 av 4 · Ansiktskontroll","Lägg undan id-handlingen. Följ anvisningarna för tre bilder i jämnt ljus. Du får bekräfta innan bilderna skickas till servern.");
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
                waitFor("Bekräfta bilderna","Bekräfta att de tre bilderna ska skickas till servern för ansiktskontroll.");
                async(()->{
                    try { return flow.frames(frames); } finally { wipe(frames); }
                },payload->sign("Skicka bilderna för ansiktskontroll.",payload,signature->{
                    JSONObject request=flow.signed(payload,signature);
                    waitFor("Kontrollerar uppgifterna","Vänta på serverns svar.");
                    async(()->api.post(FINISH,request),result->{
                        flow.finish(result);
                        if (!saved(Registration.this).edit().putString("credential",flow.credential()).commit())
                            throw new IllegalStateException();
                        clear();
                        page("Inväntar aktivering","Registreringen är klar. Ditt ID aktiveras efter granskning. Du behöver inte läsa chipet igen.");
                        action("Till Tjipp",true,Registration.this::finish);
                    });
                }));
            });
        }
        void wipe(List<byte[]> images) { for (byte[] image:images) Arrays.fill(image,(byte)0); }

        void receipts() {
            waitFor("Hämtar kvitton","Kvittona läses från telefonen.");
            async(()->ConsentReceipt.read(Registration.this,Api.ORIGIN),items->{
                screen("Dina samtycken",items.isEmpty()?"Inga kvitton på den här telefonen.":"Välj ett kvitto för att läsa villkoren.");
                for (ConsentReceipt receipt:items) {
                    String state=receipt.state.equals("recorded")?"Registrerat":receipt.state.equals("withdrawn")?"Återkallat":"Obekräftat";
                    action(state+" · "+receipt.id.substring(0,10),false,()->{
                        screen("Samtycke",state+" · "+receipt.id+"\n\n"+receipt.notice.text());
                        if (!receipt.state.equals("withdrawn"))
                            action("Återkalla samtycket",false,()->withdraw(receipt));
                        action("Alla kvitton",false,this::receipts);
                    });
                }
                action("Tillbaka",true,Registration.this::finish);
            });
        }
        void withdraw(ConsentReceipt receipt) {
            waitFor("Återkalla samtycke","Bekräfta med den nyckel som användes när du gav samtycket.");
            key.restore(receipt.keyAlias,checked(spki->{
                byte[] payload=receipt.withdrawalPayload(Api.ORIGIN);
                sign("Återkalla samtycket för detta kvitto.",payload,signature->{
                    JSONObject request=new JSONObject().put("publicKey",b64(spki))
                        .put("payload",b64(payload)).put("signature",b64(signature));
                    async(()->{
                        JSONObject response=api.post(WITHDRAW,request);
                        receipt.withdrawn(Registration.this,response);
                        return response;
                    },response->{
                        clear();
                        page("Samtycket är återkallat","Servern har bekräftat återkallelsen.");
                        action("Tillbaka",true,Registration.this::finish);
                    });
                });
            }),this::fail);
        }
    }
}
