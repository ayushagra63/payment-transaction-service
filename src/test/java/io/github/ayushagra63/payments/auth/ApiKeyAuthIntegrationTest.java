package io.github.ayushagra63.payments.auth;

import com.jayway.jsonpath.JsonPath;
import io.github.ayushagra63.payments.TestcontainersConfiguration;
import io.github.ayushagra63.payments.common.Ids;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class ApiKeyAuthIntegrationTest {

    /** Removes the default test key that every MockMvc request carries. */
    private static final RequestPostProcessor NO_KEY = request -> {
        request.removeHeader(HttpHeaders.AUTHORIZATION);
        return request;
    };

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    ApiKeyStore store;

    @Autowired
    RateLimiterRegistry rateLimiters;

    // ---- authentication ----------------------------------------------------------------------

    @Test
    void requestWithoutAKeyIsRejectedWithBearerChallenge() throws Exception {
        expectUnauthenticated(mvc.perform(get("/v1/ledger/balances").with(NO_KEY)));
    }

    @Test
    void unknownMalformedAndOtherSchemeKeysAllGetTheSameAnswer() throws Exception {
        for (String header : new String[] {"Bearer " + ApiKeys.newKey(), "Bearer", "Basic c2tfeDp4",
                TestcontainersConfiguration.API_KEY /* right key, no "Bearer " */}) {
            expectUnauthenticated(mvc.perform(get("/v1/ledger/balances").header(HttpHeaders.AUTHORIZATION, header)));
        }
    }

    @Test
    void onlyTheApiIsProtected() throws Exception {
        mvc.perform(get("/actuator/health").with(NO_KEY)).andExpect(status().isOk());
    }

    @Test
    void filterErrorsHaveTheSameShapeAsHandlerErrors() throws Exception {
        String fromFilter = mvc.perform(get("/v1/ledger/balances").with(NO_KEY))
                .andExpect(status().isUnauthorized())
                .andReturn().getResponse().getContentAsString();
        String fromHandler = mvc.perform(delete("/v1/api-keys/{id}", UUID.randomUUID()))
                .andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString();

        Map<String, Object> filterBody = JsonPath.read(fromFilter, "$");
        Map<String, Object> handlerBody = JsonPath.read(fromHandler, "$");
        assertThat(filterBody.keySet())
                .containsExactlyInAnyOrder("type", "title", "status", "detail", "code")
                .containsExactlyInAnyOrderElementsOf(handlerBody.keySet());
    }

    @Test
    void createdKeyWorksAndOnlyItsHashIsStored() throws Exception {
        String merchant = newMerchant();
        String body = mvc.perform(as(post("/v1/api-keys"), keyFor(merchant)))
                .andExpect(status().isCreated())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.key").value(org.hamcrest.Matchers.startsWith("sk_")))
                .andReturn().getResponse().getContentAsString();
        String key = JsonPath.read(body, "$.key");
        UUID id = UUID.fromString(JsonPath.read(body, "$.id"));

        var row = jdbc.queryForMap("select merchant_id, key_hash from api_keys where id = ?", id);
        assertThat(row.get("merchant_id")).isEqualTo(merchant);
        assertThat((byte[]) row.get("key_hash")).isEqualTo(ApiKeys.hash(key));
        assertThat(jdbc.queryForObject("select count(*) from api_keys where cast(key_hash as text) like ?",
                Integer.class, "%" + key + "%")).isZero();

        mvc.perform(as(get("/v1/ledger/balances"), key)).andExpect(status().isOk());
    }

    @Test
    void revokedKeyStopsWorkingOnTheNextRequest() throws Exception {
        String merchant = newMerchant();
        String admin = keyFor(merchant);
        String body = mvc.perform(as(post("/v1/api-keys"), admin)).andReturn().getResponse().getContentAsString();
        String key = JsonPath.read(body, "$.key");
        String id = JsonPath.read(body, "$.id");
        mvc.perform(as(get("/v1/ledger/balances"), key)).andExpect(status().isOk());

        mvc.perform(as(delete("/v1/api-keys/{id}", id), admin)).andExpect(status().isNoContent());

        expectUnauthenticated(mvc.perform(as(get("/v1/ledger/balances"), key)));
        mvc.perform(as(delete("/v1/api-keys/{id}", id), admin))     // already revoked
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("api_key_not_found"));
    }

    @Test
    void merchantsCannotSeeOrRevokeEachOthersResources() throws Exception {
        String alice = newMerchant();
        String bob = newMerchant();
        String aliceKey = keyFor(alice);
        String bobKey = keyFor(bob);
        String aliceKeyId = JsonPath.read(mvc.perform(as(post("/v1/api-keys"), aliceKey))
                .andReturn().getResponse().getContentAsString(), "$.id");
        String paymentId = JsonPath.read(mvc.perform(as(post("/v1/payments"), aliceKey)
                        .contentType(MediaType.APPLICATION_JSON).content(paymentBody()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");

        mvc.perform(as(get("/v1/payments/{id}", paymentId), aliceKey)).andExpect(status().isOk());
        mvc.perform(as(get("/v1/payments/{id}", paymentId), bobKey)).andExpect(status().isNotFound());
        mvc.perform(as(delete("/v1/api-keys/{id}", aliceKeyId), bobKey)).andExpect(status().isNotFound());
        mvc.perform(as(get("/v1/ledger/balances"), aliceKey)).andExpect(status().isOk());
    }

    // ---- interplay with idempotency ----------------------------------------------------------

    @Test
    void a401DoesNotBurnTheIdempotencyKey() throws Exception {
        String merchant = newMerchant();
        String idemKey = UUID.randomUUID().toString();
        expectUnauthenticated(mvc.perform(as(post("/v1/payments"), ApiKeys.newKey())
                .header("Idempotency-Key", idemKey).contentType(MediaType.APPLICATION_JSON).content(paymentBody())));

        mvc.perform(as(post("/v1/payments"), keyFor(merchant))
                        .header("Idempotency-Key", idemKey).contentType(MediaType.APPLICATION_JSON).content(paymentBody()))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Idempotent-Replayed"));
    }

    @Test
    void responsesCarryingASecretAreNeverStoredForReplay() throws Exception {
        String merchant = newMerchant();
        String key = keyFor(merchant);
        String idemKey = UUID.randomUUID().toString();

        String first = mvc.perform(as(post("/v1/api-keys"), key).header("Idempotency-Key", idemKey))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String second = mvc.perform(as(post("/v1/api-keys"), key).header("Idempotency-Key", idemKey))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist("Idempotent-Replayed"))
                .andReturn().getResponse().getContentAsString();

        assertThat((String) JsonPath.read(second, "$.key")).isNotEqualTo(JsonPath.read(first, "$.key"));
        assertThat(jdbc.queryForObject("select count(*) from idempotency_keys where merchant_id = ?",
                Integer.class, merchant)).isZero();
    }

    // ---- rate limiting -----------------------------------------------------------------------

    @Test
    void merchantOverTheLimitGets429WithRetryAfterWhileOthersAreUnaffected() throws Exception {
        String busy = newMerchant();
        String busyKey = keyFor(busy);
        String calmKey = keyFor(newMerchant());
        rateLimiters.rateLimiter("merchant:" + busy, RateLimiterConfig.custom()
                .limitForPeriod(2).limitRefreshPeriod(Duration.ofMinutes(1)).timeoutDuration(Duration.ZERO).build());

        mvc.perform(as(get("/v1/ledger/balances"), busyKey)).andExpect(status().isOk());
        mvc.perform(as(get("/v1/ledger/balances"), busyKey)).andExpect(status().isOk());
        String idemKey = UUID.randomUUID().toString();
        mvc.perform(as(post("/v1/payments"), busyKey).header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON).content(paymentBody()))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string(HttpHeaders.RETRY_AFTER, "60"))
                .andExpect(jsonPath("$.code").value("rate_limited"));

        // Throttled before idempotency ran: nothing was stored, so the retry later is a fresh request.
        assertThat(jdbc.queryForObject("select count(*) from idempotency_keys where merchant_id = ?",
                Integer.class, busy)).isZero();
        mvc.perform(as(get("/v1/ledger/balances"), calmKey)).andExpect(status().isOk());
    }

    @Test
    void unauthenticatedRequestsDoNotCreateLimiters() throws Exception {
        long before = rateLimiters.getAllRateLimiters().size();
        for (int i = 0; i < 5; i++) {
            mvc.perform(as(get("/v1/ledger/balances"), ApiKeys.newKey())).andExpect(status().isUnauthorized());
        }
        assertThat(rateLimiters.getAllRateLimiters()).hasSize((int) before);
    }

    // ---- helpers -----------------------------------------------------------------------------

    private void expectUnauthenticated(ResultActions result) throws Exception {
        result.andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"payments\""))
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "application/problem+json"))
                .andExpect(jsonPath("$.code").value("unauthenticated"));
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, String key) {
        return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + key);
    }

    private String keyFor(String merchant) {
        String key = ApiKeys.newKey();
        store.insert(Ids.newId(), merchant, ApiKeys.hash(key), Instant.now());
        return key;
    }

    private static String newMerchant() {
        return "mch_auth_" + UUID.randomUUID().toString().substring(0, 8);
    }

    private static String paymentBody() {
        return """
                {"amount":{"value":1000,"currency":"USD"},
                 "card":{"number":"4242424242424242","expMonth":12,"expYear":2031,"cvc":"123"},
                 "capture":false,
                 "reference":"order-auth"}""";
    }
}
