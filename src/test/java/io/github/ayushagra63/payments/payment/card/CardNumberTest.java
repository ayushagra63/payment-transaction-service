package io.github.ayushagra63.payments.payment.card;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CardNumberTest {

    private static final Clock DEC_2026 = Clock.fixed(Instant.parse("2026-12-15T00:00:00Z"), ZoneOffset.UTC);

    @ParameterizedTest
    @CsvSource({
            "4242424242424242, VISA",
            "5555555555554444, MASTERCARD",
            "2223003122003222, MASTERCARD",
            "378282246310005, AMEX",
            "6011111111111117, DISCOVER",
            "6521500000000006, RUPAY"
    })
    void acceptsValidNumbersAndDetectsBrand(String number, CardBrand brand) {
        assertThat(CardNumber.parse(number).brand()).isEqualTo(brand);
    }

    @Test
    void acceptsSpacesAndDashes() {
        assertThat(CardNumber.parse("4242 4242-4242 4242").last4()).isEqualTo("4242");
    }

    @Test
    void rejectsLuhnFailuresAndBadLengths() {
        assertThatThrownBy(() -> CardNumber.parse("4242424242424241")).hasMessageContaining("Luhn");
        assertThatThrownBy(() -> CardNumber.parse("42424242")).hasMessageContaining("12 to 19");
        assertThatThrownBy(() -> CardNumber.parse("4242abcd42424242")).isInstanceOf(InvalidCardException.class);
        assertThatThrownBy(() -> CardNumber.parse(null)).isInstanceOf(InvalidCardException.class);
    }

    @Test
    void neverPrintsTheFullNumber() {
        CardNumber pan = CardNumber.parse("4242424242424242");
        assertThat(pan.toString()).isEqualTo("424242******4242").doesNotContain("4242424242424242");
        assertThat(pan.bin()).isEqualTo("424242");

        CardData card = CardData.of("4242424242424242", 12, 2030, "123", DEC_2026);
        assertThat(card.toString()).doesNotContain("4242424242424242").doesNotContain("123");
    }

    @Test
    void rejectsExpiredCardsButAcceptsTheCurrentMonth() {
        assertThatThrownBy(() -> CardData.of("4242424242424242", 11, 2026, "123", DEC_2026))
                .hasMessageContaining("expired");
        assertThat(CardData.of("4242424242424242", 12, 2026, "123", DEC_2026).expiry().getMonthValue()).isEqualTo(12);
    }

    @Test
    void rejectsBadCvcAndMonth() {
        assertThatThrownBy(() -> CardData.of("4242424242424242", 12, 2030, "12", DEC_2026)).hasMessageContaining("CVC");
        assertThatThrownBy(() -> CardData.of("4242424242424242", 13, 2030, "123", DEC_2026)).hasMessageContaining("month");
    }
}
