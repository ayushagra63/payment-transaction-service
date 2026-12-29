package io.github.ayushagra63.payments.auth;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param bootstrapMerchantId merchant that owns {@code bootstrapApiKey}
 * @param bootstrapApiKey     an API key inserted at startup if it does not exist yet, so a fresh environment can
 *                            make its first call (and then create real keys). Leave unset in production after
 *                            the first key exists.
 */
@ConfigurationProperties("payments.auth")
public record AuthProperties(String bootstrapMerchantId, String bootstrapApiKey) {

    boolean hasBootstrapKey() {
        return bootstrapApiKey != null && !bootstrapApiKey.isBlank();
    }
}
