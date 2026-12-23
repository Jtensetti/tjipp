package se.folkidentitet.tjipp;

import android.app.Activity;
import android.app.AlertDialog;
import android.nfc.NfcAdapter;
import android.nfc.tech.IsoDep;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.util.function.Consumer;

/** Detect ISO-DEP transport only. No identifiers or document data are read. */
final class NfcCheck {
    private final Activity host;
    private final Handler timer=new Handler(Looper.getMainLooper());
    private AlertDialog dialog;
    private NfcAdapter adapter;
    private Consumer<String> callback;

    NfcCheck(Activity host) { this.host=host; }

    void start(Consumer<String> completion) {
        callback=completion;
        try {
            adapter=NfcAdapter.getDefaultAdapter(host);
            if (adapter==null || !adapter.isEnabled()) {
                finish("NFC saknas eller är avstängt.");
                return;
            }
            dialog=new AlertDialog.Builder(host).setTitle("Testa NFC")
                .setMessage("Håll en ISO-DEP-testtagg mot telefonens baksida. Testet kontrollerar anslutningen utan att läsa personuppgifter.")
                .setNegativeButton("Avbryt",(d,w)->cancel()).setOnCancelListener(d->cancel()).show();
            timer.postDelayed(()->finish("Ingen anslutning inom 30 sekunder."),30000);
            adapter.enableReaderMode(host,tag->{
                String message="Taggen saknar ISO-DEP.";
                try (IsoDep chip=IsoDep.get(tag)) {
                    if (chip!=null) {
                        chip.connect();
                        message="ISO-DEP fungerar. Ingen identitet har kontrollerats.";
                    }
                } catch (IOException | RuntimeException error) {
                    message="Kontakten bröts. Försök igen.";
                }
                String report=message;
                host.runOnUiThread(()->finish(report));
            },NfcAdapter.FLAG_READER_NFC_A|NfcAdapter.FLAG_READER_NFC_B|NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK,null);
        } catch (RuntimeException unavailable) {
            finish("Telefonen kunde inte starta NFC.");
        }
    }

    void cancel() { finish(null); }

    private void finish(String message) {
        Consumer<String> done=callback;
        if (done==null) return;
        callback=null;
        timer.removeCallbacksAndMessages(null);
        if (dialog!=null) dialog.dismiss();
        if (adapter!=null) {
            try { adapter.disableReaderMode(host); }
            catch (RuntimeException unavailable) { /* Reader mode also ends on pause. */ }
        }
        done.accept(message);
    }
}
