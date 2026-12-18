package se.folkidentitet.tjipp;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.CancellationSignal;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyInfo;
import android.security.keystore.KeyProperties;

import java.security.*;
import java.security.cert.Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.Arrays;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** One enrollment or restored credential. Public methods and callbacks run on the UI thread. */
final class HolderKey implements AutoCloseable {
    private static final String STORE = "AndroidKeyStore";
    private static final String PREFIX = "tjipp.holder.v1.";
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private static boolean swept;

    static final class Evidence {
        final byte[] publicKey;
        final byte[][] chain;
        final String credentialId;

        Evidence(PublicKey key, Certificate[] certificates) throws GeneralSecurityException {
            publicKey = key.getEncoded();
            credentialId = KeyFormat.id(publicKey);
            if (certificates == null || certificates.length < 2 || certificates.length > 8 ||
                !Arrays.equals(publicKey, certificates[0].getPublicKey().getEncoded()))
                throw new InvalidKeyException();
            chain = new byte[certificates.length][];
            for (int i = 0; i < chain.length; i++) {
                chain[i] = certificates[i].getEncoded();
                if (chain[i].length > 16384) throw new InvalidKeyException();
            }
        }
    }

    private final Activity host;
    private final SharedPreferences index;
    private String alias, id;
    private boolean retained, closed;
    private CancellationSignal pending;
    private byte[] message;

    HolderKey(Activity host) {
        this.host = host;
        index = host.getSharedPreferences("holder-key-index-v1", Context.MODE_PRIVATE);
    }

    private static KeyStore store() throws Exception {
        KeyStore store = KeyStore.getInstance(STORE);
        store.load(null);
        return store;
    }

    private static void validate(PrivateKey key) throws GeneralSecurityException {
        KeyInfo info = KeyFactory.getInstance("EC", STORE).getKeySpec(key, KeyInfo.class);
        if (!info.isInsideSecureHardware() || !info.isUserAuthenticationRequired()
                || info.getKeySize() != 256 || info.getPurposes() != KeyProperties.PURPOSE_SIGN)
            throw new InvalidKeyException();
    }

