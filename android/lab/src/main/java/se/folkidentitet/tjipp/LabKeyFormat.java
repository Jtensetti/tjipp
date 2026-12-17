package se.folkidentitet.tjipp;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.security.SignatureException;

final class LabKeyFormat {
    private LabKeyFormat() {}

    static byte[] challenge(String challenge) throws GeneralSecurityException {
        if (challenge == null || challenge.isEmpty() || challenge.length() > 1024)
            throw new IllegalArgumentException();
        return MessageDigest.getInstance("SHA-256").digest(challenge.getBytes(StandardCharsets.UTF_8));
    }

    static String id(byte[] spki) throws GeneralSecurityException {
        StringBuilder id = new StringBuilder(64);
        for (byte b : MessageDigest.getInstance("SHA-256").digest(spki))
            id.append(Character.forDigit((b & 255) >>> 4, 16)).append(Character.forDigit(b & 15, 16));
        return id.toString();
    }

    static byte[] sign(Signature authenticated, PublicKey key, byte[] message) throws GeneralSecurityException {
        authenticated.update(message);
        byte[] der = authenticated.sign();
        Signature verifier = Signature.getInstance("SHA256withECDSA");
        verifier.initVerify(key);
        verifier.update(message);
        if (!verifier.verify(der)) throw new SignatureException();
        return der;
    }
}
