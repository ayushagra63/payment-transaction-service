package io.github.ayushagra63.payments.auth;

import io.github.ayushagra63.payments.common.Ids;
import io.github.ayushagra63.payments.payment.api.CurrentMerchant;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Key rotation without downtime: create a new key, deploy it, then revoke the old one. Revocation takes
 * effect on the next request — keys are looked up on every call, never cached.
 */
@RestController
@RequestMapping("/v1/api-keys")
public class ApiKeyController {

    /** The only time the key is ever returned: the merchant must store it now. */
    public record ApiKeyCreatedResponse(UUID id, String key, Instant createdAt) {
    }

    public static class ApiKeyNotFoundException extends RuntimeException {
        public ApiKeyNotFoundException(UUID id) {
            super("API key " + id + " not found");
        }
    }

    private final ApiKeyStore store;
    private final CurrentMerchant merchant;
    private final Clock clock;

    public ApiKeyController(ApiKeyStore store, CurrentMerchant merchant, Clock clock) {
        this.store = store;
        this.merchant = merchant;
        this.clock = clock;
    }

    @PostMapping
    public ResponseEntity<ApiKeyCreatedResponse> create() {
        String key = ApiKeys.newKey();
        var response = new ApiKeyCreatedResponse(Ids.newId(), key, clock.instant());
        store.insert(response.id(), merchant.id(), ApiKeys.hash(key), response.createdAt());
        return ResponseEntity.status(HttpStatus.CREATED)
                .cacheControl(CacheControl.noStore())   // the body contains a secret
                .body(response);
    }

    /** 404 for a key of another merchant too, so ids of other merchants' keys cannot be probed. */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> revoke(@PathVariable UUID id) {
        if (!store.revoke(merchant.id(), id, clock.instant())) {
            throw new ApiKeyNotFoundException(id);
        }
        return ResponseEntity.noContent().build();
    }
}
