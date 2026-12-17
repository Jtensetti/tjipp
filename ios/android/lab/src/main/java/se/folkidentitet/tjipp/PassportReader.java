package se.folkidentitet.tjipp;

import android.app.Activity;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.tech.IsoDep;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import net.sf.scuba.smartcards.IsoDepCardService;
import org.jmrtd.BACKey;
import org.json.JSONObject;

/** One enrollment. Read and relay run on the calling worker, never on a binder or UI thread. */
final class PassportReader {
    interface Step { JSONObject exchange(JSONObject request) throws Exception; }
    private interface Operation { JSONObject run(Scan scan, IsoDep chip) throws Exception; }
    private final Activity host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicReference<Scan> active = new AtomicReference<>();
    private volatile boolean cancelled;

    PassportReader(Activity host) { this.host = host; }

    static boolean valid(String number, String birth, String expiry) {
        return number != null && number.matches("[A-Za-z0-9<]{1,9}")
            && birth != null && birth.matches("[0-9]{6}")
            && expiry != null && expiry.matches("[0-9]{6}");
    }

    JSONObject read(String number, String birth, String expiry) throws Exception {
        if (!valid(number, birth, expiry)) throw new IllegalArgumentException("Passuppgifter");
        BACKey access = new BACKey(number.toUpperCase(Locale.ROOT), birth, expiry);
        return scan((scan, chip) -> PassportDocument.read(new IsoDepCardService(chip), access));
    }

    JSONObject relay(JSONObject initial, Step step) throws Exception {
        PassportRelay relay = new PassportRelay(initial);
        return scan((scan, chip) -> relay.exchange(command -> {
            scan.check();
            return chip.transceive(command);
        }, request -> {
            scan.check();
            return step.exchange(request);
        }));
    }

    void cancel() {
        cancelled = true;
        Scan scan = active.get();
        if (scan != null) scan.stop();
    }

    private JSONObject scan(Operation operation) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("NFC worker");
        Scan scan = new Scan();
        if (!active.compareAndSet(null, scan)) throw new IllegalStateException("NFC busy");
        try {
            scan.check();
            main.post(scan::start);
            IsoDep chip = IsoDep.get(scan.found.get(45, TimeUnit.SECONDS));
            if (chip == null) throw new IOException("ISO-DEP");
            try (IsoDep connection = chip) {
                scan.chip = connection;
                scan.check();
                connection.connect();
                connection.setTimeout(5000);
                scan.check();
                JSONObject result = operation.run(scan, connection);
                scan.check();
                return result;
            }
        } finally {
            scan.chip = null;
            scan.stop();
            active.compareAndSet(scan, null);
        }
    }

    private final class Scan {
        final CompletableFuture<Tag> found = new CompletableFuture<>();
        final Runnable timeout = this::stop;
        volatile IsoDep chip;
        volatile boolean stopped;
        NfcAdapter adapter;

        void check() throws IOException {
            if (cancelled || stopped || Thread.currentThread().isInterrupted()) throw new IOException("NFC stopped");
        }

        void start() {
            try {
                check();
                adapter = NfcAdapter.getDefaultAdapter(host);
                if (adapter == null || !adapter.isEnabled()) throw new IOException("NFC unavailable");
                Bundle options = new Bundle();
                options.putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 500);
                main.postDelayed(timeout, 70000);
                adapter.enableReaderMode(host, found::complete, NfcAdapter.FLAG_READER_NFC_A
                    | NfcAdapter.FLAG_READER_NFC_B | NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK, options);
            } catch (Exception failure) {
                found.completeExceptionally(failure);
            }
        }

        synchronized void stop() {
            if (stopped) return;
            stopped = true;
            found.cancel(false);
            main.post(() -> {
                main.removeCallbacks(timeout);
                if (adapter != null) {
                    try { adapter.disableReaderMode(host); }
                    catch (RuntimeException unavailable) { /* Android also ends reader mode at pause. */ }
                }
            });
            IsoDep current = chip;
            if (current != null) {
                // Android closes a pending transceive from another thread.
                new Thread(() -> {
                    try { current.close(); }
                    catch (IOException | RuntimeException ignored) { /* The owning worker closes it too. */ }
                }, "Tjipp-NFC-close").start();
            }
        }
    }
}
