package io.github.ayushagra63.payments.payment.domain;

import io.github.ayushagra63.payments.common.Ids;
import io.github.ayushagra63.payments.common.Money;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

import java.time.Instant;
import java.util.UUID;

/**
 * Append-only audit trail: one row per thing that happened to a payment. Rows are never updated
 * or deleted ({@link Immutable}), which gives a complete, ordered history for support and disputes.
 */
@Entity
@Immutable
@Table(name = "payment_events")
public class PaymentEvent {

    public enum Type {
        AUTHORIZATION_REQUESTED,
        AUTHORIZED,
        DECLINED,
        FAILED,
        CAPTURED,
        VOIDED,
        REFUNDED
    }

    @Id
    private UUID id;

    @Column(name = "payment_id", nullable = false)
    private UUID paymentId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Type type;

    @Column(name = "amount_minor")
    private Long amountMinor;

    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(name = "status_after", nullable = false)
    private PaymentStatus statusAfter;

    private String detail;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected PaymentEvent() {
    }

    public static PaymentEvent of(Payment payment, Type type, Money amount, String detail, Instant now) {
        PaymentEvent e = new PaymentEvent();
        e.id = Ids.newId();
        e.paymentId = payment.getId();
        e.type = type;
        if (amount != null) {
            e.amountMinor = amount.minorUnits();
            e.currency = amount.currencyCode();
        }
        e.statusAfter = payment.getStatus();
        e.detail = detail;
        e.createdAt = now;
        return e;
    }

    public UUID getId() {
        return id;
    }

    public UUID getPaymentId() {
        return paymentId;
    }

    public Type getType() {
        return type;
    }

    public Money amount() {
        return amountMinor == null ? null : Money.of(amountMinor, currency);
    }

    public PaymentStatus getStatusAfter() {
        return statusAfter;
    }

    public String getDetail() {
        return detail;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
