package io.github.ayushagra63.payments.payment.domain;

/**
 * Payment lifecycle.
 *
 * <pre>
 *  PENDING ──► AUTHORIZED ──► CAPTURED ──► PARTIALLY_REFUNDED ──► REFUNDED
 *     │            │              └──────────────────────────────► REFUNDED
 *     │            └──► VOIDED
 *     ├──► DECLINED   (issuer said no — do not retry blindly)
 *     └──► FAILED     (technical error — safe to retry with a new attempt)
 * </pre>
 *
 * PENDING is persisted before the acquirer is called, so a crash mid-call leaves a visible record
 * that a recovery job can resolve, instead of a charge we know nothing about.
 */
public enum PaymentStatus {
    PENDING,
    AUTHORIZED,
    DECLINED,
    FAILED,
    CAPTURED,
    PARTIALLY_REFUNDED,
    REFUNDED,
    VOIDED;

    public boolean isTerminal() {
        return this == DECLINED || this == FAILED || this == REFUNDED || this == VOIDED;
    }
}
