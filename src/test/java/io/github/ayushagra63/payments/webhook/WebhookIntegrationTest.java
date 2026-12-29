package io.github.ayushagra63.payments.webhook;

import com.jayway.jsonpath.JsonPath;
import io.github.ayushagra63.payments.TestcontainersConfiguration;
import io.github.ayushagra63.payments.common.Ids;
import io.github.ayushagra63.payments.common.Money;
import io.github.ayushagra63.payments.outbox.CloudEvent;
import io.github.ayushagra63.payments.outbox.KafkaTopicReader;
import io.github.ayushagra63.payments.outbox.OutboxProperties;
import io.github.ayushagra63.payments.payment.PaymentService;
import io.github.ayushagra63.payments.payment.PaymentService.AuthorizeCommand;
import io.github.ayushagra63.payments.payment.card.CardData;
import io.github.ayushagra63.payments.payment.domain.Payment;
import io.github.ayushagra63.payments.webhook.TestWebhookReceiver.Received;
import io.github.ayushagra63.payments.webhook.WebhookStore.Endpoint;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.kafka.KafkaContainer;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class WebhookIntegrationTest {

    private static final String PREFIX = CloudEvent.TYPE_PREFIX;
    private static final Duration WAIT = Duration.ofSeconds(30);
    private static TestWebhookReceiver receiver;

    @Autowired
    MockMvc mvc;

    @Autowired
    PaymentService service;

    @Autowired
    WebhookStore store;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    KafkaContainer kafka;

    @Autowired
    OutboxProperties outbox;

    @Autowired
    JsonMapper json;

    @BeforeAll
    static void startReceiver() {
        receiver = new TestWebhookReceiver();
    }

    @AfterAll
    static void stopReceiver() {
        receiver.close();
    }

    // ---- registration ----------------------------------------------------------------------

    @Test
    void registeringAnEndpointReturnsItsSecretOnceAndNeverCaches() throws Exception {
        String body = mvc.perform(post("/v1/webhook-endpoints").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\": \"" + receiver.url("/registered") + "\"}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.url").value(receiver.url("/registered")))
                .andExpect(jsonPath("$.secret").value(org.hamcrest.Matchers.startsWith("whsec_")))
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(JsonPath.read(body, "$.id"));

        String secret = JsonPath.read(body, "$.secret");
        // At rest the secret is AES-GCM ciphertext; the store decrypts it back to exactly what the merchant got.
        String stored = jdbc.queryForObject("select secret_ciphertext from webhook_endpoints where id = ?",
                String.class, id);
        assertThat(stored).startsWith("v1:").doesNotContain(secret).doesNotContain(secret.substring("whsec_".length()));
        assertThat(store.findEnabled(TestcontainersConfiguration.MERCHANT_ID))
                .filteredOn(e -> e.id().equals(id)).singleElement()
                .extracting(Endpoint::secret).isEqualTo(secret);
        // Don't leave the shared demo merchant with an extra endpoint for other test classes.
        jdbc.update("update webhook_endpoints set enabled = false where id = ?", id);
    }

    @Test
    void rejectsAnInvalidUrlWithAProblemResponse() throws Exception {
        mvc.perform(post("/v1/webhook-endpoints").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"url\": \"ftp://shop.example/hooks\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_request"))
                .andExpect(jsonPath("$.detail").value("url must use https"));
        mvc.perform(post("/v1/webhook-endpoints").contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"));
    }

    // ---- delivery --------------------------------------------------------------------------

    @Test
    void deliversSignedEventsInOrderOnlyToThePaymentsMerchant() {
        String merchant = newMerchant();
        Endpoint mine = register(merchant, "/orders-" + merchant);
        String otherMerchant = newMerchant();
        register(otherMerchant, "/other-" + otherMerchant);

        Payment p = authorize(merchant, true);

        List<Received> got = awaitDeliveries("/orders-" + merchant, p, 3);
        assertThat(got).extracting(r -> JsonPath.<String>read(r.body(), "$.type")).containsExactly(
                PREFIX + "payment.authorization_requested", PREFIX + "payment.authorized", PREFIX + "payment.captured");
        for (Received r : got) {
            assertThat(r.id()).isEqualTo(JsonPath.<String>read(r.body(), "$.id"));
            assertThat(r.contentType()).startsWith("application/json");
            assertThat(WebhookSigner.verify(mine.secret(), r.id(), r.timestamp(), r.body(), r.signature(),
                    Instant.now(), Duration.ofMinutes(5))).as("signature of %s", r.id()).isTrue();
            assertThat(r.body()).isEqualTo(jdbc.queryForObject("select payload from outbox_events where id = ?",
                    String.class, UUID.fromString(r.id())));
        }

        // The other merchant's endpoint gets nothing about this payment.
        sleep(Duration.ofSeconds(1));
        assertThat(receiver.at("/other-" + otherMerchant)).isEmpty();
    }

    @Test
    void aDuplicateKafkaMessageDoesNotSendASecondWebhook() {
        String merchant = newMerchant();
        String path = "/dedup-" + merchant;
        register(merchant, path);
        Payment p = authorize(merchant, false);
        Received authorized = awaitDeliveries(path, p, 2).getLast();

        // Replay the AUTHORIZED event onto the topic, as a producer retry or a consumer rebalance could.
        var duplicate = new ProducerRecord<>(outbox.topic(), p.getId().toString(), authorized.body());
        duplicate.headers().add("content-type", CloudEvent.CONTENT_TYPE.getBytes(StandardCharsets.UTF_8));
        kafkaTemplate.send(duplicate).join();
        // Same key -> same partition -> processed in order: once CAPTURED arrives, the duplicate was handled.
        service.capture(merchant, p.getId(), null);
        awaitDeliveries(path, p, 3);

        assertThat(receiver.at(path)).filteredOn(r -> r.id().equals(authorized.id())).hasSize(1);
    }

    @Test
    void aFailingEndpointIsRetriedThenDeadLetteredWhileHealthyEndpointsGetItOnce() {
        String merchant = newMerchant();
        String failing = "/fail-" + merchant;
        String healthy = "/ok-" + merchant;
        register(merchant, failing);
        register(merchant, healthy);

        Payment p = authorize(merchant, false);   // 2 events: authorization_requested, authorized

        List<ConsumerRecord<String, String>> dead;
        try (var reader = new KafkaTopicReader(kafka.getBootstrapServers(), outbox.topic() + WebhookConfig.DEAD_LETTER_SUFFIX)) {
            dead = reader.pollUntil(rs -> forPayment(rs, p).size() == 2, WAIT);
        }
        dead = forPayment(dead, p);

        assertThat(dead).extracting(r -> JsonPath.<String>read(r.value(), "$.type")).containsExactly(
                PREFIX + "payment.authorization_requested", PREFIX + "payment.authorized");
        assertThat(kafkaHeader(dead.getFirst(), KafkaHeaders.DLT_EXCEPTION_MESSAGE)).contains("HTTP 500");
        // 4 attempts per event at the failing endpoint; exactly 1 per event at the healthy one, thanks to the inbox.
        assertThat(receiver.at(failing)).hasSize(8);
        assertThat(receiver.at(healthy)).extracting(Received::id).doesNotHaveDuplicates().hasSize(2);
    }

    @Test
    void anUnreadableMessageIsDeadLetteredAsUnreadable() {
        String key = "garbage-" + UUID.randomUUID();
        kafkaTemplate.send(outbox.topic(), key, "this is not json").join();

        try (var reader = new KafkaTopicReader(kafka.getBootstrapServers(), outbox.topic() + WebhookConfig.DEAD_LETTER_SUFFIX)) {
            var dead = reader.pollUntil(rs -> rs.stream().anyMatch(r -> key.equals(r.key())), WAIT)
                    .stream().filter(r -> key.equals(r.key())).findFirst().orElseThrow();
            assertThat(kafkaHeader(dead, KafkaHeaders.DLT_EXCEPTION_CAUSE_FQCN))
                    .isEqualTo(WebhookDispatcher.UnreadableEventException.class.getName());
        }
    }

    // ---- helpers ---------------------------------------------------------------------------

    private static String newMerchant() {
        return "mch_wh_" + UUID.randomUUID().toString().substring(0, 8);
    }

    private Endpoint register(String merchant, String path) {
        var e = new Endpoint(Ids.newId(), merchant, receiver.url(path), WebhookSigner.newSecret(), Instant.now());
        store.insert(e);
        return e;
    }

    private Payment authorize(String merchant, boolean capture) {
        var card = CardData.of("4242424242424242", 12, 2031, "123", Clock.systemUTC());
        return service.authorize(new AuthorizeCommand(merchant, "order-" + UUID.randomUUID(), Money.of(2_500, "EUR"),
                card, capture));
    }

    private List<Received> awaitDeliveries(String path, Payment p, int count) {
        String subject = p.getId().toString();
        await().atMost(WAIT).until(() -> receiver.at(path).stream()
                .filter(r -> subject.equals(JsonPath.read(r.body(), "$.subject"))).count() >= count);
        return receiver.at(path);
    }

    private static List<ConsumerRecord<String, String>> forPayment(List<ConsumerRecord<String, String>> records,
                                                                   Payment p) {
        return records.stream().filter(r -> p.getId().toString().equals(r.key())).toList();
    }

    private static String kafkaHeader(ConsumerRecord<String, String> record, String name) {
        var h = record.headers().lastHeader(name);
        return h == null ? null : new String(h.value(), StandardCharsets.UTF_8);
    }

    private static void sleep(Duration d) {
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
