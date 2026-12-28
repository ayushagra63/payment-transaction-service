package io.github.ayushagra63.payments.outbox;

import io.github.ayushagra63.payments.TestcontainersConfiguration;
import io.github.ayushagra63.payments.common.Ids;
import io.github.ayushagra63.payments.common.Money;
import io.github.ayushagra63.payments.payment.PaymentService;
import io.github.ayushagra63.payments.payment.PaymentService.AuthorizeCommand;
import io.github.ayushagra63.payments.payment.card.CardData;
import io.github.ayushagra63.payments.payment.domain.Payment;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

@SpringBootTest
@Import(TestcontainersConfiguration.class)
class OutboxIntegrationTest {

    private static final String MERCHANT = "mch_outbox";
    private static final String PREFIX = CloudEvent.TYPE_PREFIX;

    @Autowired
    PaymentService service;

    @Autowired
    Outbox outbox;

    @Autowired
    OutboxPublisher publisher;

    @Autowired
    OutboxProperties props;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TransactionTemplate tx;

    @Autowired
    KafkaContainer kafka;

    @Autowired
    JsonMapper json;

    // ---- write side: the outbox row is part of the business transaction ---------------------

    @Test
    void everyAuditEventGetsAnOutboxRowWithTheSameIdAndACloudEventsEnvelope() {
        Payment p = authorize(true);

        Set<UUID> eventIds = Set.copyOf(jdbc.queryForList(
                "select id from payment_events where payment_id = ?", UUID.class, p.getId()));
        List<Map<String, Object>> rows = outboxRows(p.getId());

        assertThat(rows).extracting(r -> (UUID) r.get("id")).containsExactlyInAnyOrderElementsOf(eventIds);
        assertThat(rows).extracting(r -> r.get("event_type")).containsExactly(
                PREFIX + "payment.authorization_requested", PREFIX + "payment.authorized", PREFIX + "payment.captured");

        JsonNode captured = json.readTree((String) rows.getLast().get("payload"));
        assertThat(captured.path("specversion").asString()).isEqualTo("1.0");
        assertThat(captured.path("id").asString()).isEqualTo(rows.getLast().get("id").toString());
        assertThat(captured.path("source").asString()).isEqualTo(CloudEvent.SOURCE);
        assertThat(captured.path("type").asString()).isEqualTo(PREFIX + "payment.captured");
        assertThat(captured.path("subject").asString()).isEqualTo(p.getId().toString());
        assertThat(captured.path("datacontenttype").asString()).isEqualTo("application/json");
        assertThat(Instant.parse(captured.path("time").asString())).isNotNull();
        JsonNode data = captured.path("data");
        assertThat(data.path("paymentId").asString()).isEqualTo(p.getId().toString());
        assertThat(data.path("merchantId").asString()).isEqualTo(MERCHANT);
        assertThat(data.path("status").asString()).isEqualTo("CAPTURED");
        assertThat(data.path("amount").path("value").asLong()).isEqualTo(5_000);
        assertThat(data.path("amount").path("currency").asString()).isEqualTo("USD");

        // Published events leave the PCI boundary: no card number, no CVC, not even the BIN.
        rows.forEach(r -> assertThat((String) r.get("payload"))
                .doesNotContain("4242424242424242", "424242", "cvc", "\"123\""));
    }

    @Test
    void outboxRowRollsBackWithTheBusinessTransaction() {
        Payment p = authorize(false);
        int outboxBefore = outboxRows(p.getId()).size();
        int eventsBefore = countEvents(p.getId());

        tx.executeWithoutResult(status -> {
            service.capture(MERCHANT, p.getId(), null);   // joins this transaction, writes event + outbox row
            status.setRollbackOnly();                     // ...then the whole thing is undone
        });

        assertThat(outboxRows(p.getId())).hasSize(outboxBefore);
        assertThat(countEvents(p.getId())).isEqualTo(eventsBefore);
        assertThat(service.get(MERCHANT, p.getId()).getStatus().name()).isEqualTo("AUTHORIZED");
    }

