package io.github.ayushagra63.payments.webhook;

import io.github.ayushagra63.payments.webhook.PublicOnlyDnsResolver.NonPublicAddressException;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The real delivery client, pointed at a receiver on this machine: it must refuse to connect. */
class WebhookSsrfTest {

    private final TestWebhookReceiver receiver = new TestWebhookReceiver();
    private CloseableHttpClient http;

    @AfterEach
    void close() throws Exception {
        receiver.close();
        if (http != null) {
            http.close();
        }
    }

    @Test
    void deliveryClientRefusesLoopbackByIpAndByName() {
        RestClient client = client(false);
        for (String url : new String[] {receiver.url("/ip"), receiver.url("/name").replace("127.0.0.1", "localhost")}) {
            assertThatThrownBy(() -> client.post().uri(url).body("{}").retrieve().toBodilessEntity())
                    .as(url).hasRootCauseInstanceOf(NonPublicAddressException.class);
        }
        assertThat(receiver.at("/ip")).isEmpty();
        assertThat(receiver.at("/name")).isEmpty();
    }

    @Test
    void localDevelopmentSwitchAllowsLoopback() {
        client(true).post().uri(receiver.url("/allowed")).body("{}").retrieve().toBodilessEntity();
        assertThat(receiver.at("/allowed")).hasSize(1);
    }

    private RestClient client(boolean allowPrivateNetworks) {
        var props = new WebhookProperties(null, Duration.ofSeconds(1), Duration.ofSeconds(2), 0, null, true,
                allowPrivateNetworks, null);
        var config = new WebhookConfig();
        http = config.webhookHttpClient(props, config.webhookDnsResolver());
        return config.webhookRestClient(http);
    }
}
