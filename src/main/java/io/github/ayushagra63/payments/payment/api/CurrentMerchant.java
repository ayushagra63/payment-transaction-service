package io.github.ayushagra63.payments.payment.api;

import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * Resolves which merchant the current request acts for: the owner of the API key that
 * {@code ApiKeyAuthFilter} verified. Controllers and filters depend only on this class, so they never
 * see how authentication works.
 */
@Component
public class CurrentMerchant {

    public static final String ATTRIBUTE = CurrentMerchant.class.getName() + ".id";

    /** @throws IllegalStateException outside an authenticated request — a wiring bug, never a client error */
    public String id() {
        RequestAttributes request = RequestContextHolder.getRequestAttributes();
        Object id = request == null ? null : request.getAttribute(ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
        if (!(id instanceof String merchantId)) {
            throw new IllegalStateException("No authenticated merchant for this request");
        }
        return merchantId;
    }
}
