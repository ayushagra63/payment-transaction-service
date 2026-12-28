package io.github.ayushagra63.payments.payment.api;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Resolves which merchant the current request acts for.
 *
 * <p>Until API-key authentication lands, every request belongs to the configured demo merchant.
 * Keeping the lookup behind this one class means authentication can replace it without touching
 * the controller or the service.
 */
@Component
public class CurrentMerchant {

    private final String defaultMerchantId;

    public CurrentMerchant(@Value("${payments.default-merchant-id}") String defaultMerchantId) {
        this.defaultMerchantId = defaultMerchantId;
    }

    public String id() {
        return defaultMerchantId;
    }
}