    @Test
    void appendOutsideATransactionIsRejected() {
        assertThatThrownBy(() -> outbox.append(Ids.newId(), UUID.randomUUID(), "test.no_tx", Map.of(), Instant.now()))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    // ---- read side: the publisher moves rows to Kafka --------------------------------------

    @Test
    void publishesEachPaymentsEventsToKafkaInOrderKeyedByPaymentId() {
        Payment p = authorize(true);
        service.refund(MERCHANT, p.getId(), Money.of(1_000, "USD"), "partial");
        String key = p.getId().toString();

        List<ConsumerRecord<String, String>> records;
        try (var reader = new KafkaTopicReader(kafka.getBootstrapServers(), props.topic())) {
            records = reader.pollUntil(rs -> rs.stream().filter(r -> key.equals(r.key())).count() >= 4,
                            Duration.ofSeconds(30))
                    .stream().filter(r -> key.equals(r.key())).toList();
        }

        assertThat(records).extracting(r -> json.readTree(r.value()).path("type").asString()).containsExactly(
                PREFIX + "payment.authorization_requested", PREFIX + "payment.authorized",
                PREFIX + "payment.captured", PREFIX + "payment.refunded");
        assertThat(records).extracting(ConsumerRecord::partition).containsOnly(records.getFirst().partition());
        assertThat(new String(records.getFirst().headers().lastHeader("content-type").value()))
                .isEqualTo(CloudEvent.CONTENT_TYPE);

        // The exact stored bytes are what went out, and every row is marked published.
        Map<String, String> storedById = outboxRows(p.getId()).stream()
                .collect(Collectors.toMap(r -> r.get("id").toString(), r -> (String) r.get("payload")));
        records.forEach(r -> assertThat(r.value())
                .isEqualTo(storedById.get(json.readTree(r.value()).path("id").asString())));
        await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.queryForObject(
                "select count(*) from outbox_events where aggregate_id = ? and published_at is null",
                Integer.class, p.getId()) == 0);
    }

    @Test
    void concurrentPublishersPublishEachEventExactlyOnce() throws Exception {
        int events = 40;
        List<UUID> keys = new ArrayList<>();
        tx.executeWithoutResult(status -> {
            for (int i = 0; i < events; i++) {
                UUID aggregate = UUID.randomUUID();
                keys.add(aggregate);
                outbox.append(Ids.newId(), aggregate, "test.concurrency", Map.of("n", i), Instant.now());
            }
        });

        // Four "instances" race each other (and the scheduled publisher) to drain the same rows.
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(4)) {
            List<Callable<Void>> racers = new ArrayList<>();
            for (int t = 0; t < 4; t++) {
                racers.add(() -> {
                    start.await();
                    while (unpublished(keys) > 0) {
                        publisher.publishBatch();
                    }
                    return null;
                });
            }
            var futures = racers.stream().map(pool::submit).toList();
            start.countDown();
            for (var f : futures) {
                f.get();
            }
        }

        Set<String> ours = keys.stream().map(UUID::toString).collect(Collectors.toSet());
        try (var reader = new KafkaTopicReader(kafka.getBootstrapServers(), props.topic())) {
            reader.pollUntil(rs -> rs.stream().map(ConsumerRecord::key).filter(ours::contains).distinct().count()
                    == events, Duration.ofSeconds(30));
            Map<String, Long> copiesPerEvent = reader.pollFor(Duration.ofSeconds(2)).stream()
                    .map(ConsumerRecord::key).filter(ours::contains)
                    .collect(Collectors.groupingBy(k -> k, Collectors.counting()));

            assertThat(copiesPerEvent).hasSize(events);
            assertThat(copiesPerEvent.values()).containsOnly(1L);
        }
    }

    // ---- helpers ---------------------------------------------------------------------------

    private Payment authorize(boolean capture) {
        var card = CardData.of("4242424242424242", 12, 2031, "123", Clock.systemUTC());
        return service.authorize(new AuthorizeCommand(MERCHANT, "order-" + UUID.randomUUID(), Money.of(5_000, "USD"),
                card, capture));
    }

    private List<Map<String, Object>> outboxRows(UUID paymentId) {
        return jdbc.queryForList("select id, event_type, payload from outbox_events where aggregate_id = ? order by seq",
                paymentId);
    }

    private int countEvents(UUID paymentId) {
        return jdbc.queryForObject("select count(*) from payment_events where payment_id = ?", Integer.class, paymentId);
    }

    private int unpublished(List<UUID> aggregates) {
        return jdbc.queryForObject(
                "select count(*) from outbox_events where published_at is null and aggregate_id = any(?)",
                Integer.class, (Object) aggregates.toArray(UUID[]::new));
    }
}
