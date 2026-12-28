-- Double-entry ledger. Every money movement is one journal entry with at least two postings whose debits
-- and credits cancel out, so the books always sum to zero. Written in the SAME transaction as the payment
-- change and its outbox event.
--
-- Accounts (from the platform's point of view):
--   acquirer_receivable  asset      money the acquirer owes us for captured payments (debit-normal)
--   merchant_payable     liability  money we owe the merchant                       (credit-normal)

create table ledger_entries (
    id           uuid         primary key,
    event_id     uuid         not null unique references payment_events (id),  -- one entry per event, at most
    payment_id   uuid         not null references payments (id),
    merchant_id  varchar(64)  not null,
    description  varchar(32)  not null,
    created_at   timestamptz  not null
);

create index ledger_entries_payment_idx on ledger_entries (payment_id, created_at);
create index ledger_entries_merchant_idx on ledger_entries (merchant_id);

create table ledger_postings (
    id            bigint       generated always as identity primary key,
    entry_id      uuid         not null references ledger_entries (id),
    account       varchar(32)  not null check (account in ('acquirer_receivable', 'merchant_payable')),
    direction     char(1)      not null check (direction in ('D', 'C')),
    amount_minor  bigint       not null check (amount_minor > 0),
    currency      varchar(3)   not null
);

create index ledger_postings_entry_idx on ledger_postings (entry_id);

-- Lets the reconciliation job look only at recently changed payments.
create index payments_updated_idx on payments (updated_at);

-- Last line of defence, like the CHECK constraints on payments: even a bug in application code cannot commit
-- an unbalanced entry. The check is DEFERRED to commit time, because an entry and its postings are inserted
-- one row at a time and are only balanced once all of them exist.
create function ledger_assert_balanced(entry uuid) returns void language plpgsql as $$
declare
    postings   integer;
    currencies integer;
    net        bigint;
begin
    select count(*),
           count(distinct currency),
           coalesce(sum(case direction when 'D' then amount_minor else -amount_minor end), 0)
      into postings, currencies, net
      from ledger_postings
     where entry_id = entry;
    if postings < 2 or currencies <> 1 or net <> 0 then
        raise exception 'ledger entry % is unbalanced (postings=%, currencies=%, debits minus credits=%)',
            entry, postings, currencies, net
            using errcode = 'check_violation';
    end if;
end $$;

create function ledger_entries_balanced() returns trigger language plpgsql as $$
begin
    perform ledger_assert_balanced(new.id);
    return null;
end $$;

create function ledger_postings_balanced() returns trigger language plpgsql as $$
begin
    perform ledger_assert_balanced(new.entry_id);
    return null;
end $$;

create constraint trigger ledger_entries_balanced
    after insert on ledger_entries
    deferrable initially deferred
    for each row execute function ledger_entries_balanced();

create constraint trigger ledger_postings_balanced
    after insert on ledger_postings
    deferrable initially deferred
    for each row execute function ledger_postings_balanced();

-- Append-only: a mistake is corrected with a new, reversing entry, never by editing history.
create function ledger_reject_change() returns trigger language plpgsql as $$
begin
    raise exception '% is append-only: % is not allowed', tg_table_name, tg_op
        using errcode = 'integrity_constraint_violation';
end $$;

create trigger ledger_entries_append_only
    before update or delete on ledger_entries
    for each row execute function ledger_reject_change();

create trigger ledger_postings_append_only
    before update or delete on ledger_postings
    for each row execute function ledger_reject_change();

-- TRUNCATE skips row-level triggers, so it needs its own statement-level guard.
create trigger ledger_entries_no_truncate
    before truncate on ledger_entries
    for each statement execute function ledger_reject_change();

create trigger ledger_postings_no_truncate
    before truncate on ledger_postings
    for each statement execute function ledger_reject_change();
