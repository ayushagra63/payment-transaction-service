package io.github.ayushagra63.payments.payment.acquirer;

import io.github.ayushagra63.payments.common.Money;
import io.github.ayushagra63.payments.payment.card.CardData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Map;
import java.util.UUID;

/**
 * In-process stand-in for a card network. Specific test card numbers trigger specific outcomes so
 * every branch can be exercised end to end; any other valid card is approved.
 *
 * <p>Not a bean on its own: {@link AcquirerConfig} wraps it in {@link ResilientAcquirerGateway}.
 *
 * <table>
 *   <tr><th>Card number</th><th>Outcome</th></tr>
 *   <tr><td>4242 4242 4242 4242</td><td>00 approved</td></tr>
 *   <tr><td>4000 0000 0000 0002</td><td>05 do not honor</td></tr>
 *   <tr><td>4000 0000 0000 9995</td><td>51 insufficient funds</td></tr>
 *   <tr><td>4000 0000 0000 0069</td><td>54 expired card</td></tr>
 *   <tr><td>4100 0000 0000 0019</td><td>59 suspected fraud</td></tr>
 *   <tr><td>4000 0000 0000 0119</td><td>91 issuer unavailable (soft failure)</td></tr>
 * </table>
 */
public class SimulatedAcquirer implements AcquirerGateway {

    private static final Logger log = LoggerFactory.getLogger(SimulatedAcquirer.class);

    static final Map<String, ResponseCode> TEST_CARDS = Map.of(
            "4000000000000002", ResponseCode.DO_NOT_HONOR,
            "4000000000009995", ResponseCode.INSUFFICIENT_FUNDS,
            "4000000000000069", ResponseCode.EXPIRED_CARD,
            "4100000000000019", ResponseCode.SUSPECTED_FRAUD,
            "4000000000000119", ResponseCode.ISSUER_UNAVAILABLE);

    @Override
    public AcquirerResult authorize(UUID paymentId, Money amount, CardData card) {
        ResponseCode code = TEST_CARDS.getOrDefault(card.number().reveal(), ResponseCode.APPROVED);
        log.info("Simulated authorization payment={} amount={} card={} -> {}", paymentId, amount, card.number(), code.code());
        return new AcquirerResult(code, code.approved() ? newReference("auth") : null);
    }

    @Override
    public AcquirerResult capture(String acquirerReference, Money amount) {
        return new AcquirerResult(ResponseCode.APPROVED, newReference("cap"));
    }

    @Override
    public AcquirerResult voidAuthorization(String acquirerReference) {
        return new AcquirerResult(ResponseCode.APPROVED, newReference("void"));
    }

    @Override
    public AcquirerResult refund(String acquirerReference, Money amount) {
        return new AcquirerResult(ResponseCode.APPROVED, newReference("ref"));
    }

    private static String newReference(String prefix) {
        return prefix + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }
}
