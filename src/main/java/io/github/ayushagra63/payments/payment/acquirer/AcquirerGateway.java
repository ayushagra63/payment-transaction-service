package io.github.ayushagra63.payments.payment.acquirer;

import io.github.ayushagra63.payments.common.Money;
import io.github.ayushagra63.payments.payment.card.CardData;

import java.util.UUID;

/**
 * Port to the acquiring bank / card network. The domain depends only on this interface, so the
 * simulator can be swapped for a real processor adapter without touching business logic.
 */
public interface AcquirerGateway {

    AcquirerResult authorize(UUID paymentId, Money amount, CardData card);

    AcquirerResult capture(String acquirerReference, Money amount);

    AcquirerResult voidAuthorization(String acquirerReference);

    AcquirerResult refund(String acquirerReference, Money amount);

    record AcquirerResult(ResponseCode responseCode, String acquirerReference) {
        public boolean approved() {
            return responseCode.approved();
        }
    }
}
