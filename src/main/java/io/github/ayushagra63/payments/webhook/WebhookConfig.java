package io.github.ayushagra63.payments.webhook;

import io.github.ayushagra63.payments.outbox.OutboxProperties;
import io.github.ayushagra63.payments.webhook.WebhookDispatcher.UnreadableEventException;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Clock;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(WebhookProperties.class)
public class WebhookConfig {

    public static final String DEAD_LETTER_SUFFIX = ".DLT";

    private static final Logger log = LoggerFactory.getLogger(WebhookConfig.class);

    @Bean
    NewTopic paymentEventsDeadLetterTopic(OutboxProperties outbox) {
        return TopicBuilder.name(outbox.topic() + DEAD_LETTER_SUFFIX)
                .partitions(outbox.partitions()).replicas(outbox.replicas()).build();
    }

    /**
     * Short timeouts (a slow merchant must not stall the consumer) and no redirects (a redirect could point
     * the signed request somewhere the merchant never registered).
     */
    @Bean
    RestClient webhookRestClient(WebhookProperties props) {
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(props.connectTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        var factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(props.readTimeout());
        return RestClient.builder().requestFactory(factory).build();
    }

    /**
     * Retries a failed record in place with exponential backoff (0.5 s, 1 s, 2 s by default), then publishes
     * it to {@code <topic>.DLT} with the exception in its headers. Spring Boot applies this handler to the
     * listener container automatically.
     *
     * <p>Trade-off: retrying in place pauses that partition for a few seconds. Retries spread over hours (as
     * large providers do) would need separate retry topics.
     */
    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaTemplate<String, String> kafka, WebhookProperties props) {
        var recoverer = new DeadLetterPublishingRecoverer(kafka,
                // Negative partition = let Kafka choose by key, so the DLT keeps per-payment grouping.
                (record, e) -> new TopicPartition(record.topic() + DEAD_LETTER_SUFFIX, -1));
        var backOff = new ExponentialBackOffWithMaxRetries(props.maxAttempts() - 1);
        backOff.setInitialInterval(props.initialBackoff().toMillis());
        backOff.setMultiplier(2.0);
        var handler = new DefaultErrorHandler(recoverer, backOff);
        handler.addNotRetryableExceptions(UnreadableEventException.class);
        return handler;
    }

    @Bean
    DeliveryCleanup webhookDeliveryCleanup(WebhookStore store, WebhookProperties props, Clock clock) {
        return new DeliveryCleanup(store, props, clock);
    }

    /** Inbox rows only need to outlive Kafka's redelivery window; delete older ones. */
    static class DeliveryCleanup {

        private final WebhookStore store;
        private final WebhookProperties props;
        private final Clock clock;

        DeliveryCleanup(WebhookStore store, WebhookProperties props, Clock clock) {
            this.store = store;
            this.props = props;
            this.clock = clock;
        }

        @Scheduled(fixedDelayString = "${payments.webhooks.cleanup-interval:PT1H}",
                initialDelayString = "${payments.webhooks.cleanup-interval:PT1H}")
        void run() {
            int deleted = store.deleteDeliveredBefore(clock.instant().minus(props.deliveryRetention()));
            if (deleted > 0) {
                log.info("Deleted {} old webhook delivery records", deleted);
            }
        }
    }
}
