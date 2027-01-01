package se.folkidentitet.tjipp;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONArray;
import org.json.JSONObject;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Save before sending. A missing response does not imply the server rejected the choice. */
final class ConsentReceipt {
    final String id, origin, keyAlias, state;
    final ConsentNotice notice;
    final boolean manual;

    private ConsentReceipt(String id, String origin, String keyAlias, String state, ConsentNotice notice, boolean manual) {
        this.manual = manual;
        if (!id.matches("[0-9a-f]{64}") || !keyAlias.matches("[0-9a-f]{64}")
                || !(state.equals("submitted") || state.equals("recorded") || state.equals("withdrawn")))
            throw new IllegalArgumentException();
        this.id = id;
        this.origin = origin;
        this.keyAlias = keyAlias;
        this.notice = notice;
        this.state = state;
    }

    static String generateId() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return ConsentNotice.hex(bytes);
    }

    static synchronized ConsentReceipt submit(Context context, String origin, String keyAlias,
                                             ConsentNotice notice, String receiptId, boolean manual) throws Exception {
        return Store.open(context, origin).submit(keyAlias, notice, receiptId, manual);
    }

    static synchronized List<ConsentReceipt> read(Context context, String origin) throws Exception {
        return Store.open(context, origin).read();
    }

    void recorded(Context context, JSONObject result) throws Exception {
        synchronized (ConsentReceipt.class) {
            Store.open(context, origin).update(this, result, false);
        }
    }

    byte[] withdrawalPayload(String currentOrigin) throws Exception {
        if (!origin.equals(currentOrigin) || state.equals("withdrawn")) throw new IllegalStateException();
        return new JSONObject().put("action", "withdraw-enrollment-consent").put("origin", origin)
                .put("receipt", id).toString().getBytes(UTF_8);
    }

    void withdrawn(Context context, JSONObject result) throws Exception {
        synchronized (ConsentReceipt.class) {
            Store.open(context, origin).update(this, result, true);
        }
    }

    // One encrypted, atomically replaced file per origin. No pass, face or pairing data.
    static final class Store {
        private static final String ALIAS = "tjipp.consent.v1";
        private static final int LIMIT = 32;
        private final File file;
        private final String origin;
        private final SecretKey key;

        private static Store open(Context context, String origin) throws Exception {
            File directory = context.getNoBackupFilesDir();
            if (directory == null) throw new IOException();
            KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
            keys.load(null);
            SecretKey key = (SecretKey) keys.getKey(ALIAS, null);
            if (key == null) {
                KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
                generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                        KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256).build());
                key = generator.generateKey();
            }
            return new Store(directory, origin, key);
        }

        Store(File directory, String origin, SecretKey key) throws Exception {
            URI uri = new URI(origin);
            if (origin.length() > 512 || !"https".equals(uri.getScheme()) || uri.getHost() == null
                    || uri.getUserInfo() != null || !uri.getRawPath().isEmpty()
                    || uri.getQuery() != null || uri.getFragment() != null
                    || uri.getPort() == 0 || uri.getPort() > 65535) throw new IllegalArgumentException();
            this.origin = origin;
            this.key = key;
            String name = ConsentNotice.hex(MessageDigest.getInstance("SHA-256").digest(origin.getBytes(UTF_8)));
            file = new File(directory, ALIAS + "." + name);
        }

        ConsentReceipt submit(String keyAlias, ConsentNotice notice, String receiptId) throws Exception {
            return submit(keyAlias, notice, receiptId, false);
        }

        ConsentReceipt submit(String keyAlias, ConsentNotice notice, String receiptId, boolean manual) throws Exception {
            if (manual && !notice.manualAvailable) throw new IllegalArgumentException();
            notice.requireCurrent();
            List<ConsentReceipt> values = read();
            if (values.size() >= LIMIT) throw new IllegalStateException();
            for (ConsentReceipt value : values) if (value.id.equals(receiptId)) throw new IllegalStateException();
            ConsentReceipt receipt = new ConsentReceipt(receiptId, origin, keyAlias, "submitted", notice, manual);
            values.add(0, receipt);
            save(values);
            return receipt;
        }

        void update(ConsentReceipt receipt, JSONObject result, boolean withdraw) throws Exception {
            if (!origin.equals(receipt.origin) || !receipt.id.equals(result.get("receipt"))
                    || (withdraw && !Boolean.TRUE.equals(result.get("withdrawn"))))
                throw new IllegalArgumentException();
            List<ConsentReceipt> values = read();
            for (int i = 0; i < values.size(); i++) {
                ConsentReceipt existing = values.get(i);
                if (!existing.id.equals(receipt.id)) continue;
                if (existing.manual != receipt.manual || !existing.keyAlias.equals(receipt.keyAlias) || !existing.notice.digest.equals(receipt.notice.digest)
                        || (!withdraw && existing.state.equals("withdrawn"))) throw new IllegalStateException();
                values.set(i, new ConsentReceipt(existing.id, origin, existing.keyAlias,
                        withdraw ? "withdrawn" : "recorded", existing.notice, existing.manual));
                save(values);
                return;
            }
            throw new IllegalStateException();
        }

        List<ConsentReceipt> read() throws Exception {
            List<ConsentReceipt> values = new ArrayList<>();
            if (Files.notExists(file.toPath())) return values;
            if (file.length() < 28 || file.length() > LIMIT * 180000L) throw new IOException();
            byte[] encrypted = Files.readAllBytes(file.toPath());
            Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
            aes.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, encrypted, 0, 12));
            aes.updateAAD(origin.getBytes(UTF_8));
            byte[] bytes = aes.doFinal(encrypted, 12, encrypted.length - 12);
            JSONArray entries;
            try { entries = new JSONArray(new String(bytes, UTF_8)); }
            finally { Arrays.fill(bytes, (byte)0); }
            if (entries.length() > LIMIT) throw new IOException();
            for (int i = 0; i < entries.length(); i++) {
                JSONObject entry = entries.getJSONObject(i);
                values.add(new ConsentReceipt(entry.getString("id"), origin, entry.getString("key"),
                        entry.getString("state"), ConsentNotice.archived(entry.getJSONObject("notice")),
                        entry.optBoolean("manualReview", false)));
            }
            return values;
        }

        private void save(List<ConsentReceipt> values) throws Exception {
            JSONArray entries = new JSONArray();
            for (ConsentReceipt receipt : values) {
                entries.put(new JSONObject().put("id", receipt.id).put("key", receipt.keyAlias)
                        .put("state", receipt.state).put("manualReview", receipt.manual)
                        .put("notice", receipt.notice.envelope()));
            }
            Cipher aes = Cipher.getInstance("AES/GCM/NoPadding");
            aes.init(Cipher.ENCRYPT_MODE, key);
            aes.updateAAD(origin.getBytes(UTF_8));
            byte[] iv = aes.getIV();
            if (iv.length != 12) throw new IOException();
            byte[] bytes = entries.toString().getBytes(UTF_8);
            byte[] encrypted;
            try { encrypted = aes.doFinal(bytes); }
            finally { Arrays.fill(bytes, (byte)0); }
            File temp = File.createTempFile(ALIAS, ".tmp", file.getParentFile());
            try {
                try (FileOutputStream stream = new FileOutputStream(temp)) {
                    stream.write(iv);
                    stream.write(encrypted);
                    stream.getFD().sync();
                }
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(temp.toPath()); }
        }
    }
}
