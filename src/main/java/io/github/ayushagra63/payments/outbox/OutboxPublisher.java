package io.github.ayushagra63.payments.outbox;

import io.github.ayushagra63.payments.outbox.OutboxStore.Pending;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Polling publisher: moves outbox rows to Kafka, oldest first.
 *
 * <h2>Delivery guarantee: at-least-once</h2>
 * A row is marked published only after Kafka acknowledged it. If the process dies between the
 * acknowledgement and the commit, the row is sent again on the next poll — so consumers must dedupe on
 * the event id. The reverse (marked but never sent) cannot happen.
 *
 * <h2>Ordering</h2>
 * Only one publisher runs at a time (an advisory lock), rows go out in {@code seq} order, and the Kafka key
 * is the payment id, so all events of one payment land on one partition in the order they happened. On
 * the first failed send the batch stops, so a later event can never overtake an earlier one.
 *
 * <h2>Why a transaction is held open during the sends</h2>
 * The advisory lock lives as long as the transaction. This is a background job, not a request, and each
 * send is bounded by {@code payments.outbox.send-timeout} and the producer's own delivery timeout.
 */
@Component
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private final OutboxStore store;
    private final KafkaTemplate<String, String> kafka;
    private final OutboxProperties props;
    private final TransactionTemplate tx;
    private final Clock clock;

    public OutboxPublisher(OutboxStore store, KafkaTemplate<String, String> kafka, OutboxProperties props,
                           TransactionTemplate tx, Clock clock) {
        this.store = store;
        this.kafka = kafka;
        this.props = props;
        this.tx = tx;
        this.clock = clock;
    }

    /** Publishes one batch. Returns how many rows were published (0 if another instance holds the lock). */
    public int publishBatch() {
        Integer published = tx.execute(status -> {
            if (!store.tryLockPublisher()) {
                return 0;
            }
            List<Long> sent = new ArrayList<>();
            for (Pending message : store.findUnpublished(props.batchSize())) {
                try {
                    send(message);
                    sent.add(message.seq());
                } catch (Exception e) {
                    if (e instanceof InterruptedException) {
                        Thread.currentThread().interrupt();
                    }
                    log.warn("Outbox publish failed for event {} (seq {}); will retry", message.id(), message.seq(), e);
                    store.recordFailure(message.seq(), describe(e));
                    break;
                }
            }
            store.markPublished(sent, clock.instant());
            return sent.size();
        });
        return published == null ? 0 : published;
    }

    private void send(Pending message) throws Exception {
        var record = new ProducerRecord<>(props.topic(), message.aggregateId().toString(), message.payload());
        record.headers().add("content-type", CloudEvent.CONTENT_TYPE.getBytes(StandardCharsets.UTF_8));
        kafka.send(record).get(props.sendTimeout().toMillis(), TimeUnit.MILLISECONDS);
    }

    private static String describe(Exception e) {
        Throwable cause = e instanceof ExecutionException && e.getCause() != null ? e.getCause() : e;
        return cause.getClass().getSimpleName() + ": " + cause.getMessage();
    }
}
