package io.github.ayushagra63.payments.common;

import io.github.ayushagra63.payments.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecretCipherTest {

    private final SecretCipher cipher = new SecretCipher(TestcontainersConfiguration.ENCRYPTION_KEY);

    @Test
    void roundTripsAndUsesAFreshNonceEveryTime() {
        String a = cipher.encrypt("whsec_secret", "row-1");
        String b = cipher.encrypt("whsec_secret", "row-1");
        assertThat(a).startsWith("v1:").isNotEqualTo(b).doesNotContain("whsec_secret");
        assertThat(cipher.decrypt(a, "row-1")).isEqualTo("whsec_secret");
        assertThat(cipher.decrypt(b, "row-1")).isEqualTo("whsec_secret");
    }

    @Test
    void ciphertextCopiedToAnotherContextDoesNotDecrypt() {
        String sealed = cipher.encrypt("whsec_secret", "row-1");
        assertThatThrownBy(() -> cipher.decrypt(sealed, "row-2"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("failed authentication");
    }

    @Test
    void tamperedCiphertextIsRejected() {
        byte[] raw = Base64.getDecoder().decode(cipher.encrypt("whsec_secret", "row-1").substring(3));
        raw[raw.length - 1] ^= 1;
        String tampered = "v1:" + Base64.getEncoder().encodeToString(raw);
        assertThatThrownBy(() -> cipher.decrypt(tampered, "row-1")).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anotherKeyCannotDecrypt() {
        var other = new SecretCipher(Base64.getEncoder().encodeToString(new byte[32]));
        String sealed = cipher.encrypt("whsec_secret", "row-1");
        assertThatThrownBy(() -> other.decrypt(sealed, "row-1")).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"v2:AAAA", "plaintext", "v1:", "v1:AAAA", "v1:not base64!"})
    void garbageIsRejectedNotReturned(String stored) {
        assertThatThrownBy(() -> cipher.decrypt(stored, "row-1")).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "not-base64!", "c2hvcnQ=" /* "short": 5 bytes */,
            "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA" /* 39 bytes */})
    void refusesToStartWithoutAValid256BitKey(String key) {
        assertThatThrownBy(() -> new SecretCipher(key))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("PAYMENTS_ENCRYPTION_KEY");
    }

    @Test
    void neverPrintsTheKey() {
        assertThat(cipher.toString()).doesNotContain(TestcontainersConfiguration.ENCRYPTION_KEY);
    }
}
