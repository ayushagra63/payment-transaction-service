package io.github.ayushagra63.payments.outbox;

import io.github.ayushagra63.payments.outbox.OutboxStore.Pending;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Failure paths of the publisher, which are hard to provoke against a real broker. */
class OutboxPublisherTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:00Z");

    private final OutboxStore store = mock(OutboxStore.class);
    @SuppressWarnings("unchecked")
    private final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
    private OutboxPublisher publisher;

    private final Pending first = pending(1);
    private final Pending second = pending(2);
    private final Pending third = pending(3);

    @BeforeEach
    void setUp() {
        var props = new OutboxProperties("payments.events", 3, 1, 100, null, null);
        publisher = new OutboxPublisher(store, kafka, props, new TransactionTemplate(new NoOpTransactionManager()),
                Clock.fixed(NOW, ZoneOffset.UTC));
        when(store.tryLockPublisher()).thenReturn(true);
        when(store.findUnpublished(anyInt())).thenReturn(List.of(first, second, third));
    }

    @Test
    @SuppressWarnings("unchecked")
    void publishesInOrderKeyedByAggregateAndMarksAllPublished() {
        when(kafka.send(any(ProducerRecord.class))).thenReturn(CompletableFuture.completedFuture(null));

        assertThat(publisher.publishBatch()).isEqualTo(3);

        ArgumentCaptor<ProducerRecord<String, String>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafka, times(3)).send(sent.capture());
        assertThat(sent.getAllValues()).extracting(ProducerRecord::value).containsExactly("p1", "p2", "p3");
        assertThat(sent.getAllValues()).extracting(ProducerRecord::key)
                .containsExactly(first.aggregateId().toString(), second.aggregateId().toString(),
                        third.aggregateId().toString());
        assertThat(new String(sent.getValue().headers().lastHeader("content-type").value()))
                .isEqualTo(CloudEvent.CONTENT_TYPE);
        verify(store).markPublished(List.of(1L, 2L, 3L), NOW);
        verify(store, never()).recordFailure(anyLong(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    void stopsAtFirstFailureSoLaterEventsCannotOvertakeIt() {
        when(kafka.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(null))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker down")));

        assertThat(publisher.publishBatch()).isEqualTo(1);

        verify(kafka, times(2)).send(any(ProducerRecord.class));   // third was never attempted
        verify(store).markPublished(List.of(1L), NOW);
        verify(store).recordFailure(eq(2L), contains("broker down"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void synchronousSendErrorIsRecordedNotThrown() {
        when(kafka.send(any(ProducerRecord.class))).thenThrow(new IllegalStateException("metadata timeout"));

        assertThat(publisher.publishBatch()).isZero();

        verify(store).markPublished(List.of(), NOW);
        verify(store).recordFailure(eq(1L), contains("metadata timeout"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void doesNothingWhenAnotherInstanceHoldsTheLock() {
        when(store.tryLockPublisher()).thenReturn(false);

        assertThat(publisher.publishBatch()).isZero();

        verify(store, never()).findUnpublished(anyInt());
        verify(kafka, never()).send(any(ProducerRecord.class));
    }

    private static Pending pending(long seq) {
        return new Pending(seq, UUID.randomUUID(), UUID.randomUUID(), "type", "p" + seq);
    }

    /** Runs the callback with no real transaction, so the publisher's logic can be tested alone. */
    private static final class NoOpTransactionManager extends AbstractPlatformTransactionManager {

        @Override
        protected Object doGetTransaction() {
            return new Object();
        }

        @Override
        protected void doBegin(Object transaction, TransactionDefinition definition) {
        }

        @Override
        protected void doCommit(DefaultTransactionStatus status) {
        }

        @Override
        protected void doRollback(DefaultTransactionStatus status) {
        }
    }
}
