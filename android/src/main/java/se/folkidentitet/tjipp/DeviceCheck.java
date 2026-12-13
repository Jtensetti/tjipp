package se.folkidentitet.tjipp;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.pm.PackageManager;
import android.hardware.biometrics.BiometricPrompt;
import android.nfc.NfcAdapter;
import android.os.Build;
import android.os.CancellationSignal;
import android.security.keystore.*;
import java.security.*;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.concurrent.*;
import java.util.function.BiConsumer;

final class DeviceCheck {
    private static final String STORE = "AndroidKeyStore";
    private static final String ALIAS = "tjipp.local.compatibility.v1";
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private final Activity host;
    private final BiConsumer<DeviceCheck,String> result;
    private final CancellationSignal cancellation = new CancellationSignal();
    private final DeviceProof proof = new DeviceProof();
    private boolean closed;

    DeviceCheck(Activity host, BiConsumer<DeviceCheck,String> result) {
        this.host = host;
        this.result = result;
    }

    static String capabilities(Activity host) {
        PackageManager pm = host.getPackageManager();
        KeyguardManager km = host.getSystemService(KeyguardManager.class);
        String nfc;
        try {
            NfcAdapter adapter = NfcAdapter.getDefaultAdapter(host);
            nfc = adapter == null ? "saknas" : adapter.isEnabled() ? "på" : "av";
        } catch (RuntimeException unavailable) {
            nfc = "okänt";
        }
        return "Android " + Build.VERSION.RELEASE + " · API " + Build.VERSION.SDK_INT
            + "\nSkärmlås · " + (km != null && km.isDeviceSecure() ? "aktivt" : "saknas")
            + "\nNFC · " + nfc
            + "\nFrämre kamera · " + (pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT) ? "finns" : "saknas")
            + "\nBakre kamera · " + (pm.hasSystemFeature(PackageManager.FEATURE_CAMERA) ? "finns" : "saknas")
            + "\nStrongBox · " + (pm.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE) ? "annonseras" : "okänt eller saknas");
    }

    private static void removeKey() throws GeneralSecurityException, java.io.IOException {
        KeyStore store = KeyStore.getInstance(STORE);
        store.load(null);
        if (store.containsAlias(ALIAS)) store.deleteEntry(ALIAS);
    }

    void start() {
        WORKER.execute(() -> {
            try {
                removeKey();
                KeyPairGenerator generator = KeyPairGenerator.getInstance("EC", STORE);
                KeyGenParameterSpec.Builder spec = new KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setUserAuthenticationRequired(true)
                    .setInvalidatedByBiometricEnrollment(true);
                if (Build.VERSION.SDK_INT >= 30)
                    spec.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG);
                else spec.setUserAuthenticationValidityDurationSeconds(-1);
                generator.initialize(spec.build());
                KeyPair pair = generator.generateKeyPair();
                KeyInfo info = KeyFactory.getInstance("EC", STORE).getKeySpec(pair.getPrivate(), KeyInfo.class);
                if (!info.isInsideSecureHardware()) {
                    finish("Telefonen rapporterade en mjukvarunyckel. Testet avbröts.");
                    return;
                }
                Signature signature = Signature.getInstance("SHA256withECDSA");
                signature.initSign(pair.getPrivate());
                host.runOnUiThread(() -> authenticate(signature, pair.getPublic()));
            } catch (Exception failure) {
                finish("Testnyckeln kunde inte skapas. Kontrollera skärmlås och registrerad biometri.");
            }
        });
    }

    private void authenticate(Signature signature, PublicKey key) {
        if (closed) return;
        try {
            BiometricPrompt prompt = new BiometricPrompt.Builder(host)
                .setTitle("Testa telefonens nyckelskydd")
                .setDescription("En tillfällig nyckel signerar lokala testdata. Inga uppgifter skickas.")
                .setNegativeButton("Avbryt", host.getMainExecutor(), (d,w) -> finish("Testet avbröts."))
                .build();
            prompt.authenticate(new BiometricPrompt.CryptoObject(signature), cancellation,
                host.getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
                    @Override public void onAuthenticationError(int code, CharSequence error) {
                        finish("Testet slutfördes inte. " + error);
                    }
                    @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult auth) {
                        if (closed) return;
                        WORKER.execute(() -> {
                            try {
                                Signature op = auth.getCryptoObject().getSignature();
                                proof.prepare(op);
                                if (proof.finish(key, op.sign())) {
                                    finish("Biometri och signatur fungerade. Telefonen rapporterar hårdvaruskydd. Ingen serverattestering har gjorts.");
                                } else finish("Signaturen stämde inte.");
                            } catch (Exception error) {
                                finish("Signaturen kunde inte verifieras.");
                            }
                        });
                    }
                });
        } catch (RuntimeException unavailable) {
            finish("Systemets biometriska kontroll är inte tillgänglig.");
        }
    }

    void cancel() { finish(null); }

    private void finish(String message) {
        host.runOnUiThread(() -> {
            if (closed) return;
            closed = true;
            cancellation.cancel();
            proof.close();
            WORKER.execute(() -> {
                String output = message;
                try { removeKey(); }
                catch (Exception error) { output = "Det gick inte att bekräfta att testnyckeln raderades."; }
                String report = output;
                if (message != null) host.runOnUiThread(() -> result.accept(this,report));
            });
        });
    }
}
