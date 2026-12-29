package io.github.ayushagra63.payments.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * API key format and hashing.
 *
 * <p>A key is {@code sk_} followed by 32 random bytes (256 bits) in base64url. Only its SHA-256 hash is
 * stored. A slow password hash (bcrypt, Argon2) is unnecessary here: it protects <em>guessable</em>
 * passwords, and 256 random bits cannot be guessed — while a fast hash keeps per-request lookups cheap.
 */
public final class ApiKeys {

    static final String PREFIX = "sk_";
    /** Anything longer is not one of our keys; refusing it early stops hashing huge headers. */
    static final int MAX_LENGTH = 200;

    private static final SecureRandom RANDOM = new SecureRandom();

    private ApiKeys() {
    }

    public static String newKey() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static byte[] hash(String key) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }
}
