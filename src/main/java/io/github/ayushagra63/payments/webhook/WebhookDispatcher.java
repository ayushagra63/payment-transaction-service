package io.github.ayushagra63.payments.webhook;

import io.github.ayushagra63.payments.outbox.CloudEvent;
import io.github.ayushagra63.payments.webhook.WebhookStore.Endpoint;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Consumes payment events from Kafka and POSTs each one, signed, to every enabled endpoint of its merchant.
 *
 * <h2>Exactly-once is impossible over HTTP — so: at-least-once plus dedup on both sides</h2>
 * Kafka may hand us the same event twice, so each successful (event, endpoint) delivery is recorded in an
 * inbox table and skipped next time. A crash between "receiver answered 200" and "inbox row saved" still
 * causes one re-send, which is why the event id travels in {@code webhook-id}: receivers dedupe on it.
 *
 * <h2>Failures</h2>
 * Every endpoint is tried; only the ones that failed are retried (the others are already in the inbox).
 * After {@code payments.webhooks.max-attempts} the event goes to the dead-letter topic for inspection and
 * replay, and the consumer moves on.
 */
@Component
public class WebhookDispatcher {

    private static final Logger log = LoggerFactory.getLogger(WebhookDispatcher.class);
    private static final String PAYMENT_TYPES = CloudEvent.TYPE_PREFIX + "payment.";

    private final WebhookStore store;
    private final RestClient http;
    private final JsonMapper json;
    private final Clock clock;

    public WebhookDispatcher(WebhookStore store, RestClient webhookRestClient, JsonMapper json, Clock clock) {
        this.store = store;
        this.http = webhookRestClient;
        this.json = json;
        this.clock = clock;
    }

    @KafkaListener(id = "webhook-dispatcher", topics = "${payments.outbox.topic:payments.events}",
            groupId = "${payments.webhooks.consumer-group:webhook-dispatcher}")
    public void onEvent(ConsumerRecord<String, String> record) {
        JsonNode event = parse(record.value());
        String type = event.path("type").asString("");
        if (!type.startsWith(PAYMENT_TYPES)) {
            return;   // not a payment event: nothing for merchants
        }
        UUID eventId = uuid(event.path("id").asString(""));
        String merchantId = event.path("data").path("merchantId").asString("");
        if (merchantId.isBlank()) {
            throw new UnreadableEventException("Payment event " + eventId + " has no merchantId");
        }

        List<String> failures = new ArrayList<>();
        for (Endpoint endpoint : store.findEnabled(merchantId)) {
            if (store.isDelivered(eventId, endpoint.id())) {
                continue;
            }
            try {
                int status = deliver(endpoint, eventId, record.value());
                store.recordDelivered(eventId, endpoint.id(), status, clock.instant());
            } catch (RuntimeException e) {
                log.warn("Webhook {} to endpoint {} failed: {}", eventId, endpoint.id(), e.getMessage());
                failures.add(endpoint.id() + ": " + e.getMessage());
            }
        }
        if (!failures.isEmpty()) {
            throw new WebhookDeliveryException("Webhook " + eventId + " failed for " + failures);
        }
    }

    /** Sends the CloudEvent exactly as published. Only a 2xx counts; redirects are not followed. */
    private int deliver(Endpoint endpoint, UUID eventId, String body) {
        String id = eventId.toString();
        long timestamp = clock.instant().getEpochSecond();
        return http.post()
                .uri(endpoint.url())
                .contentType(MediaType.APPLICATION_JSON)
                .header("webhook-id", id)
                .header("webhook-timestamp", Long.toString(timestamp))
                .header("webhook-signature", WebhookSigner.sign(endpoint.secret(), id, timestamp, body))
                .body(body)
                .exchange((request, response) -> {
                    int status = response.getStatusCode().value();
                    if (!response.getStatusCode().is2xxSuccessful()) {
                        throw new WebhookDeliveryException("HTTP " + status);
                    }
                    return status;
                });
    }

    private JsonNode parse(String value) {
        try {
            return json.readTree(value);
        } catch (JacksonException e) {
            throw new UnreadableEventException("Event is not valid JSON: " + e.getOriginalMessage());
        }
    }

    private static UUID uuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            throw new UnreadableEventException("Event id is not a UUID: " + value);
        }
    }

    /** A delivery that may succeed later: retried with backoff, then dead-lettered. */
    public static class WebhookDeliveryException extends RuntimeException {
        public WebhookDeliveryException(String message) {
            super(message);
        }
    }

    /** A message that can never be processed: dead-lettered immediately, no retries. */
    public static class UnreadableEventException extends RuntimeException {
        public UnreadableEventException(String message) {
            super(message);
        }
    }
}
