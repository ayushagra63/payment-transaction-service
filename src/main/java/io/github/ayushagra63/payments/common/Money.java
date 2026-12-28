package io.github.ayushagra63.payments.common;

import java.math.BigDecimal;
import java.util.Currency;
import java.util.Objects;

/**
 * An amount of money in the currency's minor unit (e.g. cents for USD, paise for INR).
 *
 * <p>Money is never a {@code double}: binary floating point cannot represent 0.10 exactly, so sums
 * drift. Storing whole minor units as {@code long} keeps arithmetic exact.
 */
public record Money(long minorUnits, Currency currency) {

    public Money {
        Objects.requireNonNull(currency, "currency");
        if (minorUnits < 0) {
            throw new IllegalArgumentException("Money cannot be negative: " + minorUnits);
        }
    }

    public static Money of(long minorUnits, String currencyCode) {
        return new Money(minorUnits, currencyOf(currencyCode));
    }

    public static Money zero(Currency currency) {
        return new Money(0, currency);
    }

    /** Parses an ISO 4217 code, rejecting unknown codes with a clear message. */
    public static Currency currencyOf(String currencyCode) {
        try {
            return Currency.getInstance(currencyCode);
        } catch (IllegalArgumentException | NullPointerException e) {
            throw new IllegalArgumentException("Unknown ISO 4217 currency: " + currencyCode, e);
        }
    }

    public Money plus(Money other) {
        requireSameCurrency(other);
        return new Money(Math.addExact(minorUnits, other.minorUnits), currency);
    }

    public Money minus(Money other) {
        requireSameCurrency(other);
        return new Money(Math.subtractExact(minorUnits, other.minorUnits), currency);
    }

    public boolean isGreaterThan(Money other) {
        requireSameCurrency(other);
        return minorUnits > other.minorUnits;
    }

    public boolean isZero() {
        return minorUnits == 0;
    }

    public String currencyCode() {
        return currency.getCurrencyCode();
    }

    /** Major-unit decimal view, e.g. 1999 USD -> 19.99. For display only, never for arithmetic. */
    public BigDecimal toMajorUnits() {
        int digits = Math.max(currency.getDefaultFractionDigits(), 0);
        return BigDecimal.valueOf(minorUnits, digits);
    }

    public void requireSameCurrency(Money other) {
        if (!currency.equals(other.currency)) {
            throw new CurrencyMismatchException(currency, other.currency);
        }
    }

    @Override
    public String toString() {
        return toMajorUnits().toPlainString() + " " + currencyCode();
    }

    public static final class CurrencyMismatchException extends RuntimeException {
        public CurrencyMismatchException(Currency expected, Currency actual) {
            super("Currency mismatch: expected " + expected + " but got " + actual);
        }
    }
}
