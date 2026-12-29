package io.github.ayushagra63.payments.webhook;

import io.github.ayushagra63.payments.common.SecretCipher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * SQL for webhook endpoints and the delivery inbox. Signing secrets are encrypted on the way in and decrypted
 * on the way out, so the rest of the code only ever sees plaintext in memory and ciphertext in the database.
 */
@Repository
public class WebhookStore {

    public record Endpoint(UUID id, String merchantId, String url, String secret, Instant createdAt) {

        /** Never print the secret. */
        @Override
        public String toString() {
            return "Endpoint[id=" + id + ", merchantId=" + merchantId + ", url=" + url + "]";
        }
    }

    private final JdbcTemplate jdbc;
    private final SecretCipher cipher;

    public WebhookStore(JdbcTemplate jdbc, SecretCipher cipher) {
        this.jdbc = jdbc;
        this.cipher = cipher;
    }

    /** Associated data for a secret: ties the ciphertext to its row, so it cannot be copied onto another one. */
    static String secretContext(UUID endpointId) {
        return "webhook_endpoints.secret:" + endpointId;
    }

    public void insert(Endpoint e) {
        jdbc.update("""
                        insert into webhook_endpoints (id, merchant_id, url, secret_ciphertext, created_at)
                        values (?, ?, ?, ?, ?)
                        """,
                e.id(), e.merchantId(), e.url(), cipher.encrypt(e.secret(), secretContext(e.id())),
                Timestamp.from(e.createdAt()));
    }

    public List<Endpoint> findEnabled(String merchantId) {
        return jdbc.query("""
                        select id, merchant_id, url, secret_ciphertext, created_at from webhook_endpoints
                        where merchant_id = ? and enabled order by created_at
                        """,
                (rs, i) -> {
                    UUID id = rs.getObject("id", UUID.class);
                    return new Endpoint(id, rs.getString("merchant_id"), rs.getString("url"),
                            cipher.decrypt(rs.getString("secret_ciphertext"), secretContext(id)),
                            rs.getTimestamp("created_at").toInstant());
                },
                merchantId);
    }

    public boolean isDelivered(UUID eventId, UUID endpointId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "select exists (select 1 from webhook_deliveries where event_id = ? and endpoint_id = ?)",
                Boolean.class, eventId, endpointId));
    }

    /** {@code on conflict do nothing}: two racing deliveries of the same event both end up recorded once. */
    public void recordDelivered(UUID eventId, UUID endpointId, int responseStatus, Instant at) {
        jdbc.update("""
                        insert into webhook_deliveries (event_id, endpoint_id, response_status, delivered_at)
                        values (?, ?, ?, ?) on conflict do nothing
                        """,
                eventId, endpointId, responseStatus, Timestamp.from(at));
    }

    public int deleteDeliveredBefore(Instant cutoff) {
        return jdbc.update("delete from webhook_deliveries where delivered_at < ?", Timestamp.from(cutoff));
    }
}
