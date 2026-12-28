package io.github.ayushagra63.payments.outbox;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * SQL for the outbox table. Unlike the idempotency store, every method here joins the caller's
 * transaction — that is the whole point of an outbox.
 */
@Repository
public class OutboxStore {

    /**
     * Arbitrary constant naming the "outbox publisher" advisory lock. Any 64-bit number works, as long as
     * nothing else in the database uses the same one.
     */
    static final long PUBLISHER_LOCK_ID = 0x6F7574626F78L; // "outbox" in ASCII

    /** A row waiting to be published. */
    public record Pending(long seq, UUID id, UUID aggregateId, String eventType, String payload) {
    }

    private final JdbcTemplate jdbc;

    public OutboxStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(UUID id, UUID aggregateId, String eventType, String payload, Instant createdAt) {
        jdbc.update("""
                        insert into outbox_events (id, aggregate_id, event_type, payload, created_at)
                        values (?, ?, ?, ?, ?)
                        """,
                id, aggregateId, eventType, payload, Timestamp.from(createdAt));
    }

    /**
     * Tries to become the only active publisher, without waiting. The lock is released automatically when
     * the transaction ends — including when the process dies, because the connection closes.
     *
     * <p>Why one publisher instead of {@code FOR UPDATE SKIP LOCKED}: with SKIP LOCKED, two instances can
     * take event 1 and event 2 of the same payment and publish them in the wrong order.
     */
    public boolean tryLockPublisher() {
        return Boolean.TRUE.equals(
                jdbc.queryForObject("select pg_try_advisory_xact_lock(?)", Boolean.class, PUBLISHER_LOCK_ID));
    }

    public List<Pending> findUnpublished(int limit) {
        return jdbc.query("""
                        select seq, id, aggregate_id, event_type, payload
                        from outbox_events where published_at is null
                        order by seq limit ?
                        """,
                (rs, i) -> new Pending(rs.getLong("seq"), rs.getObject("id", UUID.class),
                        rs.getObject("aggregate_id", UUID.class), rs.getString("event_type"), rs.getString("payload")),
                limit);
    }

    public void markPublished(List<Long> seqs, Instant at) {
        if (seqs.isEmpty()) {
            return;
        }
        jdbc.update("update outbox_events set published_at = ? where seq = any(?)",
                Timestamp.from(at), seqs.toArray(Long[]::new));
    }

    public void recordFailure(long seq, String error) {
        jdbc.update("update outbox_events set attempts = attempts + 1, last_error = left(?, 512) where seq = ?",
                error, seq);
    }

    public int deletePublishedBefore(Instant cutoff) {
        return jdbc.update("delete from outbox_events where published_at < ?", Timestamp.from(cutoff));
    }
}
