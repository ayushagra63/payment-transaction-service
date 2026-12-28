package io.github.ayushagra63.payments.ledger;

import io.github.ayushagra63.payments.common.Money;
import io.github.ayushagra63.payments.ledger.JournalEntry.Posting;
import io.github.ayushagra63.payments.ledger.LedgerAccount.Direction;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** SQL for the ledger tables. Every write joins the caller's transaction. */
@Repository
public class LedgerStore {

    /** A balance on the account's normal side, in minor units. */
    public record Balance(LedgerAccount account, String currency, long balanceMinor) {
    }

    /** A payment whose amounts disagree with its ledger entries. */
    public record Discrepancy(UUID paymentId, String currency, long expectedPayableMinor, long ledgerPayableMinor) {
    }

    private final JdbcTemplate jdbc;

    public LedgerStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(JournalEntry entry) {
        jdbc.update("""
                        insert into ledger_entries (id, event_id, payment_id, merchant_id, description, created_at)
                        values (?, ?, ?, ?, ?, ?)
                        """,
                entry.id(), entry.eventId(), entry.paymentId(), entry.merchantId(), entry.description(),
                Timestamp.from(entry.createdAt()));
        for (Posting p : entry.postings()) {
            jdbc.update("""
                            insert into ledger_postings (entry_id, account, direction, amount_minor, currency)
                            values (?, ?, ?, ?, ?)
                            """,
                    entry.id(), p.account().code(), p.direction().code(), p.amount().minorUnits(),
                    p.amount().currencyCode());
        }
    }

    public List<JournalEntry> findByPayment(UUID paymentId) {
        record Row(UUID id, UUID eventId, UUID paymentId, String merchantId, String description, Instant createdAt,
                   Posting posting) {
        }
        List<Row> rows = jdbc.query("""
                        select e.id, e.event_id, e.payment_id, e.merchant_id, e.description, e.created_at,
                               p.account, p.direction, p.amount_minor, p.currency
                        from ledger_entries e join ledger_postings p on p.entry_id = e.id
                        where e.payment_id = ?
                        order by e.created_at, e.id, p.id
                        """,
                (rs, i) -> new Row(rs.getObject("id", UUID.class), rs.getObject("event_id", UUID.class),
                        rs.getObject("payment_id", UUID.class), rs.getString("merchant_id"),
                        rs.getString("description"), rs.getTimestamp("created_at").toInstant(),
                        new Posting(LedgerAccount.fromCode(rs.getString("account")),
                                Direction.fromCode(rs.getString("direction")),
                                Money.of(rs.getLong("amount_minor"), rs.getString("currency")))),
                paymentId);

        Map<UUID, List<Row>> byEntry = new LinkedHashMap<>();
        rows.forEach(r -> byEntry.computeIfAbsent(r.id(), k -> new ArrayList<>()).add(r));
        return byEntry.values().stream().map(group -> {
            Row first = group.getFirst();
            return new JournalEntry(first.id(), first.eventId(), first.paymentId(), first.merchantId(),
                    first.description(), group.stream().map(Row::posting).toList(), first.createdAt());
        }).toList();
    }

    public List<Balance> balances(String merchantId) {
        return jdbc.query("""
                        select p.account, p.currency,
                               sum(case p.direction when 'D' then p.amount_minor else 0 end) as debits,
                               sum(case p.direction when 'C' then p.amount_minor else 0 end) as credits
                        from ledger_postings p join ledger_entries e on e.id = p.entry_id
                        where e.merchant_id = ?
                        group by p.account, p.currency
                        order by p.account, p.currency
                        """,
                (rs, i) -> {
                    LedgerAccount account = LedgerAccount.fromCode(rs.getString("account"));
                    long debits = rs.getLong("debits");
                    long credits = rs.getLong("credits");
                    long balance = account.normalBalance() == Direction.DEBIT ? debits - credits : credits - debits;
                    return new Balance(account, rs.getString("currency"), balance);
                },
                merchantId);
    }

    /**
     * Compares each recently changed payment with its ledger: what we owe the merchant for a payment must equal
     * {@code captured - refunded}. Postings in another currency than the payment's count as a mismatch too.
     */
    public List<Discrepancy> findDiscrepancies(Instant updatedSince) {
        Timestamp since = Timestamp.from(updatedSince);
        return jdbc.query("""
                        select p.id, p.currency,
                               p.captured_minor - p.refunded_minor as expected,
                               coalesce(l.net, 0) as ledger
                        from payments p
                        left join (
                            select e.payment_id,
                                   sum(case lp.direction when 'C' then lp.amount_minor else -lp.amount_minor end) as net,
                                   bool_or(lp.currency <> py.currency) as wrong_currency
                            from ledger_entries e
                            join ledger_postings lp on lp.entry_id = e.id
                            join payments py on py.id = e.payment_id
                            where lp.account = 'merchant_payable' and py.updated_at >= ?
                            group by e.payment_id
                        ) l on l.payment_id = p.id
                        where p.updated_at >= ?
                          and (coalesce(l.net, 0) <> p.captured_minor - p.refunded_minor
                               or coalesce(l.wrong_currency, false))
                        order by p.updated_at
                        """,
                (rs, i) -> new Discrepancy(rs.getObject("id", UUID.class), rs.getString("currency"),
                        rs.getLong("expected"), rs.getLong("ledger")),
                since, since);
    }
}
