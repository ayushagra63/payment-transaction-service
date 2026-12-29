package io.github.ayushagra63.payments.webhook;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * @param maxAttempts       delivery attempts per event before it goes to the dead-letter topic
 * @param initialBackoff    wait before the first retry; doubles each time
 * @param allowInsecureUrls accept plain {@code http://} endpoints — for local development and tests only
 * @param allowPrivateNetworks deliver to loopback/private addresses (e.g. {@code localhost}) — for local
 *                          development and tests only; in production this would allow SSRF
 * @param deliveryRetention how long inbox rows are kept; must exceed how long Kafka can redeliver an event
 */
@ConfigurationProperties("payments.webhooks")
public record WebhookProperties(String consumerGroup, Duration connectTimeout, Duration readTimeout, int maxAttempts,
                                Duration initialBackoff, boolean allowInsecureUrls, boolean allowPrivateNetworks,
                                Duration deliveryRetention) {

    public WebhookProperties {
        if (consumerGroup == null || consumerGroup.isBlank()) {
            consumerGroup = "webhook-dispatcher";
        }
        if (connectTimeout == null) {
            connectTimeout = Duration.ofSeconds(2);
        }
        if (readTimeout == null) {
            readTimeout = Duration.ofSeconds(5);
        }
        if (maxAttempts <= 0) {
            maxAttempts = 4;
        }
        if (initialBackoff == null) {
            initialBackoff = Duration.ofMillis(500);
        }
        if (deliveryRetention == null) {
            deliveryRetention = Duration.ofDays(14);
        }
    }
}
