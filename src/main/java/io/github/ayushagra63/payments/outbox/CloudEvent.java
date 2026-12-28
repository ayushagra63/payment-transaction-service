package io.github.ayushagra63.payments.outbox;

import java.time.Instant;
import java.util.UUID;

/**
 * A <a href="https://github.com/cloudevents/spec/blob/v1.0.2/cloudevents/spec.md">CloudEvents 1.0</a>
 * envelope in structured mode: the whole envelope is the Kafka message value. A vendor-neutral envelope
 * means consumers can route on {@code type} and dedupe on {@code id} without knowing this service.
 *
 * @param id      unique per event; consumers use it to drop duplicates (delivery is at-least-once)
 * @param subject the entity the event is about (the payment id)
 */
public record CloudEvent<T>(String specversion, UUID id, String source, String type, String subject,
                            Instant time, String datacontenttype, T data) {

    public static final String SPEC_VERSION = "1.0";
    public static final String SOURCE = "/payment-transaction-service";
    /** Reverse-DNS prefix, as the spec recommends, so event types cannot clash with other producers'. */
    public static final String TYPE_PREFIX = "io.github.ayushagra63.";
    /** Kafka header value that marks a structured-mode CloudEvent. */
    public static final String CONTENT_TYPE = "application/cloudevents+json; charset=UTF-8";

    public static <T> CloudEvent<T> of(UUID id, String type, String subject, Instant time, T data) {
        return new CloudEvent<>(SPEC_VERSION, id, SOURCE, TYPE_PREFIX + type, subject, time, "application/json", data);
    }
}
