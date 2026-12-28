-- Idempotency keys: one row per (merchant, key). Lets clients retry a POST safely — the stored
-- response is replayed instead of the operation running twice.

create table idempotency_keys (
    merchant_id            varchar(64)   not null,
    idempotency_key        varchar(255)  not null,
    request_method         varchar(8)    not null,
    request_path           varchar(255)  not null,
    request_hash           varchar(64)   not null,   -- SHA-256 of method + path + canonical JSON body
    status                 varchar(16)   not null check (status in ('IN_PROGRESS', 'COMPLETED')),
    lock_token             uuid          not null,   -- identifies which request currently owns the key
    locked_until           timestamptz,              -- lease: a crashed owner's claim expires
    response_status        integer,
    response_body          text,
    response_content_type  varchar(128),
    response_location      varchar(512),
    created_at             timestamptz   not null,
    expires_at             timestamptz   not null,
    primary key (merchant_id, idempotency_key)
);

create index idempotency_keys_expires_idx on idempotency_keys (expires_at);
