package se.folkidentitet.tjipp;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.cert.Certificate;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.HexFormat;
import org.junit.Test;
import static org.junit.Assert.*;

public class LabKeyTest {
    private static KeyPair generateKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    private static Signature ready(KeyPair pair) throws Exception {
        Signature op = Signature.getInstance("SHA256withECDSA");
        op.initSign(pair.getPrivate());
        return op;
    }

    @Test public void challengeIsExactUtf8() throws Exception {
        assertEquals("4d6cdcb065ae23f1bf70469301b6f0961ad143ee639394ed26fcf712929d977a",
                HexFormat.of().formatHex(LabKeyFormat.challenge("Försök 1 · ABC123_-=")));
        assertThrows(IllegalArgumentException.class, () -> LabKeyFormat.challenge(""));
        assertThrows(IllegalArgumentException.class, () -> LabKeyFormat.challenge("a".repeat(1025)));
    }

    @Test public void signatureIsBoundToExactBytesAndPublicKey() throws Exception {
        KeyPair key = generateKey();
        byte[] payload = "{\"id\":\"påhittad\"}".getBytes(StandardCharsets.UTF_8);
        byte[] der = LabKeyFormat.sign(ready(key), key.getPublic(), payload);
        byte[] spki = key.getPublic().getEncoded();
        PublicKey decoded = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(spki));
        Signature server = Signature.getInstance("SHA256withECDSA");
        server.initVerify(decoded);
        server.update(payload);
        assertTrue(server.verify(der));
        payload[2] ^= 1;
        server.update(payload);
        assertFalse(server.verify(der));
        assertThrows(SignatureException.class, () -> LabKeyFormat.sign(ready(key), generateKey().getPublic(), payload));
    }

    // Only the keystore transport envelope is under test here. The server verifies certificate trust.
    private static Certificate fixture(PublicKey key, int length) {
        return new Certificate("X.509") {
            @Override public byte[] getEncoded() { return new byte[length]; }
            @Override public PublicKey getPublicKey() { return key; }
            @Override public String toString() { return "fixture"; }
            @Override public void verify(PublicKey k) { throw new UnsupportedOperationException(); }
            @Override public void verify(PublicKey k, String provider) { throw new UnsupportedOperationException(); }
        };
    }

    @Test public void evidenceRequiresMatchingLeafAndBoundedChain() throws Exception {
        PublicKey key = generateKey().getPublic();
        Certificate leaf = fixture(key, 128);
        Certificate root = fixture(generateKey().getPublic(), 256);
        LabKey.Evidence result = new LabKey.Evidence(key, new Certificate[]{leaf, root});
        assertArrayEquals(key.getEncoded(), result.publicKey);
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.getEncoded())),
                result.credentialId);
        assertEquals(128, result.chain[0].length);
        assertEquals(256, result.chain[1].length);
        for (Certificate[] chain : new Certificate[][]{null, {leaf}, {root, leaf}, new Certificate[9],
                {leaf, fixture(key, 16385)}}) {
            assertThrows(InvalidKeyException.class, () -> new LabKey.Evidence(key, chain));
        }
    }
}
