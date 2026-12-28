package io.github.ayushagra63.payments.payment.card;

import java.time.Clock;
import java.time.YearMonth;

/**
 * Card details that live only in memory for the duration of an authorization call.
 * The CVC is never stored anywhere (PCI DSS requirement 3.3.1).
 */
public record CardData(CardNumber number, YearMonth expiry, String cvc) {

    public CardData {
        if (cvc == null || !cvc.matches("\\d{3,4}")) {
            throw new InvalidCardException("CVC must be 3 or 4 digits");
        }
    }

    public static CardData of(String number, int expMonth, int expYear, String cvc, Clock clock) {
        if (expMonth < 1 || expMonth > 12) {
            throw new InvalidCardException("Expiry month must be between 1 and 12");
        }
        YearMonth expiry = YearMonth.of(expYear, expMonth);
        if (expiry.isBefore(YearMonth.now(clock))) {
            throw new InvalidCardException("Card has expired");
        }
        return new CardData(CardNumber.parse(number), expiry, cvc);
    }

    @Override
    public String toString() {
        return "CardData[number=" + number.masked() + ", expiry=" + expiry + ", cvc=***]";
    }
}
