package io.github.ayushagra63.payments.webhook;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebhookSignerTest {

    private static final Duration TOLERANCE = Duration.ofMinutes(5);

    // Reference vector published with the Standard Webhooks specification: proves we interoperate with
    // other implementations, not just with ourselves.
    private static final String REF_SECRET = "whsec_MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw";
    private static final String REF_ID = "msg_p5jXN8AQM9LWM0D4loKWxJek";
    private static final long REF_TS = 1614265330;
    private static final String REF_BODY = "{\"test\": 2432232314}";
    private static final String REF_SIGNATURE = "v1,g0hM9SsE+OTPJTGt/tmIKtSyZlE3uFJELVlNIOLJ1OE=";
    private static final Instant REF_NOW = Instant.ofEpochSecond(REF_TS);

    @Test
    void matchesTheStandardWebhooksReferenceVector() {
        assertThat(WebhookSigner.sign(REF_SECRET, REF_ID, REF_TS, REF_BODY)).isEqualTo(REF_SIGNATURE);
        assertThat(verify(REF_BODY, REF_SIGNATURE, REF_NOW)).isTrue();
    }

    @Test
    void rejectsATamperedBodyOrTheWrongSecret() {
        assertThat(verify("{\"test\": 2432232315}", REF_SIGNATURE, REF_NOW)).isFalse();
        String otherSecret = WebhookSigner.newSecret();
        assertThat(WebhookSigner.verify(otherSecret, REF_ID, Long.toString(REF_TS), REF_BODY, REF_SIGNATURE,
                REF_NOW, TOLERANCE)).isFalse();
    }

    @Test
    void rejectsTimestampsOutsideTheToleranceInEitherDirection() {
        assertThat(verify(REF_BODY, REF_SIGNATURE, REF_NOW.plus(Duration.ofMinutes(5)))).isTrue();
        assertThat(verify(REF_BODY, REF_SIGNATURE, REF_NOW.plus(Duration.ofMinutes(5).plusSeconds(1)))).isFalse();
        assertThat(verify(REF_BODY, REF_SIGNATURE, REF_NOW.minus(Duration.ofMinutes(6)))).isFalse();
    }

    @Test
    void rejectsMalformedHeaders() {
        assertThat(WebhookSigner.verify(REF_SECRET, REF_ID, "not-a-number", REF_BODY, REF_SIGNATURE, REF_NOW,
                TOLERANCE)).isFalse();
        assertThat(WebhookSigner.verify(REF_SECRET, REF_ID, null, REF_BODY, REF_SIGNATURE, REF_NOW,
                TOLERANCE)).isFalse();
        assertThat(verify(REF_BODY, null, REF_NOW)).isFalse();
        assertThat(verify(REF_BODY, "v1,***not-base64***", REF_NOW)).isFalse();
        assertThat(verify(REF_BODY, "v2," + REF_SIGNATURE.substring(3), REF_NOW)).isFalse();   // unknown version
    }

    @Test
    void acceptsAnyOneOfSeveralSignaturesDuringSecretRotation() {
        String old = WebhookSigner.sign(WebhookSigner.newSecret(), REF_ID, REF_TS, REF_BODY);
        assertThat(verify(REF_BODY, old + " " + REF_SIGNATURE, REF_NOW)).isTrue();
    }

    @Test
    void newSecretsAreRandom256BitKeys() {
        String a = WebhookSigner.newSecret();
        assertThat(a).startsWith("whsec_");
        assertThat(Base64.getDecoder().decode(a.substring(6))).hasSize(32);
        assertThat(WebhookSigner.newSecret()).isNotEqualTo(a);
    }

    @Test
    void refusesASecretWithoutThePrefix() {
        assertThatThrownBy(() -> WebhookSigner.sign("MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw", REF_ID, REF_TS, REF_BODY))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static boolean verify(String body, String signature, Instant now) {
        return WebhookSigner.verify(REF_SECRET, REF_ID, Long.toString(REF_TS), body, signature, now, TOLERANCE);
    }
}
