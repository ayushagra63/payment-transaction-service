package io.github.ayushagra63.payments.ledger;

import io.github.ayushagra63.payments.common.Ids;
import io.github.ayushagra63.payments.common.Money;
import io.github.ayushagra63.payments.ledger.LedgerAccount.Direction;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One money movement in the ledger: a set of postings that must balance.
 *
 * <p>The rules are checked here, before anything reaches the database, and again by a database trigger at
 * commit time: at least two postings, a single currency, and debits equal to credits.
 *
 * @param eventId the payment event that caused this entry; at most one entry per event
 */
public record JournalEntry(UUID id, UUID eventId, UUID paymentId, String merchantId, String description,
                           List<Posting> postings, Instant createdAt) {

    public record Posting(LedgerAccount account, Direction direction, Money amount) {
        public Posting {
            Objects.requireNonNull(account, "account");
            Objects.requireNonNull(direction, "direction");
            Objects.requireNonNull(amount, "amount");
            if (amount.isZero()) {
                throw new UnbalancedEntryException("A posting must move a positive amount");
            }
        }
    }

    public JournalEntry {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(paymentId, "paymentId");
        Objects.requireNonNull(merchantId, "merchantId");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(createdAt, "createdAt");
        postings = List.copyOf(postings);
        if (postings.size() < 2) {
            throw new UnbalancedEntryException("An entry needs at least two postings, got " + postings.size());
        }
        var currency = postings.getFirst().amount().currency();
        long debits = 0;
        long credits = 0;
        for (Posting p : postings) {
            if (!p.amount().currency().equals(currency)) {
                throw new UnbalancedEntryException("An entry must use one currency, got "
                        + currency + " and " + p.amount().currency());
            }
            if (p.direction() == Direction.DEBIT) {
                debits = Math.addExact(debits, p.amount().minorUnits());
            } else {
                credits = Math.addExact(credits, p.amount().minorUnits());
            }
        }
        if (debits != credits) {
            throw new UnbalancedEntryException("Debits " + debits + " do not equal credits " + credits);
        }
    }

    /** A capture: the acquirer now owes us the amount, and we owe it to the merchant. */
    public static JournalEntry capture(UUID eventId, UUID paymentId, String merchantId, Money amount, Instant at) {
        return new JournalEntry(Ids.newId(), eventId, paymentId, merchantId, "capture", List.of(
                new Posting(LedgerAccount.ACQUIRER_RECEIVABLE, Direction.DEBIT, amount),
                new Posting(LedgerAccount.MERCHANT_PAYABLE, Direction.CREDIT, amount)), at);
    }

    /** A refund: the exact reverse of a capture, for the refunded amount. */
    public static JournalEntry refund(UUID eventId, UUID paymentId, String merchantId, Money amount, Instant at) {
        return new JournalEntry(Ids.newId(), eventId, paymentId, merchantId, "refund", List.of(
                new Posting(LedgerAccount.MERCHANT_PAYABLE, Direction.DEBIT, amount),
                new Posting(LedgerAccount.ACQUIRER_RECEIVABLE, Direction.CREDIT, amount)), at);
    }

    public static class UnbalancedEntryException extends IllegalStateException {
        public UnbalancedEntryException(String message) {
            super(message);
        }
    }
}
