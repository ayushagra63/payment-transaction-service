package io.github.ayushagra63.payments.webhook;

import io.github.ayushagra63.payments.webhook.WebhookDispatcher.UnreadableEventException;
import io.github.ayushagra63.payments.webhook.WebhookDispatcher.WebhookDeliveryException;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DefaultErrorHandler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class WebhookConfigTest {

    @SuppressWarnings("unchecked")
    private final DefaultErrorHandler handler = new WebhookConfig().kafkaErrorHandler(mock(KafkaTemplate.class),
            new WebhookProperties(null, null, null, 0, null, false, false, null));

    @Test
    void unreadableEventsAreNeverRetried() {
        // removeClassification returns the stored "retryable?" flag: false = classified as not retryable.
        assertThat(handler.removeClassification(UnreadableEventException.class)).isFalse();
    }

    @Test
    void failedDeliveriesAreRetried() {
        assertThat(handler.removeClassification(WebhookDeliveryException.class)).isNull();   // default: retryable
    }
}
