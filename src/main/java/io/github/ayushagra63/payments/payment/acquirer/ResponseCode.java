package io.github.ayushagra63.payments.payment.acquirer;

import java.util.Arrays;

/**
 * Subset of ISO 8583 field-39 response codes used by card networks.
 *
 * <p>{@code retryable} separates <em>soft</em> failures (the issuer could not answer — trying again
 * later may succeed) from <em>hard</em> declines (the issuer answered "no" — retrying is pointless and
 * networks may fine merchants for excessive retries).
 */
public enum ResponseCode {
    APPROVED("00", "Approved", false),
    DO_NOT_HONOR("05", "Do not honor", false),
    INVALID_TRANSACTION("12", "Invalid transaction", false),
    INSUFFICIENT_FUNDS("51", "Insufficient funds", false),
    EXPIRED_CARD("54", "Expired card", false),
    SUSPECTED_FRAUD("59", "Suspected fraud", false),
    ISSUER_UNAVAILABLE("91", "Issuer or switch inoperative", true),
    SYSTEM_MALFUNCTION("96", "System malfunction", true);

    private final String code;
    private final String description;
    private final boolean retryable;

    ResponseCode(String code, String description, boolean retryable) {
        this.code = code;
        this.description = description;
        this.retryable = retryable;
    }

    public String code() {
        return code;
    }

    public String description() {
        return description;
    }

    public boolean retryable() {
        return retryable;
    }

    public boolean approved() {
        return this == APPROVED;
    }

    public static ResponseCode fromCode(String code) {
        return Arrays.stream(values())
                .filter(rc -> rc.code.equals(code))
                .findFirst()
                .orElse(SYSTEM_MALFUNCTION);
    }
}
