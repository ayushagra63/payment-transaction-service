package io.github.ayushagra63.payments.idempotency;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * @param ttl          how long a key (and its stored response) is remembered
 * @param lease        how long an in-flight request owns its key before a crashed owner's claim
 *                     may be taken over by a retry
 * @param maxBodyBytes largest request body accepted on an idempotent request
 */
@ConfigurationProperties("payments.idempotency")
public record IdempotencyProperties(Duration ttl, Duration lease, int maxBodyBytes) {

    public IdempotencyProperties {
        if (ttl == null) {
            ttl = Duration.ofHours(24);
        }
        if (lease == null) {
            lease = Duration.ofSeconds(30);
        }
        if (maxBodyBytes <= 0) {
            maxBodyBytes = 64 * 1024;
        }
    }
}
