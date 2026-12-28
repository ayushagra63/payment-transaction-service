package io.github.ayushagra63.payments.payment;

import io.github.ayushagra63.payments.common.Money;
import io.github.ayushagra63.payments.payment.domain.Payment;
import io.github.ayushagra63.payments.payment.domain.PaymentEvent;

import java.util.UUID;

/**
 * The {@code data} of a published payment event: the public contract consumers and webhook receivers
 * see. Deliberately a separate type from the entity and the REST DTOs, so neither can change it by
 * accident. Contains no card data at all.
 *
 * @param amount the amount this event moved, in the same {@code {value, currency}} shape as the REST API
 */
public record PaymentEventData(UUID paymentId, String merchantId, String merchantReference, String event,
                               String status, Amount amount, String detail) {

    public record Amount(long value, String currency) {

        static Amount from(Money money) {
            return money == null ? null : new Amount(money.minorUnits(), money.currencyCode());
        }
    }

    static PaymentEventData of(Payment payment, PaymentEvent event) {
        return new PaymentEventData(payment.getId(), payment.getMerchantId(), payment.getMerchantReference(),
                event.getType().name(), event.getStatusAfter().name(), Amount.from(event.amount()), event.getDetail());
    }

    /** CloudEvents type suffix, e.g. {@code payment.authorization_requested}. */
    static String typeOf(PaymentEvent.Type type) {
        return "payment." + type.name().toLowerCase(java.util.Locale.ROOT);
    }
}
