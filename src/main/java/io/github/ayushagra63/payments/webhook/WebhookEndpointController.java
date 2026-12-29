package io.github.ayushagra63.payments.webhook;

import io.github.ayushagra63.payments.common.Ids;
import io.github.ayushagra63.payments.payment.api.CurrentMerchant;
import io.github.ayushagra63.payments.webhook.WebhookStore.Endpoint;
import jakarta.validation.Valid;
import org.apache.hc.client5.http.DnsResolver;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping("/v1/webhook-endpoints")
public class WebhookEndpointController {

    public record CreateEndpointRequest(@NotBlank @Size(max = 2048) String url) {
    }

    /** The only time the secret is ever returned: the merchant must store it now. */
    public record EndpointCreatedResponse(UUID id, String url, String secret, Instant createdAt) {
    }

    private final WebhookStore store;
    private final CurrentMerchant merchant;
    private final WebhookProperties props;
    private final PublicOnlyDnsResolver publicOnly;
    private final Clock clock;

    public WebhookEndpointController(WebhookStore store, CurrentMerchant merchant, WebhookProperties props,
                                     PublicOnlyDnsResolver publicOnly, Clock clock) {
        this.store = store;
        this.merchant = merchant;
        this.props = props;
        this.publicOnly = publicOnly;
        this.clock = clock;
    }

    /** Registers an endpoint that will receive every payment event of the current merchant. */
    @PostMapping
    public ResponseEntity<EndpointCreatedResponse> create(@Valid @RequestBody CreateEndpointRequest request) {
        String url = validatedUrl(request.url(), props.allowInsecureUrls());
        if (!props.allowPrivateNetworks()) {
            requirePublicHost(URI.create(url).getHost(), publicOnly);
        }
        var endpoint = new Endpoint(Ids.newId(), merchant.id(), url, WebhookSigner.newSecret(), clock.instant());
        store.insert(endpoint);
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())   // the body contains a secret
                .body(new EndpointCreatedResponse(endpoint.id(), endpoint.url(), endpoint.secret(),
                        endpoint.createdAt()));
    }

    /**
     * Early, friendly rejection of URLs that point into a private network. Delivery checks again on every
     * connection ({@link PublicOnlyDnsResolver}), because DNS can change after registration.
     */
    static void requirePublicHost(String host, DnsResolver resolver) {
        try {
            resolver.resolve(host);
        } catch (PublicOnlyDnsResolver.NonPublicAddressException e) {
            throw new IllegalArgumentException("url must point to a public internet address");
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("url host does not resolve");
        }
    }

    /** Throws IllegalArgumentException (mapped to 400 invalid_request) for anything but a plain HTTPS URL. */
    static String validatedUrl(String raw, boolean allowInsecure) {
        URI uri;
        try {
            uri = new URI(raw.trim());
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("url is not a valid URL");
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("https") && !(allowInsecure && scheme.equals("http"))) {
            throw new IllegalArgumentException("url must use https");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("url must include a host name");
        }
        if (uri.getRawUserInfo() != null) {
            throw new IllegalArgumentException("url must not contain credentials");
        }
        if (uri.getRawFragment() != null) {
            throw new IllegalArgumentException("url must not contain a fragment");
        }
        return uri.toString();
    }
}
