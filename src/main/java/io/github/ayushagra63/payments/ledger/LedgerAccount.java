package io.github.ayushagra63.payments.ledger;

import java.util.Arrays;

/**
 * Chart of accounts, seen from the platform's side.
 *
 * <p>Each account has a <em>normal balance</em>: the side that makes it grow. An asset grows with debits, a
 * liability with credits. Reporting a balance on its normal side keeps the numbers positive in everyday use.
 */
public enum LedgerAccount {

    /** Asset: what the acquirer owes us for captured payments, until it settles. */
    ACQUIRER_RECEIVABLE("acquirer_receivable", Direction.DEBIT),

    /** Liability: what we owe the merchant for their captured payments, until we pay out. */
    MERCHANT_PAYABLE("merchant_payable", Direction.CREDIT);

    private final String code;
    private final Direction normalBalance;

    LedgerAccount(String code, Direction normalBalance) {
        this.code = code;
        this.normalBalance = normalBalance;
    }

    public String code() {
        return code;
    }

    public Direction normalBalance() {
        return normalBalance;
    }

    public static LedgerAccount fromCode(String code) {
        return Arrays.stream(values())
                .filter(a -> a.code.equals(code))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown ledger account: " + code));
    }

    public enum Direction {
        DEBIT("D"),
        CREDIT("C");

        private final String code;

        Direction(String code) {
            this.code = code;
        }

        public String code() {
            return code;
        }

        public static Direction fromCode(String code) {
            return Arrays.stream(values())
                    .filter(d -> d.code.equals(code))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Unknown direction: " + code));
        }
    }
}
