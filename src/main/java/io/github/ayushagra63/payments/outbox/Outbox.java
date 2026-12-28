package io.github.ayushagra63.payments.outbox;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.UUID;

/**
 * The write side of the outbox: records "this event must be published" next to the business change.
 *
 * <p>{@link Propagation#MANDATORY} makes the guarantee structural: calling {@code append} outside a
 * transaction throws instead of silently writing an event for a change that might still roll back.
 */
@Component
public class Outbox {

    private final OutboxStore store;
    private final JsonMapper json;

    public Outbox(OutboxStore store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    /**
     * @param type short event type such as {@code payment.captured}; the CloudEvents prefix is added here
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void append(UUID eventId, UUID aggregateId, String type, Object data, Instant time) {
        CloudEvent<Object> event = CloudEvent.of(eventId, type, aggregateId.toString(), time, data);
        store.insert(eventId, aggregateId, event.type(), json.writeValueAsString(event), time);
    }
}
