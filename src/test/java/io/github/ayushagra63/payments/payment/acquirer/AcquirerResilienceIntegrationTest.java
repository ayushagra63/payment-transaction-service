package io.github.ayushagra63.payments.payment.acquirer;

import com.jayway.jsonpath.JsonPath;
import io.github.ayushagra63.payments.TestcontainersConfiguration;
import io.github.ayushagra63.payments.ledger.Ledger;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.retry.Retry;
import io.github.resilience4j.retry.RetryRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The resilience wiring as the application really runs it: YAML numbers, Java decline-code rules, HTTP mapping.
 * The circuit breaker is shared application state, so every test starts and ends with it reset.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AcquirerResilienceIntegrationTest {

    private static final String APPROVE = "4242424242424242";
    private static final String DO_NOT_HONOR = "4000000000000002";
    private static final String ISSUER_UNAVAILABLE = "4000000000000119";

    @Autowired
    MockMvc mvc;

    @Autowired
    AcquirerGateway acquirer;

    @Autowired
    Ledger ledger;

    @Autowired
    CircuitBreakerRegistry circuitBreakers;

    @Autowired
    RetryRegistry retries;

    CircuitBreaker breaker;
    Retry retry;

    @BeforeEach
    void resetBreaker() {
        breaker = circuitBreakers.circuitBreaker(ResilientAcquirerGateway.NAME);
        retry = retries.retry(ResilientAcquirerGateway.NAME);
        breaker.reset();
    }

    @AfterEach
    void closeBreaker() {
        breaker.reset();
    }

    @Test
    void applicationUsesTheResilientGatewayWithConfiguredNumbers() {
        assertThat(acquirer).isInstanceOf(ResilientAcquirerGateway.class);
        assertThat(breaker.getCircuitBreakerConfig().getSlidingWindowSize()).isEqualTo(20);
        assertThat(breaker.getCircuitBreakerConfig().getMinimumNumberOfCalls()).isEqualTo(10);
        assertThat(breaker.getCircuitBreakerConfig().getWaitIntervalFunctionInOpenState().apply(1))
                .isEqualTo(Duration.ofSeconds(10).toMillis());
        assertThat(retry.getRetryConfig().getMaxAttempts()).isEqualTo(3);
    }

    @Test
    void softFailureIsRetriedBeforeThePaymentIsMarkedFailed() throws Exception {
        long before = retry.getMetrics().getNumberOfFailedCallsWithRetryAttempt();

        createPayment(ISSUER_UNAVAILABLE, false)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.declineCode").value("91"));

        assertThat(retry.getMetrics().getNumberOfFailedCallsWithRetryAttempt()).isEqualTo(before + 1);
        assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isEqualTo(3);   // every attempt is counted
    }

    @Test
    void manyHardDeclinesDoNotOpenTheCircuit() throws Exception {
        for (int i = 0; i < 15; i++) {
            createPayment(DO_NOT_HONOR, false).andExpect(jsonPath("$.status").value("DECLINED"));
        }

        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isZero();
        assertThat(breaker.getMetrics().getNumberOfSuccessfulCalls()).isEqualTo(15);
    }

    @Test
    void openCircuitFailsAnAuthorizationFastWithoutCallingTheAcquirer() throws Exception {
        breaker.transitionToOpenState();

        createPayment(APPROVE, false)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.declineCode").value("91"));

        assertThat(breaker.getMetrics().getNumberOfNotPermittedCalls()).isEqualTo(1);
    }

    @Test
    void openCircuitTurnsACaptureInto503AndTheSameIdempotencyKeyWorksOnceItCloses() throws Exception {
        String id = idOf(createPayment(APPROVE, false));
        String key = "capture-" + UUID.randomUUID();
        breaker.transitionToOpenState();

        capture(id, key)
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "10"))
                .andExpect(jsonPath("$.code").value("acquirer_unavailable"))
                .andExpect(jsonPath("$.reason").value("circuit_open"));
        mvc.perform(get("/v1/payments/{id}", id)).andExpect(jsonPath("$.status").value("AUTHORIZED"));
        assertThat(ledger.entriesFor(UUID.fromString(id))).isEmpty();

        breaker.transitionToClosedState();
        capture(id, key)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CAPTURED"));
        assertThat(ledger.entriesFor(UUID.fromString(id))).hasSize(1);
    }

    private ResultActions createPayment(String cardNumber, boolean capture) throws Exception {
        return mvc.perform(post("/v1/payments").contentType(MediaType.APPLICATION_JSON).content("""
                {"amount":{"value":1500,"currency":"USD"},
                 "card":{"number":"%s","expMonth":12,"expYear":2031,"cvc":"123"},
                 "capture":%s}""".formatted(cardNumber, capture)));
    }

    private ResultActions capture(String id, String idempotencyKey) throws Exception {
        return mvc.perform(post("/v1/payments/{id}/capture", id).header("Idempotency-Key", idempotencyKey));
    }

    private String idOf(ResultActions result) throws Exception {
        return JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.id");
    }
}
