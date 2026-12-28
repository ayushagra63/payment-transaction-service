package io.github.ayushagra63.payments.payment.domain;

import io.github.ayushagra63.payments.common.Ids;
import io.github.ayushagra63.payments.common.Money;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

/** One refund against a captured payment. A payment may have several partial refunds. */
@Entity
@Table(name = "refunds")
public class Refund {

    @Id
    private UUID id;

    @Column(name = "payment_id", nullable = false, updatable = false)
    private UUID paymentId;

    @Column(name = "amount_minor", nullable = false, updatable = false)
    private long amountMinor;

    @Column(nullable = false, updatable = false)
    private String currency;

    @Column(updatable = false)
    private String reason;

    @Column(name = "acquirer_reference", updatable = false)
    private String acquirerReference;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected Refund() {
    }

    public static Refund succeeded(UUID paymentId, Money amount, String reason, String acquirerReference, Instant now) {
        Refund r = new Refund();
        r.id = Ids.newId();
        r.paymentId = paymentId;
        r.amountMinor = amount.minorUnits();
        r.currency = amount.currencyCode();
        r.reason = reason;
        r.acquirerReference = acquirerReference;
        r.createdAt = now;
        return r;
    }

    public UUID getId() {
        return id;
    }

    public UUID getPaymentId() {
        return paymentId;
    }

    public Money amount() {
        return Money.of(amountMinor, currency);
    }

    public String getReason() {
        return reason;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
