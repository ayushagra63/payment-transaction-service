package io.github.ayushagra63.payments.payment.api;

import com.jayway.jsonpath.JsonPath;
import io.github.ayushagra63.payments.TestcontainersConfiguration;
import io.github.ayushagra63.payments.common.Money;
import io.github.ayushagra63.payments.payment.PaymentService;
import io.github.ayushagra63.payments.payment.domain.PaymentRuleException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class PaymentApiIntegrationTest {

    private static final String APPROVE = "4242424242424242";

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    PaymentService service;

    @Autowired
    CurrentMerchant merchant;

    // ---- happy paths -------------------------------------------------------------------------

    @Test
    void authorizeCapturePartialRefundThenFullRefund() throws Exception {
        String id = createPayment(APPROVE, 10_000, false)
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.status").value("AUTHORIZED"))
                .andExpect(jsonPath("$.authorized.value").value(10_000))
                .andExpect(jsonPath("$.card.last4").value("4242"))
                .andExpect(jsonPath("$.card.brand").value("VISA"))
                .andReturn().getResponse().getContentAsString().transform(this::id);

        mvc.perform(post("/v1/payments/{id}/capture", id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":{\"value\":8000,\"currency\":\"USD\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CAPTURED"))
                .andExpect(jsonPath("$.captured.value").value(8_000));

        mvc.perform(post("/v1/payments/{id}/refunds", id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":{\"value\":3000,\"currency\":\"USD\"},\"reason\":\"damaged item\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentStatus").value("PARTIALLY_REFUNDED"));

        mvc.perform(post("/v1/payments/{id}/refunds", id))   // no body = refund the remainder
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.amount.value").value(5_000))
                .andExpect(jsonPath("$.paymentStatus").value("REFUNDED"));

        mvc.perform(get("/v1/payments/{id}", id))
                .andExpect(jsonPath("$.refunded.value").value(8_000));

        mvc.perform(get("/v1/payments/{id}/refunds", id))
                .andExpect(jsonPath("$.length()").value(2));

        mvc.perform(get("/v1/payments/{id}/events", id))
                .andExpect(jsonPath("$[*].type").value(contains(
                        "AUTHORIZATION_REQUESTED", "AUTHORIZED", "CAPTURED", "REFUNDED", "REFUNDED")));
    }

    @Test
    void autoCaptureAuthorizesAndCapturesInOneCall() throws Exception {
        createPayment(APPROVE, 2_500, true)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("CAPTURED"))
                .andExpect(jsonPath("$.captured.value").value(2_500));
    }

    @Test
    void voidReleasesAnAuthorization() throws Exception {
        String id = idOf(createPayment(APPROVE, 1_000, false));
        mvc.perform(post("/v1/payments/{id}/void", id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("VOIDED"));
    }

    // ---- issuer outcomes ----------------------------------------------------------------------

    @Test
    void hardDeclineIsRecordedWithIsoResponseCode() throws Exception {
        createPayment("4000000000009995", 1_000, false)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DECLINED"))
                .andExpect(jsonPath("$.declineCode").value("51"))
                .andExpect(jsonPath("$.declineReason").value("Insufficient funds"))
                .andExpect(jsonPath("$.authorized.value").value(0));
    }

    @Test
    void issuerUnavailableIsASoftFailureNotADecline() throws Exception {
        createPayment("4000000000000119", 1_000, false)
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.declineCode").value("91"));
    }

    // ---- rule violations ----------------------------------------------------------------------

    @Test
    void captureAfterVoidIsAConflict() throws Exception {
        String id = idOf(createPayment(APPROVE, 1_000, false));
        mvc.perform(post("/v1/payments/{id}/void", id)).andExpect(status().isOk());

        mvc.perform(post("/v1/payments/{id}/capture", id))
                .andExpect(status().isConflict())
                .andExpect(header().string("Content-Type", "application/problem+json"))
                .andExpect(jsonPath("$.code").value("invalid_payment_state"))
                .andExpect(jsonPath("$.type").value("urn:problem-type:invalid-payment-state"));
    }

    @Test
    void overCaptureAndOverRefundAreUnprocessable() throws Exception {
        String id = idOf(createPayment(APPROVE, 1_000, false));
        mvc.perform(post("/v1/payments/{id}/capture", id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":{\"value\":1001,\"currency\":\"USD\"}}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("amount_not_allowed"));

        mvc.perform(post("/v1/payments/{id}/capture", id)).andExpect(status().isOk());
        mvc.perform(post("/v1/payments/{id}/refunds", id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":{\"value\":1001,\"currency\":\"USD\"}}"))
                .andExpect(status().isUnprocessableContent());
    }

    @Test
    void captureInWrongCurrencyIsRejected() throws Exception {
        String id = idOf(createPayment(APPROVE, 1_000, false));
        mvc.perform(post("/v1/payments/{id}/capture", id).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\":{\"value\":500,\"currency\":\"EUR\"}}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("currency_mismatch"));
    }

    // ---- input validation ---------------------------------------------------------------------

    @Test
    void invalidFieldsAreAllReportedTogether() throws Exception {
        mvc.perform(post("/v1/payments").contentType(MediaType.APPLICATION_JSON).content("""
                        {"amount":{"value":-5,"currency":"usd"},
                         "card":{"number":"4242424242424242","expMonth":13,"expYear":2030,"cvc":"1"}}"""))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("validation_failed"))
                .andExpect(jsonPath("$.errors['amount.value']").exists())
                .andExpect(jsonPath("$.errors['amount.currency']").exists())
                .andExpect(jsonPath("$.errors['card.expMonth']").exists())
                .andExpect(jsonPath("$.errors['card.cvc']").exists());
    }

    @Test
    void luhnFailureIsAnInvalidCard() throws Exception {
        createPayment("4242424242424241", 1_000, false)
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid_card"));
    }

    @Test
    void unknownCurrencyIsABadRequest() throws Exception {
        mvc.perform(post("/v1/payments").contentType(MediaType.APPLICATION_JSON)
                        .content(body(APPROVE, 100, false).replace("\"USD\"", "\"XYZ\"")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Unknown ISO 4217 currency: XYZ"));
    }

    @Test
    void unknownPaymentIsNotFoundAndMalformedIdIsBadRequest() throws Exception {
        mvc.perform(get("/v1/payments/{id}", UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("payment_not_found"));
        mvc.perform(get("/v1/payments/not-a-uuid")).andExpect(status().isBadRequest());
    }

    // ---- PCI and concurrency guarantees -------------------------------------------------------

    @Test
    void fullCardNumberAndCvcAreNeverPersisted() throws Exception {
        String pan = "5555555555554444";
        String id = idOf(createPayment(pan, 777, true));

        for (String table : List.of("payments", "payment_events", "refunds")) {
            Integer hits = jdbc.queryForObject(
                    "select count(*) from " + table + " t where row_to_json(t)::text like ?",
                    Integer.class, "%" + pan + "%");
            assertThat(hits).as("PAN found in table %s", table).isZero();
        }
        String row = jdbc.queryForObject("select row_to_json(p)::text from payments p where id = ?::uuid",
                String.class, id);
        assertThat(row).contains("\"card_last4\":\"4444\"").doesNotContain("\"cvc\"");
    }

    @Test
    void concurrentFullRefundsRefundExactlyOnce() throws Exception {
        String id = idOf(createPayment(APPROVE, 5_000, true));
        UUID paymentId = UUID.fromString(id);
        int threads = 8;
        var ready = new CountDownLatch(threads);
        var go = new CountDownLatch(1);

        List<Future<Boolean>> results = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < threads; i++) {
                Callable<Boolean> attempt = () -> {
                    ready.countDown();
                    go.await();
                    try {
                        service.refund(merchant.id(), paymentId, Money.of(5_000, "USD"), "race");
                        return true;
                    } catch (PaymentRuleException e) {
                        return false;
                    }
                };
                results.add(pool.submit(attempt));
            }
            ready.await();
            go.countDown();
        }

        long succeeded = results.stream().filter(this::await).count();
        assertThat(succeeded).isEqualTo(1);
        assertThat(jdbc.queryForObject("select refunded_minor from payments where id = ?::uuid", Long.class, id))
                .isEqualTo(5_000L);
        assertThat(jdbc.queryForObject("select count(*) from refunds where payment_id = ?::uuid", Integer.class, id))
                .isEqualTo(1);
    }

    // ---- helpers ------------------------------------------------------------------------------

    private ResultActions createPayment(String cardNumber, long amount, boolean capture) throws Exception {
        return mvc.perform(post("/v1/payments").contentType(MediaType.APPLICATION_JSON)
                .content(body(cardNumber, amount, capture)));
    }

    private static String body(String cardNumber, long amount, boolean capture) {
        return """
                {"amount":{"value":%d,"currency":"USD"},
                 "card":{"number":"%s","expMonth":12,"expYear":2031,"cvc":"123"},
                 "capture":%s,
                 "reference":"order-%s"}""".formatted(amount, cardNumber, capture, UUID.randomUUID());
    }

    private String idOf(ResultActions result) throws Exception {
        return id(result.andReturn().getResponse().getContentAsString());
    }

    private String id(String json) {
        return JsonPath.read(json, "$.id");
    }

    private boolean await(Future<Boolean> f) {
        try {
            return f.get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
