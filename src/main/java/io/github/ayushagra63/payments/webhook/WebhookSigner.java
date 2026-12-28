package io.github.ayushagra63.payments.webhook;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

/**
 * Signs and verifies webhooks following the <a href="https://www.standardwebhooks.com/">Standard Webhooks</a>
 * scheme, so receivers can use any off-the-shelf verifier library.
 *
 * <pre>
 * webhook-id:        &lt;event id&gt;
 * webhook-timestamp: &lt;unix seconds&gt;
 * webhook-signature: v1,&lt;base64 HMAC-SHA256(secret, id + "." + timestamp + "." + body)&gt;
 * </pre>
 *
 * Signing the timestamp lets receivers reject old captured requests (replay attacks); signing the id lets
 * them dedupe retries.
 */
public final class WebhookSigner {

    public static final String SECRET_PREFIX = "whsec_";
    private static final SecureRandom RANDOM = new SecureRandom();

    private WebhookSigner() {
    }

    /** A new random 256-bit secret, e.g. {@code whsec_3q2+7w...}. */
    public static String newSecret() {
        byte[] key = new byte[32];
        RANDOM.nextBytes(key);
        return SECRET_PREFIX + Base64.getEncoder().encodeToString(key);
    }

    /** Returns the {@code webhook-signature} header value. */
    public static String sign(String secret, String messageId, long timestampSeconds, String body) {
        return "v1," + Base64.getEncoder().encodeToString(hmac(secret, messageId, timestampSeconds, body));
    }

    /**
     * Receiver-side check, also used by this service's own tests.
     *
     * @param signatureHeader one or more space-separated {@code v1,<sig>} entries (several appear while a
     *                        secret is being rotated); any one matching is enough
     */
    public static boolean verify(String secret, String messageId, String timestampHeader, String body,
                                 String signatureHeader, Instant now, Duration tolerance) {
        long timestamp;
        try {
            timestamp = Long.parseLong(timestampHeader);
        } catch (NumberFormatException | NullPointerException e) {
            return false;
        }
        if (Duration.between(Instant.ofEpochSecond(timestamp), now).abs().compareTo(tolerance) > 0) {
            return false;
        }
        if (signatureHeader == null) {
            return false;
        }
        byte[] expected = hmac(secret, messageId, timestamp, body);
        for (String candidate : signatureHeader.trim().split(" +")) {
            if (!candidate.startsWith("v1,")) {
                continue;
            }
            byte[] given;
            try {
                given = Base64.getDecoder().decode(candidate.substring(3));
            } catch (IllegalArgumentException e) {
                continue;
            }
            // Constant-time: a plain equals() returns early and leaks, via timing, how many bytes matched.
            if (MessageDigest.isEqual(expected, given)) {
                return true;
            }
        }
        return false;
    }

    private static byte[] hmac(String secret, String messageId, long timestampSeconds, String body) {
        if (secret == null || !secret.startsWith(SECRET_PREFIX)) {
            throw new IllegalArgumentException("Webhook secret must start with " + SECRET_PREFIX);
        }
        byte[] key = Base64.getDecoder().decode(secret.substring(SECRET_PREFIX.length()));
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            String signed = messageId + "." + timestampSeconds + "." + body;
            return mac.doFinal(signed.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }
}
