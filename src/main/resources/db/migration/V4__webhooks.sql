-- Webhooks: merchants register an HTTPS endpoint and receive signed payment events.

create table webhook_endpoints (
    id           uuid           primary key,
    merchant_id  varchar(64)    not null,
    url          varchar(2048)  not null,
    -- Signing must be repeatable, so the secret cannot be hashed like a password. Encrypting it at rest
    -- arrives with the vault (roadmap).
    secret       varchar(64)    not null,
    enabled      boolean        not null default true,
    created_at   timestamptz    not null
);

create index webhook_endpoints_merchant_idx on webhook_endpoints (merchant_id) where enabled;

-- Inbox: one row per (event, endpoint) successfully delivered. Kafka delivers at-least-once, so the same
-- event can arrive twice; this table makes the second arrival a no-op instead of a second webhook.
create table webhook_deliveries (
    event_id         uuid         not null,
    endpoint_id      uuid         not null references webhook_endpoints (id),
    response_status  integer      not null,
    delivered_at     timestamptz  not null,
    primary key (event_id, endpoint_id)
);

create index webhook_deliveries_delivered_idx on webhook_deliveries (delivered_at);
