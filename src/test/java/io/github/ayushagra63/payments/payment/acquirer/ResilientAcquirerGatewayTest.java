package io.github.ayushagra63.payments.payment.acquirer;

import io.github.ayushagra63.payments.common.Money;
import io.github.ayushagra63.payments.payment.acquirer.AcquirerUnavailableException.Reason;
import io.github.ayushagra63.payments.payment.card.CardData;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.timelimiter.TimeLimiter;
import io.github.resilience4j.timelimiter.TimeLimiterConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The decline-code rules, with a scripted acquirer and small numbers so every case runs in milliseconds.
 * Uses the same {@code applyPolicy} methods that production wires through the Spring customizers.
 */
class ResilientAcquirerGatewayTest {

    private static final Money AMOUNT = Money.of(1_000, "USD");
    private static final Duration TIMEOUT = Duration.ofMillis(200);
    private static final Duration OPEN_WAIT = Duration.ofSeconds(30);

    private ScriptedAcquirer acquirer;
    private CircuitBreaker breaker;
    private ResilientAcquirerGateway gateway;

    @BeforeEach
    void setUp() {
        acquirer = new ScriptedAcquirer();
        breaker = CircuitBreaker.of("test", ResilientAcquirerGateway.applyPolicy(CircuitBreakerConfig.custom())
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(4)
                .minimumNumberOfCalls(4)
                .failureRateThreshold(50)
                .waitDurationInOpenState(OPEN_WAIT)
                .build());
        Retry retry = Retry.of("test", ResilientAcquirerGateway.applyPolicy(RetryConfig.custom())
                .maxAttempts(3)
                .waitDuration(Duration.ofMillis(1))
                .build());
        TimeLimiter timeLimiter = TimeLimiter.of(TimeLimiterConfig.custom().timeoutDuration(TIMEOUT).build());
        gateway = new ResilientAcquirerGateway(acquirer, breaker, retry, timeLimiter);
    }

    @AfterEach
    void tearDown() {
        gateway.close();
    }

    @Test
    void approvalPassesThroughWithOneCall() {
        acquirer.answer(ResponseCode.APPROVED);

        assertThat(authorize().responseCode()).isEqualTo(ResponseCode.APPROVED);
        assertThat(acquirer.calls()).isEqualTo(1);
    }

    @Test
    void hardDeclineIsNeverRetried() {
        acquirer.answer(ResponseCode.INSUFFICIENT_FUNDS);

        assertThat(authorize().responseCode()).isEqualTo(ResponseCode.INSUFFICIENT_FUNDS);
        assertThat(acquirer.calls()).isEqualTo(1);
    }

    @Test
    void softFailureIsRetriedUntilItSucceeds() {
        acquirer.answer(ResponseCode.ISSUER_UNAVAILABLE).answer(ResponseCode.APPROVED);

        assertThat(authorize().responseCode()).isEqualTo(ResponseCode.APPROVED);
        assertThat(acquirer.calls()).isEqualTo(2);
    }

    @Test
    void softFailureThatPersistsReturnsTheLastAnswerAfterMaxAttempts() {
        acquirer.answer(ResponseCode.SYSTEM_MALFUNCTION).answer(ResponseCode.SYSTEM_MALFUNCTION)
                .answer(ResponseCode.SYSTEM_MALFUNCTION).answer(ResponseCode.APPROVED);

        assertThat(authorize().responseCode()).isEqualTo(ResponseCode.SYSTEM_MALFUNCTION);
        assertThat(acquirer.calls()).isEqualTo(3);
    }

    @Test
    void errorIsAnUnknownOutcomeAndIsNotRetried() {
        acquirer.fail(new IllegalStateException("connection reset")).answer(ResponseCode.APPROVED);

        assertThatThrownBy(this::authorize)
                .isInstanceOfSatisfying(AcquirerUnavailableException.class, e -> {
                    assertThat(e.reason()).isEqualTo(Reason.ERROR);
                    assertThat(e).hasRootCauseMessage("connection reset");
                });
        assertThat(acquirer.calls()).isEqualTo(1);
    }

    @Test
    void slowCallTimesOutAndIsNotRetried() {
        acquirer.hang(Duration.ofSeconds(5)).answer(ResponseCode.APPROVED);

        long start = System.nanoTime();
        assertThatThrownBy(() -> gateway.capture("auth_1", AMOUNT))
                .isInstanceOfSatisfying(AcquirerUnavailableException.class,
                        e -> assertThat(e.reason()).isEqualTo(Reason.TIMEOUT));
        Duration took = Duration.ofNanos(System.nanoTime() - start);

        assertThat(took).isLessThan(TIMEOUT.multipliedBy(4));
        assertThat(acquirer.calls()).isEqualTo(1);
    }

