package io.github.ayushagra63.payments.ledger;

import io.github.ayushagra63.payments.common.Money;
import io.github.ayushagra63.payments.ledger.JournalEntry.Posting;
import io.github.ayushagra63.payments.ledger.JournalEntry.UnbalancedEntryException;
import io.github.ayushagra63.payments.ledger.LedgerAccount.Direction;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static io.github.ayushagra63.payments.ledger.LedgerAccount.ACQUIRER_RECEIVABLE;
import static io.github.ayushagra63.payments.ledger.LedgerAccount.MERCHANT_PAYABLE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JournalEntryTest {

    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");
    private static final UUID PAYMENT = UUID.randomUUID();

    @Test
    void captureDebitsReceivableAndCreditsMerchant() {
        JournalEntry e = JournalEntry.capture(UUID.randomUUID(), PAYMENT, "mch_1", Money.of(1_999, "USD"), NOW);

        assertThat(e.description()).isEqualTo("capture");
        assertThat(e.postings()).containsExactly(
                new Posting(ACQUIRER_RECEIVABLE, Direction.DEBIT, Money.of(1_999, "USD")),
                new Posting(MERCHANT_PAYABLE, Direction.CREDIT, Money.of(1_999, "USD")));
    }

    @Test
    void refundIsTheExactReverseOfACapture() {
        JournalEntry e = JournalEntry.refund(UUID.randomUUID(), PAYMENT, "mch_1", Money.of(500, "USD"), NOW);

        assertThat(e.postings()).containsExactly(
                new Posting(MERCHANT_PAYABLE, Direction.DEBIT, Money.of(500, "USD")),
                new Posting(ACQUIRER_RECEIVABLE, Direction.CREDIT, Money.of(500, "USD")));
    }

    @Test
    void rejectsDebitsThatDoNotEqualCredits() {
        assertThatThrownBy(() -> entry(
                new Posting(ACQUIRER_RECEIVABLE, Direction.DEBIT, Money.of(1_000, "USD")),
                new Posting(MERCHANT_PAYABLE, Direction.CREDIT, Money.of(999, "USD"))))
                .isInstanceOf(UnbalancedEntryException.class)
                .hasMessageContaining("Debits 1000 do not equal credits 999");
    }

    @Test
    void rejectsASinglePosting() {
        assertThatThrownBy(() -> entry(new Posting(ACQUIRER_RECEIVABLE, Direction.DEBIT, Money.of(1_000, "USD"))))
                .isInstanceOf(UnbalancedEntryException.class)
                .hasMessageContaining("at least two postings");
    }

    @Test
    void rejectsMixedCurrenciesEvenWhenTheNumbersMatch() {
        assertThatThrownBy(() -> entry(
                new Posting(ACQUIRER_RECEIVABLE, Direction.DEBIT, Money.of(1_000, "USD")),
                new Posting(MERCHANT_PAYABLE, Direction.CREDIT, Money.of(1_000, "EUR"))))
                .isInstanceOf(UnbalancedEntryException.class)
                .hasMessageContaining("one currency");
    }

    @Test
    void rejectsZeroAmountPostings() {
        assertThatThrownBy(() -> new Posting(MERCHANT_PAYABLE, Direction.CREDIT, Money.of(0, "USD")))
                .isInstanceOf(UnbalancedEntryException.class);
    }

    @Test
    void allowsMoreThanTwoPostingsWhenBalanced() {
        JournalEntry e = entry(
                new Posting(ACQUIRER_RECEIVABLE, Direction.DEBIT, Money.of(1_000, "USD")),
                new Posting(MERCHANT_PAYABLE, Direction.CREDIT, Money.of(970, "USD")),
                new Posting(MERCHANT_PAYABLE, Direction.CREDIT, Money.of(30, "USD")));

        assertThat(e.postings()).hasSize(3);
    }

    private static JournalEntry entry(Posting... postings) {
        return new JournalEntry(UUID.randomUUID(), UUID.randomUUID(), PAYMENT, "mch_1", "test", List.of(postings), NOW);
    }
}
