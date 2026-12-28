package io.github.ayushagra63.payments.common;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MoneyTest {

    @Test
    void addsAndSubtractsExactlyInMinorUnits() {
        Money a = Money.of(10, "USD");   // $0.10
        Money b = Money.of(20, "USD");   // $0.20
        assertThat(a.plus(b)).isEqualTo(Money.of(30, "USD"));   // no 0.30000000000000004
        assertThat(b.minus(a)).isEqualTo(Money.of(10, "USD"));
    }

    @Test
    void rejectsMixingCurrencies() {
        assertThatThrownBy(() -> Money.of(100, "USD").plus(Money.of(100, "EUR")))
                .isInstanceOf(Money.CurrencyMismatchException.class);
    }

    @Test
    void rejectsNegativeAmountsAndUnknownCurrencies() {
        assertThatThrownBy(() -> Money.of(-1, "USD")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Money.of(1, "XYZ")).hasMessageContaining("Unknown ISO 4217");
        assertThatThrownBy(() -> Money.of(5, "USD").minus(Money.of(6, "USD")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void majorUnitsRespectCurrencyFractionDigits() {
        assertThat(Money.of(1999, "USD").toMajorUnits()).isEqualByComparingTo(new BigDecimal("19.99"));
        assertThat(Money.of(1999, "JPY").toMajorUnits()).isEqualByComparingTo(new BigDecimal("1999"));   // yen has no minor unit
        assertThat(Money.of(1999, "KWD").toMajorUnits()).isEqualByComparingTo(new BigDecimal("1.999"));  // dinar has three
        assertThat(Money.of(1999, "INR")).hasToString("19.99 INR");
    }
}
