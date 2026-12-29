package io.github.ayushagra63.payments;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.MockMvcBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpHeaders;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * Real PostgreSQL and Kafka in Docker for tests. {@code @ServiceConnection} wires the datasource and
 * the Kafka bootstrap servers automatically — no hand-written test properties.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    // These three mirror src/test/resources/application.properties.

    /** The merchant every test acts for unless it sends another key. */
    public static final String MERCHANT_ID = "mch_demo";
    /** Bootstrap key of {@link #MERCHANT_ID}: for tests and local runs only. */
    public static final String API_KEY = "sk_local_development_key_not_for_production_use";
    /** Fixed AES-256 key (base64 of 32 bytes): for tests and local runs only. */
    public static final String ENCRYPTION_KEY = "bG9jYWwtZGV2LWtleS1ub3QtZm9yLXByb2R1Y3Rpb24=";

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

    /** Every MockMvc request is authenticated as {@link #MERCHANT_ID} unless it sets its own Authorization. */
    @Bean
    MockMvcBuilderCustomizer authenticateAsDemoMerchant() {
        return builder -> builder.defaultRequest(get("/").header(HttpHeaders.AUTHORIZATION, "Bearer " + API_KEY));
    }
}
