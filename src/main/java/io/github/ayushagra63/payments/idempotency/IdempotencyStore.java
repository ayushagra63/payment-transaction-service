package io.github.ayushagra63.payments.idempotency;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * PostgreSQL-backed key store. Each statement auto-commits on its own, deliberately: a claim must be
 * visible to concurrent requests <em>before</em> the business logic runs, so it cannot live inside the
 * business transaction.
 */
@Repository
public class IdempotencyStore {

    /** Outcome of trying to claim a key. */
    public sealed interface Claim {
    }

    /** This request now owns the key and must run, then call complete() or release(). */
    public record Acquired(UUID lockToken) implements Claim {
    }

    /** The key already finished with the same parameters: send the stored response back. */
    public record Replay(int status, String body, String contentType, String location) implements Claim {
    }

    /** Another request with this key is still running. */
    public record InProgress() implements Claim {
    }

    /** The key was used before with a different method, path or body. */
    public record Mismatch() implements Claim {
    }

    private final JdbcTemplate jdbc;
    private final IdempotencyProperties props;
    private final Clock clock;

    public IdempotencyStore(JdbcTemplate jdbc, IdempotencyProperties props, Clock clock) {
        this.jdbc = jdbc;
        this.props = props;
        this.clock = clock;
    }

    /**
     * Atomically claims a key with one {@code INSERT ... ON CONFLICT}. The unique primary key makes the
     * database the referee: of N concurrent requests, exactly one insert wins. An existing row is only
     * taken over when it has expired, or when its owner's lease ran out (the owner most likely crashed)
     * and the retry carries the identical request.
     */
    public Claim claim(String merchantId, String key, String method, String path, String fingerprint) {
        Instant now = clock.instant();
        UUID token = UUID.randomUUID();
        List<UUID> won = jdbc.queryForList("""
                        insert into idempotency_keys (merchant_id, idempotency_key, request_method, request_path,
                                                      request_hash, status, lock_token, locked_until, created_at, expires_at)
                        values (?, ?, ?, ?, ?, 'IN_PROGRESS', ?, ?, ?, ?)
                        on conflict (merchant_id, idempotency_key) do update set
                            request_method = excluded.request_method,
                            request_path = excluded.request_path,
                            request_hash = excluded.request_hash,
                            status = 'IN_PROGRESS',
                            lock_token = excluded.lock_token,
                            locked_until = excluded.locked_until,
                            created_at = excluded.created_at,
                            expires_at = excluded.expires_at,
                            response_status = null,
                            response_body = null,
                            response_content_type = null,
                            response_location = null
                        where idempotency_keys.expires_at <= excluded.created_at
                           or (idempotency_keys.status = 'IN_PROGRESS'
                               and idempotency_keys.locked_until <= excluded.created_at
                               and idempotency_keys.request_method = excluded.request_method
                               and idempotency_keys.request_path = excluded.request_path
                               and idempotency_keys.request_hash = excluded.request_hash)
                        returning lock_token
                        """, UUID.class,
                merchantId, key, method, path, fingerprint, token,
                ts(now.plus(props.lease())), ts(now), ts(now.plus(props.ttl())));

        if (!won.isEmpty() && token.equals(won.getFirst())) {
            return new Acquired(token);
        }

        return jdbc.query("""
                        select request_method, request_path, request_hash, status,
                               response_status, response_body, response_content_type, response_location
                        from idempotency_keys where merchant_id = ? and idempotency_key = ?
                        """,
                rs -> {
                    if (!rs.next()) {
                        // Deleted between our insert and this read (released by its owner): ask the client to retry.
                        return new InProgress();
                    }
                    boolean sameRequest = method.equals(rs.getString("request_method"))
                            && path.equals(rs.getString("request_path"))
                            && fingerprint.equals(rs.getString("request_hash"));
                    if (!sameRequest) {
                        return new Mismatch();
                    }
                    if ("COMPLETED".equals(rs.getString("status"))) {
                        return new Replay(rs.getInt("response_status"), rs.getString("response_body"),
                                rs.getString("response_content_type"), rs.getString("response_location"));
                    }
                    return new InProgress();
                },
                merchantId, key);
    }

    /** Stores the final response. The lock_token check stops a request whose lease was taken over from overwriting. */
    public void complete(String merchantId, String key, UUID lockToken, int status, String body,
                         String contentType, String location) {
        jdbc.update("""
                        update idempotency_keys
                        set status = 'COMPLETED', locked_until = null, response_status = ?, response_body = ?,
                            response_content_type = ?, response_location = ?
                        where merchant_id = ? and idempotency_key = ? and lock_token = ?
                        """,
                status, body, contentType, location, merchantId, key, lockToken);
    }

    /** Forgets the key so the client may retry it: used when the request failed before doing anything final. */
    public void release(String merchantId, String key, UUID lockToken) {
        jdbc.update("delete from idempotency_keys where merchant_id = ? and idempotency_key = ? and lock_token = ?",
                merchantId, key, lockToken);
    }

    public int deleteExpired() {
        return jdbc.update("delete from idempotency_keys where expires_at <= ?", ts(clock.instant()));
    }

    private static Timestamp ts(Instant instant) {
        return Timestamp.from(instant);
    }
}
