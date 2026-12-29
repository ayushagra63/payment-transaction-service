package io.github.ayushagra63.payments.webhook;

import io.github.ayushagra63.payments.common.SecretCipher;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;

/**
 * Encrypts every existing plaintext webhook secret, then drops the plaintext column — in one transaction
 * (PostgreSQL DDL is transactional), so a failure leaves the table exactly as it was.
 *
 * <p>A Java migration because it needs the encryption key. It is a Spring bean, and Spring Boot hands
 * {@code JavaMigration} beans to Flyway.
 */
@Component
public class V7__EncryptWebhookSecrets extends BaseJavaMigration {

    private final SecretCipher cipher;

    public V7__EncryptWebhookSecrets(SecretCipher cipher) {
        this.cipher = cipher;
    }

    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();
        try (Statement select = connection.createStatement();
             ResultSet rows = select.executeQuery(
                     "select id, secret from webhook_endpoints where secret_ciphertext is null for update");
             PreparedStatement update = connection.prepareStatement(
                     "update webhook_endpoints set secret_ciphertext = ?, secret = null where id = ?")) {
            while (rows.next()) {
                UUID id = rows.getObject("id", UUID.class);
                update.setString(1, cipher.encrypt(rows.getString("secret"), WebhookStore.secretContext(id)));
                update.setObject(2, id);
                update.addBatch();
            }
            update.executeBatch();
        }
        try (Statement ddl = connection.createStatement()) {
            ddl.execute("""
                    alter table webhook_endpoints
                        drop column secret,
                        alter column secret_ciphertext set not null
                    """);
        }
    }
}
