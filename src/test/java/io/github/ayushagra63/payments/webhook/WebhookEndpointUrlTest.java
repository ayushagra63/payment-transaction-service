package io.github.ayushagra63.payments.webhook;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static io.github.ayushagra63.payments.webhook.WebhookEndpointController.validatedUrl;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WebhookEndpointUrlTest {

    @ParameterizedTest
    @ValueSource(strings = {"https://shop.example/hooks", "https://shop.example:8443/a/b?x=1", " https://shop.example "})
    void acceptsHttpsUrls(String url) {
        assertThat(validatedUrl(url, false)).isEqualTo(url.trim());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "http://shop.example/hooks",          // plain http in production
            "ftp://shop.example/hooks",
            "shop.example/hooks",                 // no scheme
            "https:///hooks",                     // no host
            "https://user:pass@shop.example/x",   // embedded credentials
            "https://shop.example/x#frag",
            "https://shop example/x"})            // not a URL
    void rejectsAnythingElse(String url) {
        assertThatThrownBy(() -> validatedUrl(url, false)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:9000/hooks", "http://127.0.0.1/x"})
    void allowsHttpOnlyWhenExplicitlyEnabled(String url) {
        assertThat(validatedUrl(url, true)).isEqualTo(url);
        assertThatThrownBy(() -> validatedUrl(url, false)).isInstanceOf(IllegalArgumentException.class);
    }
}
