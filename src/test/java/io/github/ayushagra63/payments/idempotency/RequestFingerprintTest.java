package io.github.ayushagra63.payments.idempotency;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class RequestFingerprintTest {

    private static String fp(String method, String path, String body) {
        return RequestFingerprint.of(method, path, body.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void ignoresKeyOrderAndWhitespace() {
        String a = fp("POST", "/v1/payments", "{\"amount\":{\"value\":100,\"currency\":\"USD\"},\"capture\":true}");
        String b = fp("POST", "/v1/payments", """
                {
                  "capture": true,
                  "amount": { "currency": "USD", "value": 100 }
                }""");
        assertThat(a).isEqualTo(b).hasSize(64);
    }

    @Test
    void differentValuesPathsOrMethodsDiffer() {
        String base = fp("POST", "/v1/payments", "{\"value\":100}");
        assertThat(fp("POST", "/v1/payments", "{\"value\":101}")).isNotEqualTo(base);
        assertThat(fp("POST", "/v1/payments/x/capture", "{\"value\":100}")).isNotEqualTo(base);
        assertThat(fp("PUT", "/v1/payments", "{\"value\":100}")).isNotEqualTo(base);
    }

    @Test
    void arrayOrderMatters() {
        assertThat(fp("POST", "/p", "[1,2]")).isNotEqualTo(fp("POST", "/p", "[2,1]"));
    }

    @Test
    void emptyAndNonJsonBodiesAreHandled() {
        assertThat(RequestFingerprint.canonicalBody(new byte[0])).isEmpty();
        assertThat(RequestFingerprint.canonicalBody("not json{".getBytes(StandardCharsets.UTF_8))).isEqualTo("not json{");
    }

    @Test
    void onlyFinalOutcomesAreStored() {
        assertThat(IdempotencyFilter.isFinalOutcome(201)).isTrue();
        assertThat(IdempotencyFilter.isFinalOutcome(409)).isTrue();   // business conflict, e.g. capture after void
        assertThat(IdempotencyFilter.isFinalOutcome(422)).isTrue();
        assertThat(IdempotencyFilter.isFinalOutcome(400)).isFalse();  // validation: nothing happened
        assertThat(IdempotencyFilter.isFinalOutcome(429)).isFalse();
        assertThat(IdempotencyFilter.isFinalOutcome(500)).isFalse();
        assertThat(IdempotencyFilter.isFinalOutcome(502)).isFalse();
    }
}
