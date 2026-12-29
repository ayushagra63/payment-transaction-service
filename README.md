# Payment Transaction Service

A card payment service built the way production payment systems are: exact money arithmetic, a
strict payment state machine, an append-only audit trail, and PCI-aware card handling — with
idempotent APIs, a transactional outbox to Kafka, a double-entry ledger, a resilient acquirer
client, and per-merchant API keys, rate limits and encrypted secrets — with ML fraud scoring on the roadmap.

**Stack:** Java 21 · Spring Boot 4 · PostgreSQL 16 · Flyway · Kafka · Resilience4j · Testcontainers · (ONNX Runtime, Spring AI — upcoming)

## Payment lifecycle

```mermaid
stateDiagram-v2
    [*] --> PENDING
    PENDING --> AUTHORIZED: issuer approves (00)
    PENDING --> DECLINED: hard decline (05, 51, 54, 59)
    PENDING --> FAILED: soft failure (91, 96)
    AUTHORIZED --> CAPTURED: capture (full or partial)
    AUTHORIZED --> VOIDED: void
    CAPTURED --> PARTIALLY_REFUNDED: partial refund
    CAPTURED --> REFUNDED: full refund
    PARTIALLY_REFUNDED --> PARTIALLY_REFUNDED: partial refund
    PARTIALLY_REFUNDED --> REFUNDED: remaining refund
```

## Design decisions

