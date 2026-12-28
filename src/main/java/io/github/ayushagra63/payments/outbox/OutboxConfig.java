package io.github.ayushagra63.payments.outbox;

import org.apache.kafka.clients.admin.NewTopic;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(OutboxProperties.class)
public class OutboxConfig {

    private static final Logger log = LoggerFactory.getLogger(OutboxConfig.class);

    /** Created on startup if missing (Spring's KafkaAdmin applies every NewTopic bean). */
    @Bean
    NewTopic paymentEventsTopic(OutboxProperties props) {
        return TopicBuilder.name(props.topic()).partitions(props.partitions()).replicas(props.replicas()).build();
    }

    @Bean
    OutboxJobs outboxJobs(OutboxPublisher publisher, OutboxStore store, OutboxProperties props, Clock clock) {
        return new OutboxJobs(publisher, store, props, clock);
    }

    static class OutboxJobs {

        private final OutboxPublisher publisher;
        private final OutboxStore store;
        private final OutboxProperties props;
        private final Clock clock;

        OutboxJobs(OutboxPublisher publisher, OutboxStore store, OutboxProperties props, Clock clock) {
            this.publisher = publisher;
            this.store = store;
            this.props = props;
            this.clock = clock;
        }

        @Scheduled(fixedDelayString = "${payments.outbox.poll-interval:PT0.5S}")
        void publish() {
            try {
                publisher.publishBatch();
            } catch (RuntimeException e) {
                // e.g. database unavailable; the next tick tries again.
                log.warn("Outbox poll failed: {}", e.toString());
            }
        }

        /** Published rows are only kept for debugging; delete them after the retention period. */
        @Scheduled(fixedDelayString = "${payments.outbox.cleanup-interval:PT1H}",
                initialDelayString = "${payments.outbox.cleanup-interval:PT1H}")
        void cleanup() {
            int deleted = store.deletePublishedBefore(clock.instant().minus(props.retention()));
            if (deleted > 0) {
                log.info("Deleted {} published outbox rows", deleted);
            }
        }
    }
}
