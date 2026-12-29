-- API keys: merchants authenticate with "Authorization: Bearer sk_...". Only the SHA-256 hash is stored, so
-- a database leak does not leak usable keys. Revoked keys stay for the audit trail.
create table api_keys (
    id           uuid          primary key,
    merchant_id  varchar(64)   not null,
    key_hash     bytea         not null unique,   -- the unique index is also the lookup path
    created_at   timestamptz   not null,
    revoked_at   timestamptz,
    constraint api_keys_hash_is_sha256 check (octet_length(key_hash) = 32)
);

create index api_keys_merchant_idx on api_keys (merchant_id);

-- Webhook signing secrets move to AES-256-GCM encryption. V7 (a Java migration, because it needs the
-- encryption key) encrypts existing rows into this column and then drops the plaintext one.
alter table webhook_endpoints
    add column secret_ciphertext text,
    alter column secret drop not null;
