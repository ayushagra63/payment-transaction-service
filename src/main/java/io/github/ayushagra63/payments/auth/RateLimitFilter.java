package io.github.ayushagra63.payments.auth;

import io.github.ayushagra63.payments.common.Problems;
import io.github.ayushagra63.payments.payment.api.CurrentMerchant;
import io.github.resilience4j.ratelimiter.RateLimiter;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Per-merchant request limit, so one merchant's traffic burst (or a runaway retry loop) cannot starve the
 * others. Runs after {@link ApiKeyAuthFilter}: only authenticated merchants get a limiter, which keeps the
 * number of limiters bounded by the number of merchants.
 *
 * <p>Limits are per instance (in memory). Several instances behind a load balancer would each allow the
 * full rate; a shared limit would need a central store such as Redis.
 */
public class RateLimitFilter extends OncePerRequestFilter {

    /** Named configuration in {@code resilience4j.ratelimiter.configs}. */
    static final String CONFIG = "merchant";

    private final RateLimiterRegistry registry;
    private final CurrentMerchant merchant;

    public RateLimitFilter(RateLimiterRegistry registry, CurrentMerchant merchant) {
        this.registry = registry;
        this.merchant = merchant;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        RateLimiter limiter = limiterFor(merchant.id());
        if (!limiter.acquirePermission()) {
            response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfterSeconds(limiter)));
            Problems.write(response, HttpStatus.TOO_MANY_REQUESTS, "rate_limited",
                    "Too many requests for this merchant; retry after the Retry-After delay");
            return;
        }
        chain.doFilter(request, response);
    }

    RateLimiter limiterFor(String merchantId) {
        return registry.rateLimiter("merchant:" + merchantId, CONFIG);
    }

    /** Whole seconds until the limit refreshes, rounded up and at least 1. */
    private static long retryAfterSeconds(RateLimiter limiter) {
        long millis = limiter.getRateLimiterConfig().getLimitRefreshPeriod().toMillis();
        return Math.max(1, (millis + 999) / 1000);
    }
}
