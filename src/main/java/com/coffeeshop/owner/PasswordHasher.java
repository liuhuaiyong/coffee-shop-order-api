package com.coffeeshop.owner;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** Self-describing, salted PBKDF2-HMAC-SHA256 hashes; no plaintext is persisted. */
public final class PasswordHasher {

    private static final String ALGORITHM = "PBKDF2WithHmacSHA256";
    private static final String PREFIX = "pbkdf2-sha256";
    private static final int ITERATIONS = 210_000;
    private static final int SALT_BYTES = 16;
    private static final int KEY_BITS = 256;

    private PasswordHasher() {
    }

    public static String hash(String rawPassword) {
        byte[] salt = new byte[SALT_BYTES];
        new SecureRandom().nextBytes(salt);
        try {
            byte[] derived = derive(rawPassword.toCharArray(), salt, ITERATIONS);
            Base64.Encoder base64 = Base64.getEncoder();
            return PREFIX + "$" + ITERATIONS + "$" + base64.encodeToString(salt) + "$" + base64.encodeToString(derived);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("PBKDF2 is unavailable", ex);
        }
    }

    public static boolean verify(char[] rawPassword, String encoded) {
        if (rawPassword == null || encoded == null) {
            return false;
        }
        try {
            ParsedHash parsed = parse(encoded);
            byte[] actual = derive(rawPassword, parsed.salt(), parsed.iterations());
            return MessageDigest.isEqual(actual, parsed.hash());
        } catch (IllegalArgumentException | GeneralSecurityException ex) {
            return false;
        }
    }

    public static boolean isWellFormed(String encoded) {
        if (encoded == null) {
            return false;
        }
        try {
            parse(encoded);
            return true;
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    private static ParsedHash parse(String encoded) {
        String[] parts = encoded.split("\\$", -1);
        if (parts.length != 4 || !PREFIX.equals(parts[0])) {
            throw new IllegalArgumentException("Unsupported password hash format");
        }
        try {
            int iterations = Integer.parseInt(parts[1]);
            if (iterations < 100_000 || iterations > 2_000_000) {
                throw new IllegalArgumentException("Unsupported PBKDF2 iteration count");
            }
            Base64.Decoder decoder = Base64.getDecoder();
            byte[] salt = decoder.decode(parts[2]);
            byte[] hash = decoder.decode(parts[3]);
            if (salt.length < 16 || hash.length != KEY_BITS / 8) {
                throw new IllegalArgumentException("Invalid PBKDF2 salt or key length");
            }
            return new ParsedHash(iterations, salt, hash);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Invalid PBKDF2 iteration count", ex);
        }
    }

    private static byte[] derive(char[] password, byte[] salt, int iterations) throws GeneralSecurityException {
        PBEKeySpec spec = new PBEKeySpec(password, salt, iterations, KEY_BITS);
        try {
            return SecretKeyFactory.getInstance(ALGORITHM).generateSecret(spec).getEncoded();
        } finally {
            spec.clearPassword();
        }
    }

    private record ParsedHash(int iterations, byte[] salt, byte[] hash) {
    }
}
