package io.github.ayushagra63.payments.webhook;

import io.github.ayushagra63.payments.TestcontainersConfiguration;
import io.github.ayushagra63.payments.common.SecretCipher;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** V7 against a database that already holds plaintext secrets, as one created before encryption would. */
@Testcontainers
class WebhookSecretMigrationTest {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16");

    private final SecretCipher cipher = new SecretCipher(TestcontainersConfiguration.ENCRYPTION_KEY);

    @Test
    void encryptsExistingPlaintextSecretsAndDropsThePlaintextColumn() {
        var ds = new PGSimpleDataSource();
        ds.setURL(POSTGRES.getJdbcUrl());
        ds.setUser(POSTGRES.getUsername());
        ds.setPassword(POSTGRES.getPassword());
        var jdbc = new JdbcTemplate(ds);

        flyway(ds).target("4").load().migrate();          // the schema before encryption existed
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        for (UUID id : new UUID[] {a, b}) {
            jdbc.update("insert into webhook_endpoints (id, merchant_id, url, secret, created_at) values (?, ?, ?, ?, ?)",
                    id, "mch_old", "https://shop.example/" + id, "whsec_plain_" + id, Timestamp.from(Instant.now()));
        }

        flyway(ds).load().migrate();

        assertThat(jdbc.queryForObject("""
                select count(*) from information_schema.columns
                where table_name = 'webhook_endpoints' and column_name = 'secret'""", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("""
                select is_nullable from information_schema.columns
                where table_name = 'webhook_endpoints' and column_name = 'secret_ciphertext'""", String.class))
                .isEqualTo("NO");
        assertThat(new WebhookStore(jdbc, cipher).findEnabled("mch_old"))
                .extracting(WebhookStore.Endpoint::secret)
                .containsExactlyInAnyOrder("whsec_plain_" + a, "whsec_plain_" + b);
        assertThat(jdbc.queryForList("select secret_ciphertext from webhook_endpoints", String.class))
                .allSatisfy(c -> assertThat(c).startsWith("v1:").doesNotContain("whsec_plain_"));
    }

    private org.flywaydb.core.api.configuration.FluentConfiguration flyway(PGSimpleDataSource ds) {
        return Flyway.configure().dataSource(ds).locations("classpath:db/migration")
                .javaMigrations(new V7__EncryptWebhookSecrets(cipher));
    }
}
