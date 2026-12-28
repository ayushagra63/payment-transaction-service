package io.github.ayushagra63.payments.payment.card;

import java.util.Objects;

/**
 * A validated primary account number (PAN).
 *
 * <p>PCI DSS: the full number must never be logged or persisted by this service. {@link #toString()}
 * is therefore masked, and only {@link #bin()} and {@link #last4()} are meant to leave memory.
 */
public final class CardNumber {

    private final String digits;
    private final CardBrand brand;

    private CardNumber(String digits) {
        this.digits = digits;
        this.brand = CardBrand.detect(digits);
    }

    /**
     * Accepts digits with optional spaces or dashes; requires 12-19 digits and a valid Luhn checksum.
     *
     * @throws InvalidCardException if the number is malformed or fails the checksum
     */
    public static CardNumber parse(String raw) {
        if (raw == null) {
            throw new InvalidCardException("Card number is required");
        }
        String digits = raw.replaceAll("[\\s-]", "");
        if (!digits.matches("\\d{12,19}")) {
            throw new InvalidCardException("Card number must contain 12 to 19 digits");
        }
        if (!passesLuhn(digits)) {
            throw new InvalidCardException("Card number failed the Luhn checksum");
        }
        return new CardNumber(digits);
    }

    /**
     * Luhn (mod 10): from the rightmost digit, double every second digit, subtract 9 from any result
     * above 9, and sum everything. Valid numbers sum to a multiple of 10. It catches every single-digit
     * typo and most adjacent swaps, so we reject obvious mistakes before calling the network.
     */
    static boolean passesLuhn(String digits) {
        int sum = 0;
        boolean doubleIt = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int d = digits.charAt(i) - '0';
            if (doubleIt) {
                d *= 2;
                if (d > 9) {
                    d -= 9;
                }
            }
            sum += d;
            doubleIt = !doubleIt;
        }
        return sum % 10 == 0;
    }

    public CardBrand brand() {
        return brand;
    }

    /** First six digits: identifies the issuing bank; not sensitive on its own. */
    public String bin() {
        return digits.substring(0, 6);
    }

    public String last4() {
        return digits.substring(digits.length() - 4);
    }

    /** Full digits, for handing to the acquirer only. Never log or persist the return value. */
    public String reveal() {
        return digits;
    }

    public String masked() {
        return bin() + "*".repeat(digits.length() - 10) + last4();
    }

    @Override
    public String toString() {
        return masked();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof CardNumber other && digits.equals(other.digits);
    }

    @Override
    public int hashCode() {
        return Objects.hash(digits);
    }
}
