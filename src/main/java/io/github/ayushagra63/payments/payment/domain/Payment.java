package io.github.ayushagra63.payments.payment.domain;

import io.github.ayushagra63.payments.common.Ids;
import io.github.ayushagra63.payments.common.Money;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.Currency;
import java.util.EnumSet;
import java.util.UUID;

/**
 * Payment aggregate. Every state change goes through a method here that checks the rule first, so
 * the database can never hold, say, a capture larger than the authorization.
 *
 * <p>Follow-up operations (capture / void / refund) are split into a {@code check...} method, called
 * before contacting the acquirer, and an {@code apply...} method, called after it approves. That way
 * we never send the network a request we already know is invalid.
 */
@Entity
@Table(name = "payments")
public class Payment {

    @Id
    private UUID id;

    @Column(name = "merchant_id", nullable = false, updatable = false)
    private String merchantId;

    @Column(name = "merchant_reference")
    private String merchantReference;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PaymentStatus status;

    @Column(nullable = false, updatable = false)
    private String currency;

    @Column(name = "amount_minor", nullable = false, updatable = false)
    private long amountMinor;

    @Column(name = "authorized_minor", nullable = false)
    private long authorizedMinor;

    @Column(name = "captured_minor", nullable = false)
    private long capturedMinor;

    @Column(name = "refunded_minor", nullable = false)
    private long refundedMinor;

    @Embedded
    private CardDetails card;

    @Column(name = "decline_code")
    private String declineCode;

    @Column(name = "decline_reason")
    private String declineReason;

    @Column(name = "acquirer_reference")
    private String acquirerReference;

    @Version
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Payment() {
    }

    public static Payment pending(String merchantId, String merchantReference, Money amount,
                                  CardDetails card, Instant now) {
        if (amount.isZero()) {
            throw PaymentRuleException.amount("Payment amount must be greater than zero");
        }
        Payment p = new Payment();
        p.id = Ids.newId();
        p.merchantId = merchantId;
        p.merchantReference = merchantReference;
        p.status = PaymentStatus.PENDING;
        p.currency = amount.currencyCode();
        p.amountMinor = amount.minorUnits();
        p.card = card;
        p.createdAt = now;
        p.updatedAt = now;
        return p;
    }

    // ---- authorization outcome -------------------------------------------------------------

    public void markAuthorized(String acquirerReference, Instant now) {
        requireStatus("authorize", PaymentStatus.PENDING);
        this.authorizedMinor = amountMinor;
        this.acquirerReference = acquirerReference;
        transition(PaymentStatus.AUTHORIZED, now);
    }

    public void markDeclined(String code, String reason, Instant now) {
        requireStatus("decline", PaymentStatus.PENDING);
        this.declineCode = code;
        this.declineReason = reason;
        transition(PaymentStatus.DECLINED, now);
    }

    public void markFailed(String code, String reason, Instant now) {
        requireStatus("fail", PaymentStatus.PENDING);
        this.declineCode = code;
        this.declineReason = reason;
        transition(PaymentStatus.FAILED, now);
    }

    // ---- capture ---------------------------------------------------------------------------

    /** Validates a capture and returns the amount to capture ({@code null} means the full authorization). */
    public Money checkCapture(Money requested) {
        requireStatus("capture", PaymentStatus.AUTHORIZED);
        Money authorized = authorized();
        Money amount = requested == null ? authorized : requested;
        authorized.requireSameCurrency(amount);
        if (amount.isZero()) {
            throw PaymentRuleException.amount("Capture amount must be greater than zero");
        }
        if (amount.isGreaterThan(authorized)) {
            throw PaymentRuleException.amount("Capture amount " + amount
                    + " exceeds the authorized amount " + authorized);
        }
        return amount;
    }

    /** Single capture; any uncaptured remainder of the authorization is released. */
    public void applyCapture(Money amount, Instant now) {
        checkCapture(amount);
        this.capturedMinor = amount.minorUnits();
        transition(PaymentStatus.CAPTURED, now);
    }

    // ---- void ------------------------------------------------------------------------------

    public void checkVoid() {
        requireStatus("void", PaymentStatus.AUTHORIZED);
    }

    public void applyVoid(Instant now) {
        checkVoid();
        transition(PaymentStatus.VOIDED, now);
    }

    // ---- refund ----------------------------------------------------------------------------

    /** Validates a refund and returns its amount ({@code null} means everything still refundable). */
    public Money checkRefund(Money requested) {
        requireStatus("refund", PaymentStatus.CAPTURED, PaymentStatus.PARTIALLY_REFUNDED);
        Money refundable = refundable();
        Money amount = requested == null ? refundable : requested;
        refundable.requireSameCurrency(amount);
        if (amount.isZero()) {
            throw PaymentRuleException.amount("Refund amount must be greater than zero");
        }
        if (amount.isGreaterThan(refundable)) {
            throw PaymentRuleException.amount("Refund amount " + amount
                    + " exceeds the refundable amount " + refundable);
        }
        return amount;
    }

    public void applyRefund(Money amount, Instant now) {
        checkRefund(amount);
        this.refundedMinor = Math.addExact(refundedMinor, amount.minorUnits());
        transition(refundedMinor == capturedMinor ? PaymentStatus.REFUNDED : PaymentStatus.PARTIALLY_REFUNDED, now);
    }

    // ---- helpers ---------------------------------------------------------------------------

    private void requireStatus(String action, PaymentStatus first, PaymentStatus... rest) {
        if (!EnumSet.of(first, rest).contains(status)) {
            throw PaymentRuleException.invalidState(action, status);
        }
    }

    private void transition(PaymentStatus next, Instant now) {
        this.status = next;
        this.updatedAt = now;
    }

    private Money money(long minor) {
        return new Money(minor, Currency.getInstance(currency));
    }

    public Money amount() {
        return money(amountMinor);
    }

    public Money authorized() {
        return money(authorizedMinor);
    }

    public Money captured() {
        return money(capturedMinor);
    }

    public Money refunded() {
        return money(refundedMinor);
    }

    public Money refundable() {
        return money(capturedMinor - refundedMinor);
    }

    public UUID getId() {
        return id;
    }

    public String getMerchantId() {
        return merchantId;
    }

    public String getMerchantReference() {
        return merchantReference;
    }

    public PaymentStatus getStatus() {
        return status;
    }

    public CardDetails getCard() {
        return card;
    }

    public String getDeclineCode() {
        return declineCode;
    }

    public String getDeclineReason() {
        return declineReason;
    }

    public String getAcquirerReference() {
        return acquirerReference;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
