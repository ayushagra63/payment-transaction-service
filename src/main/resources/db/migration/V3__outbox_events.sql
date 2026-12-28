-- Transactional outbox: a row is written in the SAME transaction as the payment change it describes,
-- so "payment changed" and "event will be published" are saved together or not at all. A background
-- publisher sends unpublished rows to Kafka and marks them.

create table outbox_events (
    -- Publish order. Not the UUIDv7 id: v7 ids are random within one millisecond, so two events written
    -- in the same millisecond could sort the wrong way round.
    seq           bigint        generated always as identity primary key,
    id            uuid          not null unique,   -- event id; also the CloudEvents id consumers dedupe on
    aggregate_id  uuid          not null,          -- payment id; used as the Kafka key (keeps per-payment order)
    event_type    varchar(96)   not null,
    -- text, not jsonb: jsonb re-orders keys and drops whitespace; we publish the exact bytes we stored.
    payload       text          not null,
    created_at    timestamptz   not null,
    published_at  timestamptz,
    attempts      integer       not null default 0,
    last_error    varchar(512)
);

-- Partial indexes: the publisher only ever scans unpublished rows, cleanup only published ones.
create index outbox_events_unpublished_idx on outbox_events (seq) where published_at is null;
create index outbox_events_published_idx on outbox_events (published_at) where published_at is not null;