    void enroll(String challenge, Consumer<Evidence> ok, Consumer<String> error) {
        if (closed || alias != null) throw new IllegalStateException();
        alias = PREFIX + UUID.randomUUID();
        WORK.execute(() -> {
            try {
                KeyStore store = store();
                // Only on first generation in this process, before any other new alias can exist.
                if (!swept) {
                    var retainedAliases = index.getAll().values();
                    for (String name : Collections.list(store.aliases()))
                        if (name.startsWith(PREFIX) && !retainedAliases.contains(name)) store.deleteEntry(name);
                    swept = true;
                }
                KeyGenParameterSpec.Builder spec = new KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    .setDigests(KeyProperties.DIGEST_SHA256)
                    .setAttestationChallenge(KeyFormat.challenge(challenge))
                    .setUserAuthenticationRequired(true)
                    .setInvalidatedByBiometricEnrollment(true);
                if (Build.VERSION.SDK_INT >= 30)
                    spec.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG);
                else spec.setUserAuthenticationValidityDurationSeconds(-1);
                KeyPairGenerator generator = KeyPairGenerator.getInstance("EC", STORE);
                generator.initialize(spec.build());
                KeyPair pair = generator.generateKeyPair();
                validate(pair.getPrivate());
                Evidence result = new Evidence(pair.getPublic(), store.getCertificateChain(alias));
                host.runOnUiThread(() -> {
                    if (closed) return;
                    id = result.credentialId;
                    ok.accept(result);
                });
            } catch (Exception failure) {
                fail(error, "Kunde inte skapa en attesterad nyckel. Kontrollera skärmlås och registrerad biometri.");
            }
        });
    }

    // Persist the lookup before sending consent. Never discard an already submitted key on network errors.
    void retain() {
        if (closed || id == null) throw new IllegalStateException();
        if (retained) return;
        if (!index.edit().putString(id, alias).commit()) throw new IllegalStateException("Nyckeln kunde inte sparas.");
        retained = true;
    }

    void restore(String credentialId, Consumer<byte[]> ok, Consumer<String> error) {
        if (closed || alias != null) throw new IllegalStateException();
        retained = true;
        alias = credentialId != null && credentialId.matches("[0-9a-f]{64}")
            ? index.getString(credentialId, "") : "";
        WORK.execute(() -> {
            try {
                if (!alias.startsWith(PREFIX)) throw new InvalidKeyException();
                KeyStore store = store();
                validate((PrivateKey)store.getKey(alias, null));
                byte[] spki = store.getCertificate(alias).getPublicKey().getEncoded();
                if (!KeyFormat.id(spki).equals(credentialId)) throw new InvalidKeyException();
                host.runOnUiThread(() -> {
                    if (closed) return;
                    id = credentialId;
                    ok.accept(spki);
                });
            } catch (Exception failure) {
                fail(error, "Nyckeln är inte tillgänglig på telefonen.");
            }
        });
    }

    void sign(String purpose, byte[] payload, Consumer<byte[]> ok, Consumer<String> error) {
        if (closed || id == null || pending != null) throw new IllegalStateException();
        if (payload.length == 0) throw new IllegalArgumentException();
        message = payload.clone();
        CancellationSignal operation = new CancellationSignal();
        pending = operation;
        WORK.execute(() -> {
            try {
                KeyStore store = store();
                PublicKey key = store.getCertificate(alias).getPublicKey();
                if (!id.equals(KeyFormat.id(key.getEncoded()))) throw new InvalidKeyException();
                Signature signer = Signature.getInstance("SHA256withECDSA");
                signer.initSign((PrivateKey)store.getKey(alias, null));
                host.runOnUiThread(() -> prompt(operation, purpose, signer, key, ok, error));
            } catch (Exception failure) {
                fail(error, "Nyckeln kunde inte användas.");
            }
        });
    }

    private void prompt(CancellationSignal op, String purpose, Signature signer, PublicKey key,
                        Consumer<byte[]> ok, Consumer<String> error) {
        if (closed || pending != op) return;
        try {
            BiometricPrompt.Builder builder = new BiometricPrompt.Builder(host)
                .setTitle("Tjipp").setDescription(purpose)
                .setNegativeButton("Avbryt", host.getMainExecutor(), (d,w) -> {
                    if (pending == op) fail(error, "Du avbröt kontrollen.");
                });
            if (Build.VERSION.SDK_INT >= 30)
                builder.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG);
            builder.build().authenticate(new BiometricPrompt.CryptoObject(signer), op, host.getMainExecutor(),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override public void onAuthenticationError(int code, CharSequence reason) {
                        if (pending == op) fail(error, "Den biometriska kontrollen avbröts.");
                    }

                    @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult auth) {
                        if (closed || pending != op || message == null) return;
                        if (auth.getCryptoObject() == null || auth.getCryptoObject().getSignature() != signer) {
                            fail(error, "Kontrollen kunde inte kopplas till nyckeln.");
                            return;
                        }
                        byte[] bytes = message;
                        message = null;
                        WORK.execute(() -> {
                            try {
                                if (op.isCanceled()) return;
                                byte[] signed = KeyFormat.sign(signer, key, bytes);
                                host.runOnUiThread(() -> {
                                    if (closed || pending != op) return;
                                    pending = null;
                                    ok.accept(signed);
                                });
                            } catch (Exception failed) {
                                fail(error, "Signaturen kunde inte verifieras.");
                            } finally {
                                Arrays.fill(bytes, (byte)0);
                            }
                        });
                    }
                });
        } catch (RuntimeException unavailable) {
            fail(error, "Telefonen kunde inte starta den biometriska kontrollen.");
        }
    }

    private void fail(Consumer<String> error, String reason) {
        host.runOnUiThread(() -> {
            if (closed) return;
            close();
            error.accept(reason);
        });
    }

    /** Remove a revoked credential's key. Its receipts stay readable but can no longer be withdrawn. */
    static void forget(Context context, String credentialId) throws Exception {
        SharedPreferences index = context.getSharedPreferences("holder-key-index-v1", Context.MODE_PRIVATE);
        String alias = index.getString(credentialId, "");
        if (alias.startsWith(PREFIX)) store().deleteEntry(alias);
        if (!index.edit().remove(credentialId).commit()) throw new IllegalStateException();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (pending != null) pending.cancel();
        if (message != null) Arrays.fill(message, (byte)0);
        message = null;
        pending = null;
        if (!retained && alias != null) WORK.execute(() -> {
            try { store().deleteEntry(alias); }
            catch (Exception failure) { /* Stale aliases are swept at next process start. */ }
        });
    }
}
