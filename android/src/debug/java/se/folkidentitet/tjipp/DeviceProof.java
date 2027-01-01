package se.folkidentitet.tjipp;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Arrays;

/** Single-use, local self-test. No credential or assertion leaves the process. */
final class DeviceProof {
    private final byte[] nonce = new byte[32];
    private boolean consumed;

    DeviceProof() { new SecureRandom().nextBytes(nonce); }

    synchronized void prepare(Signature operation) throws SignatureException {
        if (consumed) throw new SignatureException("Closed");
        operation.update("tjipp/local-device-test/v1".getBytes(StandardCharsets.US_ASCII));
        operation.update(nonce);
    }

    synchronized boolean finish(PublicKey key, byte[] signature) throws GeneralSecurityException {
        if (consumed) return false;
        try {
            Signature verifier = Signature.getInstance("SHA256withECDSA");
            verifier.initVerify(key);
            prepare(verifier);
            return verifier.verify(signature);
        } finally {
            close();
        }
    }

    synchronized void close() {
        consumed = true;
        Arrays.fill(nonce, (byte)0);
    }
}
