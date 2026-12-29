package io.github.ayushagra63.payments.auth;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** SQL for API keys. Only SHA-256 hashes are stored; the plaintext key is shown once, at creation. */
@Repository
public class ApiKeyStore {

    private final JdbcTemplate jdbc;

    public ApiKeyStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(UUID id, String merchantId, byte[] keyHash, Instant createdAt) {
        jdbc.update("insert into api_keys (id, merchant_id, key_hash, created_at) values (?, ?, ?, ?)",
                id, merchantId, keyHash, Timestamp.from(createdAt));
    }

    /** For the configured bootstrap key: a no-op if the key already exists (even if it was revoked). */
    public boolean insertIfAbsent(UUID id, String merchantId, byte[] keyHash, Instant createdAt) {
        return jdbc.update("""
                        insert into api_keys (id, merchant_id, key_hash, created_at) values (?, ?, ?, ?)
                        on conflict (key_hash) do nothing
                        """,
                id, merchantId, keyHash, Timestamp.from(createdAt)) == 1;
    }

    /**
     * Looks the key up by its hash (unique index). Comparing hashes, not keys, means a timing difference
     * in the index lookup reveals nothing about the key itself.
     */
    public Optional<String> findActiveMerchant(byte[] keyHash) {
        return jdbc.query("select merchant_id from api_keys where key_hash = ? and revoked_at is null",
                (rs, i) -> rs.getString(1), (Object) keyHash).stream().findFirst();
    }

    /** Revokes one of this merchant's keys; false if it does not exist, is already revoked or is not theirs. */
    public boolean revoke(String merchantId, UUID id, Instant at) {
        return jdbc.update("""
                        update api_keys set revoked_at = ?
                        where id = ? and merchant_id = ? and revoked_at is null
                        """,
                Timestamp.from(at), id, merchantId) == 1;
    }
}
