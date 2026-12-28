package io.github.ayushagra63.payments.payment.domain;

/**
 * A request that is well-formed but breaks a payment rule.
 * {@link Kind#INVALID_STATE} maps to HTTP 409, {@link Kind#AMOUNT_NOT_ALLOWED} to HTTP 422.
 */
public class PaymentRuleException extends RuntimeException {

    public enum Kind {
        INVALID_STATE,
        AMOUNT_NOT_ALLOWED
    }

    private final Kind kind;

    public PaymentRuleException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public static PaymentRuleException invalidState(String action, PaymentStatus status) {
        return new PaymentRuleException(Kind.INVALID_STATE,
                "Cannot " + action + " a payment in status " + status);
    }

    public static PaymentRuleException amount(String message) {
        return new PaymentRuleException(Kind.AMOUNT_NOT_ALLOWED, message);
    }

    public Kind kind() {
        return kind;
    }
}
