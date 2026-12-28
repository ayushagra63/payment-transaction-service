package io.github.ayushagra63.payments;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Real PostgreSQL and Kafka in Docker for tests. {@code @ServiceConnection} wires the datasource and
 * the Kafka bootstrap servers automatically — no hand-written test properties.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    PostgreSQLContainer postgres() {
        return new PostgreSQLContainer("postgres:16");
    }

    @Bean
    @ServiceConnection
    KafkaContainer kafka() {
        return new KafkaContainer("apache/kafka:4.1.1");
    }

    /** Tests and local runs use plain http://localhost webhook receivers. */
    @Bean
    DynamicPropertyRegistrar localWebhookUrls() {
        return registry -> registry.add("payments.webhooks.allow-insecure-urls", () -> "true");
    }
}
