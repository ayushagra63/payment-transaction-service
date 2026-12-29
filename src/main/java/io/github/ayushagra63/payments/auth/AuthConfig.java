package io.github.ayushagra63.payments.auth;

import io.github.ayushagra63.payments.common.Ids;
import io.github.ayushagra63.payments.payment.api.CurrentMerchant;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;

import java.time.Clock;

/**
 * Filter order on {@code /v1/*}: authenticate → rate limit → idempotency (which needs the merchant to scope
 * its keys, and must never store a 401 or 429).
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AuthProperties.class)
public class AuthConfig {

    static final int AUTH_ORDER = Ordered.LOWEST_PRECEDENCE - 30;
    static final int RATE_LIMIT_ORDER = Ordered.LOWEST_PRECEDENCE - 20;

    private static final Logger log = LoggerFactory.getLogger(AuthConfig.class);

    @Bean
    FilterRegistrationBean<ApiKeyAuthFilter> apiKeyAuthFilter(ApiKeyStore store) {
        var registration = new FilterRegistrationBean<>(new ApiKeyAuthFilter(store));
        registration.addUrlPatterns("/v1/*");
        registration.setOrder(AUTH_ORDER);
        return registration;
    }

    @Bean
    FilterRegistrationBean<RateLimitFilter> rateLimitFilter(RateLimiterRegistry registry, CurrentMerchant merchant) {
        var registration = new FilterRegistrationBean<>(new RateLimitFilter(registry, merchant));
        registration.addUrlPatterns("/v1/*");
        registration.setOrder(RATE_LIMIT_ORDER);
        return registration;
    }

    @Bean
    ApplicationRunner bootstrapApiKey(AuthProperties props, ApiKeyStore store, Clock clock) {
        return args -> {
            if (!props.hasBootstrapKey()) {
                return;
            }
            if (props.bootstrapMerchantId() == null || props.bootstrapMerchantId().isBlank()) {
                throw new IllegalStateException("payments.auth.bootstrap-api-key needs payments.auth.bootstrap-merchant-id");
            }
            if (store.insertIfAbsent(Ids.newId(), props.bootstrapMerchantId(), ApiKeys.hash(props.bootstrapApiKey()),
                    clock.instant())) {
                log.info("Created the bootstrap API key for merchant {}", props.bootstrapMerchantId());
            }
        };
    }
}
