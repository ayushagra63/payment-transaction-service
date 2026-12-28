package io.github.ayushagra63.payments.idempotency;

import io.github.ayushagra63.payments.payment.api.CurrentMerchant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties(IdempotencyProperties.class)
public class IdempotencyConfig {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyConfig.class);

    @Bean
    FilterRegistrationBean<IdempotencyFilter> idempotencyFilter(IdempotencyStore store, CurrentMerchant merchant,
                                                                IdempotencyProperties props) {
        var registration = new FilterRegistrationBean<>(new IdempotencyFilter(store, merchant, props));
        registration.addUrlPatterns("/v1/*");
        // Runs late, so later authentication filters have already identified the merchant.
        registration.setOrder(Ordered.LOWEST_PRECEDENCE - 10);
        return registration;
    }

    @Bean
    ExpiredKeyCleanup expiredIdempotencyKeyCleanup(IdempotencyStore store) {
        return new ExpiredKeyCleanup(store);
    }

    /** Deletes keys past their TTL so the table does not grow forever. */
    static class ExpiredKeyCleanup {

        private final IdempotencyStore store;

        ExpiredKeyCleanup(IdempotencyStore store) {
            this.store = store;
        }

        @Scheduled(fixedDelayString = "${payments.idempotency.cleanup-interval:PT1H}",
                initialDelayString = "${payments.idempotency.cleanup-interval:PT1H}")
        void run() {
            int deleted = store.deleteExpired();
            if (deleted > 0) {
                log.info("Deleted {} expired idempotency keys", deleted);
            }
        }
    }
}
