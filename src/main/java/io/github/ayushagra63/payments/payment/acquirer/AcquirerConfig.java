package io.github.ayushagra63.payments.payment.acquirer;

import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.common.circuitbreaker.configuration.CircuitBreakerConfigCustomizer;
import io.github.resilience4j.common.retry.configuration.RetryConfigCustomizer;
import io.github.resilience4j.retry.RetryRegistry;
import io.github.resilience4j.timelimiter.TimeLimiterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The acquirer the rest of the application sees: the simulator behind timeouts, a circuit breaker and retries.
 *
 * <p>Numbers (attempts, backoff, thresholds, timeout) are in {@code application.yml}; the rules for which
 * response codes count as failures are code, applied through the customizers below, so they cannot be lost
 * to a typo in a class name in YAML.
 */
@Configuration(proxyBeanMethods = false)
public class AcquirerConfig {

    @Bean
    CircuitBreakerConfigCustomizer acquirerCircuitBreakerPolicy() {
        return CircuitBreakerConfigCustomizer.of(ResilientAcquirerGateway.NAME, ResilientAcquirerGateway::applyPolicy);
    }

    @Bean
    RetryConfigCustomizer acquirerRetryPolicy() {
        return RetryConfigCustomizer.of(ResilientAcquirerGateway.NAME, ResilientAcquirerGateway::applyPolicy);
    }

    @Bean
    ResilientAcquirerGateway acquirerGateway(CircuitBreakerRegistry circuitBreakers, RetryRegistry retries,
                                             TimeLimiterRegistry timeLimiters) {
        return new ResilientAcquirerGateway(new SimulatedAcquirer(),
                circuitBreakers.circuitBreaker(ResilientAcquirerGateway.NAME),
                retries.retry(ResilientAcquirerGateway.NAME),
                timeLimiters.timeLimiter(ResilientAcquirerGateway.NAME));
    }
}
