package io.github.ayushagra63.payments.ledger;

import io.github.ayushagra63.payments.ledger.LedgerStore.Discrepancy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

/**
 * Checks that the ledger and the payments table tell the same story.
 *
 * <p>Both are written in one transaction, so a mismatch means a bug or a manual database edit — exactly the
 * kind of problem that must be found by a job, not by a merchant asking where their money is. This compares
 * our own two records; matching them against the acquirer's settlement file is a separate, external step.
 */
@Component
public class LedgerReconciler {

    private static final Logger log = LoggerFactory.getLogger(LedgerReconciler.class);

    private final LedgerStore store;
    private final Clock clock;

    public LedgerReconciler(LedgerStore store, Clock clock) {
        this.store = store;
        this.clock = clock;
    }

    /** @param lookback only payments changed within this window are checked */
    @Transactional(readOnly = true)
    public List<Discrepancy> reconcile(Duration lookback) {
        List<Discrepancy> found = store.findDiscrepancies(clock.instant().minus(lookback));
        found.forEach(d -> log.warn("Ledger mismatch for payment {}: payments table says {} {} owed to merchant, "
                + "ledger says {}", d.paymentId(), d.expectedPayableMinor(), d.currency(), d.ledgerPayableMinor()));
        return found;
    }
}
