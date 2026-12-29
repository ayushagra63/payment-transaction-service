package io.github.ayushagra63.payments.webhook;

import io.github.ayushagra63.payments.outbox.OutboxProperties;
import io.github.ayushagra63.payments.webhook.WebhookDispatcher.UnreadableEventException;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.ExponentialBackOffWithMaxRetries;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.client.RestClient;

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
     * The one place the "public addresses only" rule lives: used to check URLs at registration and, inside the
     * HTTP client, for every connection.
     */
    @Bean
    PublicOnlyDnsResolver webhookDnsResolver() {
        return new PublicOnlyDnsResolver(SystemDefaultDnsResolver.INSTANCE);
    }

    /**
     * Short timeouts (a slow merchant must not stall the consumer), no redirects (a redirect could point the
     * signed request somewhere the merchant never registered), no automatic retries (the Kafka error handler
     * owns retries) and no cookies (one merchant's receiver must not set state seen by another's). Every
     * connection resolves through {@link PublicOnlyDnsResolver} unless private networks are allowed.
     */
    @Bean(destroyMethod = "close")
    CloseableHttpClient webhookHttpClient(WebhookProperties props, PublicOnlyDnsResolver publicOnly) {
        DnsResolver dns = props.allowPrivateNetworks() ? SystemDefaultDnsResolver.INSTANCE : publicOnly;
        var connections = PoolingHttpClientConnectionManagerBuilder.create()
                .setDnsResolver(dns)
                .setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(Timeout.of(props.connectTimeout()))
                        .setSocketTimeout(Timeout.of(props.readTimeout()))
                        .build())
                .build();
        return HttpClients.custom()
                .setConnectionManager(connections)
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setResponseTimeout(Timeout.of(props.readTimeout()))
                        .build())
                .disableRedirectHandling()
                .disableAutomaticRetries()
                .disableCookieManagement()
                .build();
    }

    @Bean
    RestClient webhookRestClient(CloseableHttpClient webhookHttpClient) {
        return RestClient.builder().requestFactory(new HttpComponentsClientHttpRequestFactory(webhookHttpClient)).build();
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
