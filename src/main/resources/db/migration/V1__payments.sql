-- Core payment tables. Money is stored as BIGINT minor units (cents), never FLOAT.
-- Card data: only brand, BIN, last 4 and expiry. The full card number and CVC are never stored.

create table payments (
    id                  uuid         primary key,
    merchant_id         varchar(64)  not null,
    merchant_reference  varchar(128),
    status              varchar(32)  not null,
    currency            varchar(3)   not null,
    amount_minor        bigint       not null check (amount_minor > 0),
    authorized_minor    bigint       not null default 0 check (authorized_minor >= 0),
    captured_minor      bigint       not null default 0 check (captured_minor >= 0),
    refunded_minor      bigint       not null default 0 check (refunded_minor >= 0),
    card_brand          varchar(16)  not null,
    card_bin            varchar(8)   not null,
    card_last4          varchar(4)   not null,
    card_exp_month      integer      not null check (card_exp_month between 1 and 12),
    card_exp_year       integer      not null,
    decline_code        varchar(8),
    decline_reason      varchar(128),
    acquirer_reference  varchar(64),
    version             bigint       not null default 0,
    created_at          timestamptz  not null,
    updated_at          timestamptz  not null,
    -- Last line of defence: even a bug in application code cannot over-capture or over-refund.
    constraint payments_captured_within_authorized check (captured_minor <= authorized_minor),
    constraint payments_refunded_within_captured   check (refunded_minor <= captured_minor),
    constraint payments_status_valid check (status in
        ('PENDING','AUTHORIZED','DECLINED','FAILED','CAPTURED','PARTIALLY_REFUNDED','REFUNDED','VOIDED'))
);

create index payments_merchant_created_idx on payments (merchant_id, created_at desc);
-- Partial index: lets a recovery job find stuck PENDING payments without scanning the table.
create index payments_pending_idx on payments (created_at) where status = 'PENDING';

create table refunds (
    id                  uuid         primary key,
    payment_id          uuid         not null references payments (id),
    amount_minor        bigint       not null check (amount_minor > 0),
    currency            varchar(3)   not null,
    reason              varchar(255),
    acquirer_reference  varchar(64),
    created_at          timestamptz  not null
);

create index refunds_payment_idx on refunds (payment_id, created_at);

-- Append-only audit trail.
create table payment_events (
    id            uuid         primary key,
    payment_id    uuid         not null references payments (id),
    type          varchar(48)  not null,
    amount_minor  bigint,
    currency      varchar(3),
    status_after  varchar(32)  not null,
    detail        varchar(255),
    created_at    timestamptz  not null
);

create index payment_events_payment_idx on payment_events (payment_id, created_at, id);
