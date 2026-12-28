package io.github.ayushagra63.payments.ledger;

import io.github.ayushagra63.payments.common.Money;
import io.github.ayushagra63.payments.ledger.LedgerStore.Balance;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The write side of the ledger, used next to the payment change it records.
 *
 * <p>Like the outbox, writes are {@link Propagation#MANDATORY}: posting money outside a transaction would let
 * the books say "captured" for a capture that then rolls back.
 */
@Component
public class Ledger {

    private final LedgerStore store;

    public Ledger(LedgerStore store) {
        this.store = store;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public JournalEntry recordCapture(UUID eventId, UUID paymentId, String merchantId, Money amount, Instant at) {
        return save(JournalEntry.capture(eventId, paymentId, merchantId, amount, at));
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public JournalEntry recordRefund(UUID eventId, UUID paymentId, String merchantId, Money amount, Instant at) {
        return save(JournalEntry.refund(eventId, paymentId, merchantId, amount, at));
    }

    @Transactional(readOnly = true)
    public List<JournalEntry> entriesFor(UUID paymentId) {
        return store.findByPayment(paymentId);
    }

    @Transactional(readOnly = true)
    public List<Balance> balances(String merchantId) {
        return store.balances(merchantId);
    }

    private JournalEntry save(JournalEntry entry) {
        store.insert(entry);
        return entry;
    }
}
