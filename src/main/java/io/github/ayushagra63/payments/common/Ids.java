package io.github.ayushagra63.payments.common;

import java.security.SecureRandom;
import java.util.UUID;

/**
 * Generates RFC 9562 version-7 UUIDs: a 48-bit millisecond timestamp followed by random bits.
 *
 * <p>Unlike random v4 UUIDs, v7 ids are roughly time-ordered, so new rows land at the end of the
 * primary-key B-tree instead of at random pages — fewer page splits and better cache locality.
 */
public final class Ids {

    private static final SecureRandom RANDOM = new SecureRandom();

    private Ids() {
    }

    public static UUID newId() {
        long timestampMillis = System.currentTimeMillis();
        long mostSignificant = (timestampMillis << 16)
                | 0x7000L                                  // version 7
                | (RANDOM.nextInt() & 0x0FFFL);            // 12 random bits
        long leastSignificant = (RANDOM.nextLong() & 0x3FFFFFFFFFFFFFFFL)
                | 0x8000000000000000L;                     // IETF variant
        return new UUID(mostSignificant, leastSignificant);
    }
}
