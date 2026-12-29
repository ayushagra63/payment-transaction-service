package io.github.ayushagra63.payments.auth;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class ApiKeysTest {

    @Test
    void keysAreRandom256BitTokensWithAPrefix() {
        Set<String> keys = new HashSet<>();
        for (int i = 0; i < 1_000; i++) {
            String key = ApiKeys.newKey();
            assertThat(key).startsWith("sk_").hasSize(3 + 43).matches("sk_[A-Za-z0-9_-]{43}");
            keys.add(key);
        }
        assertThat(keys).hasSize(1_000);
    }

    @Test
    void hashIsSha256AndDeterministic() {
        assertThat(ApiKeys.hash("sk_abc")).hasSize(32).isEqualTo(ApiKeys.hash("sk_abc"));
        assertThat(ApiKeys.hash("sk_abc")).isNotEqualTo(ApiKeys.hash("sk_abd"));
    }

    @Test
    void bearerTokenIsReadCaseInsensitivelyAndTrimmed() {
        assertThat(ApiKeyAuthFilter.bearerToken("Bearer sk_x")).contains("sk_x");
        assertThat(ApiKeyAuthFilter.bearerToken("bearer   sk_x  ")).contains("sk_x");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "Bearer", "Bearer ", "Bearer    ", "Basic c2tfeDp4", "sk_x", "Bearersk_x"})
    void anythingButABearerTokenIsNoToken(String header) {
        assertThat(ApiKeyAuthFilter.bearerToken(header)).isEmpty();
    }

    @Test
    void oversizedTokensAreRefusedBeforeHashing() {
        assertThat(ApiKeyAuthFilter.bearerToken("Bearer " + "a".repeat(ApiKeys.MAX_LENGTH))).isPresent();
        assertThat(ApiKeyAuthFilter.bearerToken("Bearer " + "a".repeat(ApiKeys.MAX_LENGTH + 1))).isEmpty();
    }
}
