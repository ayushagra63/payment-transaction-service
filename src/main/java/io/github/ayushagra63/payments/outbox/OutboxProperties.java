package io.github.ayushagra63.payments.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * @param topic       Kafka topic that payment events are published to
 * @param partitions  partitions when the topic is created; events for one payment always share a partition
 * @param replicas    replication factor when the topic is created (1 locally, 3 in production)
 * @param batchSize   most rows published per poll
 * @param sendTimeout longest wait for Kafka to acknowledge one message
 * @param retention   how long published rows are kept (for debugging) before cleanup deletes them
 */
@ConfigurationProperties("payments.outbox")
public record OutboxProperties(String topic, int partitions, int replicas, int batchSize, Duration sendTimeout,
                               Duration retention) {

    public OutboxProperties {
        if (topic == null || topic.isBlank()) {
            topic = "payments.events";
        }
        if (partitions <= 0) {
            partitions = 3;
        }
        if (replicas <= 0) {
            replicas = 1;
        }
        if (batchSize <= 0) {
            batchSize = 100;
        }
        if (sendTimeout == null) {
            sendTimeout = Duration.ofSeconds(10);
        }
        if (retention == null) {
            retention = Duration.ofDays(7);
        }
    }
}
