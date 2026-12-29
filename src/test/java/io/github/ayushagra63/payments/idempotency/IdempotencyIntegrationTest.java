package io.github.ayushagra63.payments.idempotency;

import com.jayway.jsonpath.JsonPath;
import io.github.ayushagra63.payments.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class IdempotencyIntegrationTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    IdempotencyStore store;


    @LocalServerPort
    int port;

    @Test
    void retryWithSameKeyReplaysTheResponseAndChargesOnce() throws Exception {
        String key = newKey();
        String reference = "order-" + UUID.randomUUID();
        String body = paymentBody(reference, 4_200);

        String first = createPayment(key, body)
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist(IdempotencyFilter.REPLAYED_HEADER))
                .andReturn().getResponse().getContentAsString();

        String second = createPayment(key, body)
                .andExpect(status().isCreated())
                .andExpect(header().string(IdempotencyFilter.REPLAYED_HEADER, "true"))
                .andExpect(header().exists("Location"))
                .andReturn().getResponse().getContentAsString();

        assertThat(second).isEqualTo(first);
        assertThat(paymentsWithReference(reference)).isEqualTo(1);
    }

    @Test
    void sameKeyWithDifferentBodyIsRejected() throws Exception {
        String key = newKey();
        createPayment(key, paymentBody("order-a", 1_000)).andExpect(status().isCreated());

        createPayment(key, paymentBody("order-a", 9_999))
                .andExpect(status().isUnprocessableContent())
                .andExpect(header().string("Content-Type", "application/problem+json"))
                .andExpect(jsonPath("$.code").value("idempotency_key_reused"));
    }

    @Test
    void reformattedButEquivalentBodyIsStillAReplay() throws Exception {
        String key = newKey();
        createPayment(key, """
                {"amount":{"value":700,"currency":"USD"},"capture":false,"reference":"order-fmt",
                 "card":{"number":"4242424242424242","expMonth":12,"expYear":2031,"cvc":"123"}}""")
                .andExpect(status().isCreated());

        createPayment(key, """
                {
                  "reference": "order-fmt",
                  "card": {"cvc": "123", "expYear": 2031, "expMonth": 12, "number": "4242424242424242"},
                  "capture": false,
                  "amount": {"currency": "USD", "value": 700}
                }""")
                .andExpect(status().isCreated())
                .andExpect(header().string(IdempotencyFilter.REPLAYED_HEADER, "true"));
    }

    @Test
    void validationFailureDoesNotBurnTheKey() throws Exception {
        String key = newKey();
        createPayment(key, paymentBody("order-v", -1)).andExpect(status().isBadRequest());

        // Client fixes the body and retries with the same key: it must run, not replay the 400.
        createPayment(key, paymentBody("order-v", 100))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist(IdempotencyFilter.REPLAYED_HEADER));
    }

    @Test
    void retriedCaptureReplaysInsteadOfFailingWithConflict() throws Exception {
        String id = JsonPath.read(createPayment(newKey(), paymentBody("order-c", 2_000))
                .andReturn().getResponse().getContentAsString(), "$.id");
        String key = newKey();

        mvc.perform(post("/v1/payments/{id}/capture", id).header(IdempotencyFilter.HEADER, key))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CAPTURED"));

        // Without idempotency this would be 409 "cannot capture a CAPTURED payment" — confusing for a
        // client that only retried because its connection dropped.
        mvc.perform(post("/v1/payments/{id}/capture", id).header(IdempotencyFilter.HEADER, key))
                .andExpect(status().isOk())
                .andExpect(header().string(IdempotencyFilter.REPLAYED_HEADER, "true"));
    }

    @Test
    void keyReusedOnAnotherEndpointIsRejected() throws Exception {
        String key = newKey();
        String id = JsonPath.read(createPayment(key, paymentBody("order-e", 300))
                .andReturn().getResponse().getContentAsString(), "$.id");

        mvc.perform(post("/v1/payments/{id}/capture", id).header(IdempotencyFilter.HEADER, key))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("idempotency_key_reused"));
    }

    @Test
    void requestWhileFirstIsInFlightGetsConflictWithRetryAfter() throws Exception {
        String key = newKey();
        String body = paymentBody("order-inflight", 500);
        // Simulate an in-flight request by claiming the key directly.
        var claim = store.claim(TestcontainersConfiguration.MERCHANT_ID, key, "POST", "/v1/payments", RequestFingerprint.of("POST", "/v1/payments",
                body.getBytes()));
        assertThat(claim).isInstanceOf(IdempotencyStore.Acquired.class);

        createPayment(key, body)
                .andExpect(status().isConflict())
                .andExpect(header().string("Retry-After", "1"))
                .andExpect(jsonPath("$.code").value("idempotency_request_in_progress"));
    }

    @Test
    void crashedOwnersExpiredLeaseCanBeTakenOverByTheSameRequest() throws Exception {
        String key = newKey();
        String body = paymentBody("order-crash", 600);
        insertKey(key, "IN_PROGRESS", RequestFingerprint.of("POST", "/v1/payments", body.getBytes()),
                Instant.now().minus(1, ChronoUnit.MINUTES), Instant.now().plus(1, ChronoUnit.DAYS));

        createPayment(key, body)
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist(IdempotencyFilter.REPLAYED_HEADER));
    }

    @Test
    void expiredKeyIsTreatedAsNew() throws Exception {
        String key = newKey();
        insertKey(key, "COMPLETED", "stale-hash", null, Instant.now().minus(1, ChronoUnit.MINUTES));

        createPayment(key, paymentBody("order-expired", 800))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist(IdempotencyFilter.REPLAYED_HEADER));

        assertThat(store.deleteExpired()).isGreaterThanOrEqualTo(0);
    }

    @Test
    void malformedKeyIsRejected() throws Exception {
        createPayment("has spaces", paymentBody("order-bad", 100))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("invalid_idempotency_key"));
        createPayment("k".repeat(256), paymentBody("order-bad", 100))
                .andExpect(status().isBadRequest());
    }

    @Test
    void requestsWithoutAKeyAreNotDeduplicated() throws Exception {
        String reference = "order-nokey-" + UUID.randomUUID();
        String body = paymentBody(reference, 100);
        mvc.perform(post("/v1/payments").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated());
        mvc.perform(post("/v1/payments").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", not(org.hamcrest.Matchers.emptyString())));
        assertThat(paymentsWithReference(reference)).isEqualTo(2);
    }

    /** The headline guarantee: 50 simultaneous retries over real HTTP produce exactly one payment. */
    @Test
    void fiftyConcurrentRequestsWithOneKeyCreateExactlyOnePayment() throws Exception {
        String key = newKey();
        String reference = "order-race-" + UUID.randomUUID();
        String body = paymentBody(reference, 9_900);
        int n = 50;
        var http = HttpClient.newHttpClient();
        var start = new CountDownLatch(1);
        List<Future<HttpResponse<String>>> futures = new ArrayList<>();

        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < n; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/v1/payments"))
                            .header("Content-Type", "application/json")
                            .header("Authorization", "Bearer " + TestcontainersConfiguration.API_KEY)
                            .header(IdempotencyFilter.HEADER, key)
                            .POST(HttpRequest.BodyPublishers.ofString(body))
                            .build(), HttpResponse.BodyHandlers.ofString());
                }));
            }
            start.countDown();
        }

        List<HttpResponse<String>> responses = new ArrayList<>();
        for (var f : futures) {
            responses.add(f.get());
        }
        Map<Integer, Long> byStatus = responses.stream()
                .collect(Collectors.groupingBy(HttpResponse::statusCode, Collectors.counting()));

        assertThat(byStatus.keySet()).as("status distribution %s", byStatus).isSubsetOf(201, 409);          // success/replay, or "still in flight"
        assertThat(byStatus.get(201)).isNotNull();
        assertThat(responses.stream().filter(r -> r.statusCode() == 201)
                .map(r -> (String) JsonPath.read(r.body(), "$.id")).distinct().count())
                .as("every 201 carries the same payment").isEqualTo(1);
        assertThat(paymentsWithReference(reference)).isEqualTo(1);
    }

    // ---- helpers ------------------------------------------------------------------------------

    private ResultActions createPayment(String key, String body) throws Exception {
        return mvc.perform(post("/v1/payments").contentType(MediaType.APPLICATION_JSON)
                .header(IdempotencyFilter.HEADER, key).content(body));
    }

    private static String paymentBody(String reference, long amount) {
        return """
                {"amount":{"value":%d,"currency":"USD"},
                 "card":{"number":"4242424242424242","expMonth":12,"expYear":2031,"cvc":"123"},
                 "reference":"%s"}""".formatted(amount, reference);
    }

    private static String newKey() {
        return "key-" + UUID.randomUUID();
    }

    private int paymentsWithReference(String reference) {
        return jdbc.queryForObject("select count(*) from payments where merchant_reference = ?", Integer.class, reference);
    }

    private void insertKey(String key, String status, String hash, Instant lockedUntil, Instant expiresAt) {
        jdbc.update("""
                        insert into idempotency_keys (merchant_id, idempotency_key, request_method, request_path,
                            request_hash, status, lock_token, locked_until, response_status, created_at, expires_at)
                        values (?, ?, 'POST', '/v1/payments', ?, ?, ?, ?, 201, now() - interval '2 days', ?)""",
                TestcontainersConfiguration.MERCHANT_ID, key, hash, status, UUID.randomUUID(),
                lockedUntil == null ? null : java.sql.Timestamp.from(lockedUntil), java.sql.Timestamp.from(expiresAt));
    }
}
