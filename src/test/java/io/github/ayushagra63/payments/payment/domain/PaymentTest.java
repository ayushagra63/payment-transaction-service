package io.github.ayushagra63.payments.payment.domain;

import io.github.ayushagra63.payments.common.Money;
import io.github.ayushagra63.payments.payment.card.CardData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PaymentTest {

    private static final Instant NOW = Instant.parse("2026-12-15T10:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    private Payment payment;

    @BeforeEach
    void setUp() {
        CardData card = CardData.of("4242424242424242", 12, 2030, "123", CLOCK);
        payment = Payment.pending("mch_test", "order-1", Money.of(10_000, "USD"), CardDetails.from(card), NOW);
    }

    @Test
    void storesOnlyNonSensitiveCardFields() {
        assertThat(payment.getCard().getBin()).isEqualTo("424242");
        assertThat(payment.getCard().getLast4()).isEqualTo("4242");
    }

    @Test
    void fullLifecycleAuthorizeCaptureRefund() {
        payment.markAuthorized("auth_1", NOW);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.AUTHORIZED);
        assertThat(payment.authorized()).isEqualTo(Money.of(10_000, "USD"));

        Money captured = payment.checkCapture(Money.of(8_000, "USD"));
        payment.applyCapture(captured, NOW);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.CAPTURED);
        assertThat(payment.refundable()).isEqualTo(Money.of(8_000, "USD"));

        payment.applyRefund(Money.of(3_000, "USD"), NOW);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.PARTIALLY_REFUNDED);

        Money rest = payment.checkRefund(null);   // null = everything still refundable
        assertThat(rest).isEqualTo(Money.of(5_000, "USD"));
        payment.applyRefund(rest, NOW);
        assertThat(payment.getStatus()).isEqualTo(PaymentStatus.REFUNDED);
        assertThat(payment.getStatus().isTerminal()).isTrue();
    }

    @Test
    void captureDefaultsToFullAuthorization() {
        payment.markAuthorized("auth_1", NOW);
        assertThat(payment.checkCapture(null)).isEqualTo(Money.of(10_000, "USD"));
    }

    @Test
    void cannotCaptureMoreThanAuthorizedOrInAnotherCurrency() {
        payment.markAuthorized("auth_1", NOW);
        assertThatThrownBy(() -> payment.checkCapture(Money.of(10_001, "USD")))
                .isInstanceOf(PaymentRuleException.class)
                .extracting("kind").isEqualTo(PaymentRuleException.Kind.AMOUNT_NOT_ALLOWED);
        assertThatThrownBy(() -> payment.checkCapture(Money.of(100, "EUR")))
                .isInstanceOf(Money.CurrencyMismatchException.class);
    }

    @Test
    void cannotRefundMoreThanCaptured() {
        payment.markAuthorized("auth_1", NOW);
        payment.applyCapture(Money.of(5_000, "USD"), NOW);
        assertThatThrownBy(() -> payment.checkRefund(Money.of(5_001, "USD")))
                .isInstanceOf(PaymentRuleException.class)
                .hasMessageContaining("exceeds the refundable amount");
    }

    @Test
    void illegalTransitionsAreRejected() {
        // Cannot capture or refund before authorization.
        assertThatThrownBy(() -> payment.checkCapture(null))
                .extracting("kind").isEqualTo(PaymentRuleException.Kind.INVALID_STATE);
        assertThatThrownBy(() -> payment.checkRefund(null))
                .extracting("kind").isEqualTo(PaymentRuleException.Kind.INVALID_STATE);

        // A voided authorization cannot be captured.
        payment.markAuthorized("auth_1", NOW);
        payment.applyVoid(NOW);
        assertThatThrownBy(() -> payment.checkCapture(null)).hasMessageContaining("VOIDED");

        // A captured payment cannot be voided (that would need a refund).
        Payment other = Payment.pending("mch_test", null, Money.of(500, "USD"), payment.getCard(), NOW);
        other.markAuthorized("auth_2", NOW);
        other.applyCapture(Money.of(500, "USD"), NOW);
        assertThatThrownBy(other::checkVoid).hasMessageContaining("CAPTURED");
    }

    @Test
    void declinedAndFailedPaymentsAreTerminal() {
        payment.markDeclined("51", "Insufficient funds", NOW);
        assertThat(payment.getStatus().isTerminal()).isTrue();
        assertThatThrownBy(() -> payment.markAuthorized("x", NOW)).isInstanceOf(PaymentRuleException.class);
    }

    @Test
    void zeroAmountPaymentIsRejected() {
        assertThatThrownBy(() -> Payment.pending("mch_test", null, Money.of(0, "USD"), payment.getCard(), NOW))
                .isInstanceOf(PaymentRuleException.class);
    }
}