| Decision | Why |
|---|---|
| Money as `BIGINT` minor units + ISO 4217 code | Floating point cannot represent 0.10 exactly; minor units keep sums exact. Currency fraction digits (JPY 0, USD 2, KWD 3) are respected. |
| PENDING row committed **before** calling the network | No DB transaction is held open across a network call, and a crash mid-call leaves evidence for a recovery job instead of an unknown charge. |
| Capture / void / refund take a row lock (`SELECT … FOR UPDATE`) | Serializes follow-ups on one payment so two concurrent refunds cannot both pass the "≤ refundable" check (covered by a concurrency test). |
| DB `CHECK` constraints mirror domain rules | `captured ≤ authorized`, `refunded ≤ captured` — a last line of defence even if application code has a bug. |
| Only brand, BIN, last 4 and expiry are stored | The full card number and CVC never touch the database or logs (tested by scanning every row). |
| Hard declines vs soft failures | ISO 8583 codes split into "issuer said no" (DECLINED, don't retry) and "issuer unreachable" (FAILED, retryable). |
| UUIDv7 primary keys | Time-ordered ids append to the B-tree instead of random inserts. |
| RFC 9457 `application/problem+json` errors with a stable `code` | Clients branch on `code`, not on message text. |
| Transactional outbox instead of publishing from the request | The event row is written in the same transaction as the payment change, so a crash can never leave "charged but never announced" (or the reverse). `Propagation.MANDATORY` makes writing it outside a transaction an error. |
| One outbox publisher at a time (PostgreSQL advisory lock), ordered by an identity column | `FOR UPDATE SKIP LOCKED` lets two instances publish one payment's events out of order. UUIDv7 ids are random within a millisecond, so a separate `seq` column defines the order. |
| Kafka key = payment id, idempotent producer, `acks=all` | All events of one payment share a partition, so consumers see them in order; broker-side dedup of producer retries; no loss if a leader dies. |
| CloudEvents 1.0 envelope | Vendor-neutral `id` / `type` / `subject`; consumers dedupe on `id`. Event payloads contain no card data. |
| Webhooks signed per the Standard Webhooks spec | Receivers can use any off-the-shelf verifier; the signed timestamp blocks replays. Tested against the spec's published reference signature. |
| Inbox table + dead-letter topic | Kafka is at-least-once, so `(event, endpoint)` deliveries are recorded and duplicates skipped. A failing endpoint is retried with backoff, then the event is parked on `payments.events.DLT` — while that merchant's healthy endpoints still receive it exactly once. |
| Double-entry ledger written in the payment's transaction | Capture and refund each post a balanced journal entry next to the event and outbox row, so the books can never disagree with the payment. A `switch` expression over event types makes a new type fail to compile until someone decides whether it moves money. |
| Ledger balance and immutability enforced by the database | A deferred constraint trigger rejects any entry whose debits ≠ credits (or that mixes currencies) at commit; row and `TRUNCATE` triggers make both tables append-only — mistakes are fixed with a reversing entry. |
| Reconciliation job | Hourly, compares `captured − refunded` on each recently changed payment with its `merchant_payable` postings and logs every mismatch (e.g. a hand-edited row). |
| Retry only soft decline codes | 91/96 mean "not processed", so retrying cannot charge twice. Hard declines are never retried (networks fine merchants for it), and timeouts/errors are never retried because the outcome is unknown. |
| Circuit breaker that ignores hard declines | "Insufficient funds" is a healthy acquirer answering quickly; only soft codes, timeouts and errors count, so a burst of declines can't cut every merchant off. |
| API keys stored as SHA-256 hashes, looked up on every request | A database leak yields no usable keys. A slow password hash is unnecessary because keys are 256 random bits, not guessable passwords. No cache, so revoking a key takes effect on the very next request. |
| One identical `401` for a missing, unknown, malformed or revoked key | The response never reveals which keys exist. Only `/v1` is protected; health and docs stay open. |
| Filters run authenticate → rate limit → idempotency | Idempotency keys are scoped to the authenticated merchant, and a `401`/`429` never reaches the idempotency table, so it cannot burn a key. |
| Per-merchant rate limit (Resilience4j `RateLimiter`, already a dependency) | One merchant's burst or runaway retry loop cannot starve the others. Limiters exist only for authenticated merchants, so their number stays bounded. In memory per instance — a shared limit across instances would need Redis. |
| Webhook secrets encrypted with AES-256-GCM | They cannot be hashed (each delivery needs the original to sign), so they are encrypted with a random nonce per value. The row id is bound in as associated data, so a ciphertext copied onto another row fails to decrypt. The app refuses to start without a valid key. |
| Existing secrets encrypted by a Java Flyway migration | `V7__EncryptWebhookSecrets` needs the key, so it is a Spring bean; it encrypts every row and drops the plaintext column in one transaction. |
| Responses marked `Cache-Control: no-store` are never stored for idempotent replay | They carry a secret (a new API key or webhook secret); storing them would keep that secret in plaintext for 24 h. |
| SSRF guard inside the webhook client's DNS resolver | Endpoints must resolve to public addresses only (no loopback, RFC 1918, link-local/cloud metadata, CGNAT, ULA, or IPv4 hidden in IPv6). Checked at registration for a friendly `400`, and again on every connection, because DNS can be changed after registration (DNS rebinding). The JDK `HttpClient` has no resolver hook, so delivery uses Apache HttpClient 5. |
| `Retry(CircuitBreaker(TimeLimiter(call)))` | Each attempt is timed and counted; an open breaker stops retries at once. Thresholds are YAML, the decline-code rules are Java (`ResilientAcquirerGateway`). |

## API

| Method | Path | Description |
|---|---|---|
| `POST` | `/v1/payments` | Authorize (set `"capture": true` to also capture) |
| `GET` | `/v1/payments/{id}` | Fetch a payment |
| `POST` | `/v1/payments/{id}/capture` | Capture all or part of the authorization |
| `POST` | `/v1/payments/{id}/void` | Release an uncaptured authorization |
| `POST` | `/v1/payments/{id}/refunds` | Refund all or part of the captured amount |
| `GET` | `/v1/payments/{id}/refunds` | List refunds |
| `GET` | `/v1/payments/{id}/events` | Audit trail, oldest first |
| `GET` | `/v1/payments/{id}/ledger` | Ledger entries (balanced debit/credit postings) for a payment |
| `GET` | `/v1/ledger/balances` | This merchant's balance per account and currency |
| `POST` | `/v1/webhook-endpoints` | Register an HTTPS endpoint for this merchant's events (returns the signing secret once) |
| `POST` | `/v1/api-keys` | Create another API key for this merchant (returned once) |
| `DELETE` | `/v1/api-keys/{id}` | Revoke one of this merchant's keys |

Every `/v1` request needs `Authorization: Bearer <api key>`. To rotate a key without downtime: create a new
one, deploy it, then revoke the old one. Each merchant may send 100 requests per second; beyond that the
answer is `429 rate_limited` with `Retry-After`.

Interactive docs at `/docs` once running.

### Idempotent retries

Send an `Idempotency-Key` header (any unique string, e.g. a UUID) on any `POST`. A network timeout
can then be retried safely — the customer is charged once.

| Situation | Response |
|---|---|
| First use of the key | Request runs; response stored for 24 h |
| Same key, same request, already finished | Stored response replayed, plus `Idempotent-Replayed: true` |
| Same key, same request, still running | `409` `idempotency_request_in_progress` + `Retry-After: 1` |
| Same key, **different** request | `422` `idempotency_key_reused` |
| Request failed validation (`400`), was throttled (`429`) or hit a server error (`5xx`) | Key released — fix and retry with the same key |
| Request was not authenticated (`401`) | Never reaches the idempotency check; the key is untouched |
| Response contains a secret (new API key, webhook secret) | Not stored; a retry creates a new one |

How it works: one atomic `INSERT … ON CONFLICT` on `(merchant_id, idempotency_key)` makes PostgreSQL
the referee, so of N concurrent requests exactly one runs (a test fires 50 in parallel over real HTTP:
one `201`, the rest `409`, one payment row). The request is fingerprinted as SHA-256 of method, path
and *canonical* JSON (sorted keys, no whitespace), so a client re-serializing its retry is still a
replay. A lease (30 s) lets a retry take over a key whose owner crashed mid-request.

```bash
API_KEY=sk_local_development_key_not_for_production_use    # local development key (see Running)
curl -s localhost:8080/v1/payments -H "Authorization: Bearer $API_KEY" \
  -H 'Content-Type: application/json' -d '{
  "amount": {"value": 1999, "currency": "USD"},
  "card":   {"number": "4242424242424242", "expMonth": 12, "expYear": 2031, "cvc": "123"},
  "capture": true,
  "reference": "order-1001"
}'
```

### Events and webhooks

Every change to a payment is published to the Kafka topic `payments.events` as a
[CloudEvents](https://cloudevents.io) JSON message, keyed by payment id:

```json
{"specversion": "1.0", "id": "019b…", "source": "/payment-transaction-service",
 "type": "io.github.ayushagra63.payment.captured", "subject": "<payment id>", "time": "2026-…Z",
 "datacontenttype": "application/json",
 "data": {"paymentId": "…", "merchantId": "mch_demo", "merchantReference": "order-1001", "event": "CAPTURED",
          "status": "CAPTURED", "amount": {"value": 1999, "currency": "USD"}, "detail": null}}
```

The same message is POSTed to each of the merchant's registered endpoints with
[Standard Webhooks](https://www.standardwebhooks.com) headers:

```
webhook-id:        <event id — dedupe on this>
webhook-timestamp: <unix seconds>
webhook-signature: v1,<base64 HMAC-SHA256(secret, id + "." + timestamp + "." + raw body)>
```

Verifying on the receiver (any Standard Webhooks library works; by hand in Java):

```java
boolean ok = WebhookSigner.verify(secret, headers.get("webhook-id"), headers.get("webhook-timestamp"),
        rawBody, headers.get("webhook-signature"), Instant.now(), Duration.ofMinutes(5));
```

Endpoint URLs must use HTTPS and resolve to a public internet address. Verify the **raw** body before parsing it, reject timestamps older than five minutes, and answer `2xx`
quickly. Non-`2xx` responses are retried (0.5 s, 1 s, 2 s), then the event goes to `payments.events.DLT`.

### Ledger

Each money movement is a journal entry whose postings sum to zero:

| Event | Debit | Credit |
|---|---|---|
| Capture | `acquirer_receivable` (asset: the acquirer owes us) | `merchant_payable` (liability: we owe the merchant) |
| Refund | `merchant_payable` | `acquirer_receivable` |

Authorizations, voids, declines and failures move no money and post nothing. Balances are reported on the
account's normal side, so `merchant_payable` is simply "what we owe this merchant". Settlement from the
acquirer, fees and payouts are out of scope.

### When the acquirer misbehaves

| Situation | Authorization | Capture / void / refund |
|---|---|---|
| Hard decline (05, 51, 54, 59) | `DECLINED`, one call, no retry | `502 acquirer_error` |
| Soft code (91, 96) | retried twice (100 ms, 200 ms), then `FAILED` | retried twice, then `502 acquirer_error` |
| No answer within 2 s, or an error | `FAILED` (96), not retried | `503 acquirer_unavailable`, not retried |
| Circuit open (≥ 50 % of the last 20 calls failed) | `FAILED` (91) without calling the acquirer | `503 acquirer_unavailable` + `Retry-After` |

A `503` rolls back and releases the idempotency key, so the client retries the same request with the same
key. **Known limit:** after a timeout on a capture or refund the acquirer may still have processed it; a
real deployment reconciles against the acquirer's settlement file to catch that, which is not modelled here.

### Test cards (simulated acquirer)

| Number | Outcome |
|---|---|
| `4242 4242 4242 4242` | Approved |
| `4000 0000 0000 0002` | 05 — do not honor |
| `4000 0000 0000 9995` | 51 — insufficient funds |
| `4000 0000 0000 0069` | 54 — expired card |
| `4100 0000 0000 0019` | 59 — suspected fraud |
| `4000 0000 0000 0119` | 91 — issuer unavailable (soft failure) |

## Running

Requires JDK 21+ and Docker.

```bash
./mvnw test                     # unit + integration tests (Testcontainers starts PostgreSQL and Kafka)
./mvnw spring-boot:test-run     # run locally against throwaway PostgreSQL and Kafka containers
```

`spring-boot:test-run` uses the development settings in `src/test/resources/application.properties`,
including the API key `sk_local_development_key_not_for_production_use` for merchant `mch_demo`.
To run against `docker compose` instead, provide the keys yourself:

```bash
docker compose up -d
export PAYMENTS_ENCRYPTION_KEY=$(openssl rand -base64 32)      # keep it: it decrypts stored webhook secrets
export BOOTSTRAP_MERCHANT_ID=mch_demo BOOTSTRAP_API_KEY=sk_$(openssl rand -hex 32)
./mvnw spring-boot:run
```

## Roadmap

- [x] Core domain: money, state machine, audit trail, PCI-aware card handling
- [x] Idempotency keys (request fingerprint, response replay, concurrent-request handling)
- [x] Transactional outbox → Kafka, HMAC-signed webhooks, dead-letter topic
- [x] Double-entry ledger and reconciliation
- [x] API-key auth per merchant, per-merchant rate limiting, encrypted webhook secrets, SSRF guard
- [ ] Card vault tokenization
- [x] Acquirer resilience: timeouts, circuit breaker, decline-code-aware retry
- [ ] ML fraud scoring (ONNX) with explainable reasons
- [ ] MCP server for natural-language payment operations
- [ ] OpenTelemetry, Prometheus/Grafana, CI pipeline, load tests

## License

MIT — see [LICENSE](LICENSE).