    @Test
    void hardDeclinesNeverOpenTheCircuit() {
        for (int i = 0; i < 10; i++) {
            acquirer.answer(ResponseCode.DO_NOT_HONOR);
            authorize();
        }

        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(acquirer.calls()).isEqualTo(10);
    }

    @Test
    void softFailuresOpenTheCircuitWhichStopsRetriesAndFailsFastWithoutReachingTheAcquirer() {
        for (int i = 0; i < 6; i++) {
            acquirer.answer(ResponseCode.ISSUER_UNAVAILABLE);
        }
        assertThat(authorize().responseCode()).isEqualTo(ResponseCode.ISSUER_UNAVAILABLE);   // 3 attempts
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);   // 3 calls < minimum of 4

        // The 4th call fills the window with failures and opens the circuit, so its retries are cut short.
        assertThatThrownBy(this::authorize)
                .isInstanceOfSatisfying(AcquirerUnavailableException.class,
                        e -> assertThat(e.reason()).isEqualTo(Reason.CIRCUIT_OPEN));
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
        assertThat(acquirer.calls()).isEqualTo(4);

        assertThatThrownBy(() -> gateway.refund("auth_1", AMOUNT))
                .isInstanceOfSatisfying(AcquirerUnavailableException.class, e -> {
                    assertThat(e.reason()).isEqualTo(Reason.CIRCUIT_OPEN);
                    assertThat(e.retryAfter()).isEqualTo(OPEN_WAIT);
                });
        assertThat(acquirer.calls()).isEqualTo(4);   // never reached the acquirer
    }

    @Test
    void timeoutsCountAsFailuresForTheCircuit() {
        for (int i = 0; i < 4; i++) {
            acquirer.hang(Duration.ofSeconds(5));
            assertThatThrownBy(() -> gateway.voidAuthorization("auth_1"))
                    .isInstanceOf(AcquirerUnavailableException.class);
        }

        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);
    }

    @Test
    void everyOperationGoesThroughTheDelegate() {
        acquirer.answer(ResponseCode.APPROVED).answer(ResponseCode.APPROVED).answer(ResponseCode.APPROVED);

        assertThat(gateway.capture("auth_1", AMOUNT).approved()).isTrue();
        assertThat(gateway.voidAuthorization("auth_1").approved()).isTrue();
        assertThat(gateway.refund("auth_1", AMOUNT).approved()).isTrue();
        assertThat(acquirer.calls()).isEqualTo(3);
    }

    private AcquirerGateway.AcquirerResult authorize() {
        CardData card = CardData.of("4242424242424242", 12, 2031, "123", Clock.systemUTC());
        return gateway.authorize(UUID.randomUUID(), AMOUNT, card);
    }

    /** Plays back a queue of outcomes, one per call, and counts the calls. */
    private static final class ScriptedAcquirer implements AcquirerGateway {

        private final Deque<Supplier<AcquirerResult>> script = new ArrayDeque<>();
        private final AtomicInteger calls = new AtomicInteger();

        ScriptedAcquirer answer(ResponseCode code) {
            script.add(() -> new AcquirerResult(code, code.approved() ? "ref_" + calls.get() : null));
            return this;
        }

        ScriptedAcquirer fail(RuntimeException e) {
            script.add(() -> {
                throw e;
            });
            return this;
        }

        ScriptedAcquirer hang(Duration duration) {
            script.add(() -> {
                try {
                    Thread.sleep(duration);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return new AcquirerResult(ResponseCode.APPROVED, "late");
            });
            return this;
        }

        int calls() {
            return calls.get();
        }

        @Override
        public AcquirerResult authorize(UUID paymentId, Money amount, CardData card) {
            return play();
        }

        @Override
        public AcquirerResult capture(String acquirerReference, Money amount) {
            return play();
        }

        @Override
        public AcquirerResult voidAuthorization(String acquirerReference) {
            return play();
        }

        @Override
        public AcquirerResult refund(String acquirerReference, Money amount) {
            return play();
        }

        private AcquirerResult play() {
            return nextStep().get();
        }

        private synchronized Supplier<AcquirerResult> nextStep() {
            calls.incrementAndGet();
            Supplier<AcquirerResult> step = script.poll();
            if (step == null) {
                throw new IllegalStateException("No scripted answer left");
            }
            return step;
        }
    }
}
