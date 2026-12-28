package io.github.ayushagra63.payments.payment.acquirer;

import io.github.ayushagra63.payments.common.Money;
import io.github.ayushagra63.payments.payment.acquirer.AcquirerUnavailableException.Reason;
import io.github.ayushagra63.payments.payment.card.CardData;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.timelimiter.TimeLimiter;

import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Wraps the real acquirer with a time limit, a circuit breaker and a retry, and decides what each response
 * code means for them.
 *
 * <h2>Which failures are retried</h2>
 * <ul>
 *   <li><b>Soft codes</b> (91 issuer unavailable, 96 system malfunction) are retried with backoff: the network
 *       answered that it did not process the request, so trying again cannot charge twice.</li>
 *   <li><b>Hard declines</b> (05, 51, 54, 59) are never retried: the issuer said no, and networks fine
 *       merchants that keep retrying declined cards.</li>
 *   <li><b>Unknown outcomes</b> (timeouts, errors) are never retried either: the acquirer may already have
 *       placed the hold or moved the money, and a blind retry could do it twice. They surface as
 *       {@link AcquirerUnavailableException}.</li>
 * </ul>
 *
 * <h2>What opens the circuit</h2>
 * Soft codes, timeouts and errors. A hard decline is a correct, fast answer from a healthy acquirer, so a
 * burst of "insufficient funds" must not cut every merchant off.
 *
 * <p>Order: {@code Retry(CircuitBreaker(TimeLimiter(call)))} — each attempt is timed and counted by the
 * breaker, and an open breaker stops the retries immediately.
 */
public class ResilientAcquirerGateway implements AcquirerGateway, AutoCloseable {

    /** Name of the Resilience4j instances; their numbers live under {@code resilience4j.*.instances.acquirer}. */
    public static final String NAME = "acquirer";

    private static final Duration UNKNOWN_OUTCOME_RETRY_AFTER = Duration.ofSeconds(1);

    private final AcquirerGateway delegate;
    private final CircuitBreaker circuitBreaker;
    private final Retry retry;
    private final TimeLimiter timeLimiter;
    // The time limiter needs the call on another thread so it can stop waiting for it. Virtual threads make
    // one thread per call cheap.
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    public ResilientAcquirerGateway(AcquirerGateway delegate, CircuitBreaker circuitBreaker, Retry retry,
                                    TimeLimiter timeLimiter) {
        this.delegate = delegate;
        this.circuitBreaker = circuitBreaker;
        this.retry = retry;
        this.timeLimiter = timeLimiter;
    }

    /** A response code saying "not processed, try again" — the only result worth retrying. */
    public static boolean isSoftFailure(Object result) {
        return result instanceof AcquirerResult r && r.responseCode().retryable();
    }

    /** Applies the decline-code rules to the circuit breaker; the numbers come from configuration. */
    public static CircuitBreakerConfig.Builder applyPolicy(CircuitBreakerConfig.Builder builder) {
        return builder.recordResult(ResilientAcquirerGateway::isSoftFailure);
    }

    /** Applies the decline-code rules to the retry: soft codes only, never an exception. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static RetryConfig.Builder applyPolicy(RetryConfig.Builder builder) {
        return builder
                .retryOnResult((Predicate<Object>) ResilientAcquirerGateway::isSoftFailure)
                .retryOnException(e -> false);
    }

    @Override
    public AcquirerResult authorize(UUID paymentId, Money amount, CardData card) {
        return call("authorize", () -> delegate.authorize(paymentId, amount, card));
    }

    @Override
    public AcquirerResult capture(String acquirerReference, Money amount) {
        return call("capture", () -> delegate.capture(acquirerReference, amount));
    }

    @Override
    public AcquirerResult voidAuthorization(String acquirerReference) {
        return call("void", () -> delegate.voidAuthorization(acquirerReference));
    }

    @Override
    public AcquirerResult refund(String acquirerReference, Money amount) {
        return call("refund", () -> delegate.refund(acquirerReference, amount));
    }

    private AcquirerResult call(String operation, Supplier<AcquirerResult> operationCall) {
        Callable<AcquirerResult> timed = TimeLimiter.decorateFutureSupplier(timeLimiter,
                () -> CompletableFuture.supplyAsync(operationCall, executor));
        Callable<AcquirerResult> guarded = CircuitBreaker.decorateCallable(circuitBreaker, timed);
        Callable<AcquirerResult> retried = Retry.decorateCallable(retry, guarded);
        try {
            return retried.call();
        } catch (CallNotPermittedException e) {
            throw new AcquirerUnavailableException(operation, Reason.CIRCUIT_OPEN, openStateWait(), e);
        } catch (TimeoutException e) {
            throw new AcquirerUnavailableException(operation, Reason.TIMEOUT, UNKNOWN_OUTCOME_RETRY_AFTER, e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AcquirerUnavailableException(operation, Reason.ERROR, UNKNOWN_OUTCOME_RETRY_AFTER, e);
        } catch (Exception e) {
            throw new AcquirerUnavailableException(operation, Reason.ERROR, UNKNOWN_OUTCOME_RETRY_AFTER, e);
        }
    }

    private Duration openStateWait() {
        Long millis = circuitBreaker.getCircuitBreakerConfig().getWaitIntervalFunctionInOpenState().apply(1);
        return Duration.ofMillis(millis == null ? 0 : millis);
    }

    /** Does not wait for a hung acquirer call on shutdown; its outcome is unknown either way. */
    @Override
    public void close() {
        executor.shutdownNow();
    }
}
