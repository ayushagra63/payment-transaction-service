# Payment Transaction Service

A card payment service built the way production payment systems are: exact money arithmetic, a
strict payment state machine, an append-only audit trail, and PCI-aware card handling — with
idempotent APIs, a transactional outbox to Kafka, a double-entry ledger and ML fraud scoring on the
roadmap.

**Stack:** Java 21 · Spring Boot 4 · PostgreSQL 16 · Flyway · Kafka · Testcontainers · (Resilience4j, ONNX Runtime, Spring AI — upcoming)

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
| `POST` | `/v1/webhook-endpoints` | Register an HTTPS endpoint for this merchant's events (returns the signing secret once) |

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

How it works: one atomic `INSERT … ON CONFLICT` on `(merchant_id, idempotency_key)` makes PostgreSQL
the referee, so of N concurrent requests exactly one runs (a test fires 50 in parallel over real HTTP:
one `201`, the rest `409`, one payment row). The request is fingerprinted as SHA-256 of method, path
and *canonical* JSON (sorted keys, no whitespace), so a client re-serializing its retry is still a
replay. A lease (30 s) lets a retry take over a key whose owner crashed mid-request.

```bash
curl -s localhost:8080/v1/payments -H 'Content-Type: application/json' -d '{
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

Verify the **raw** body before parsing it, reject timestamps older than five minutes, and answer `2xx`
quickly. Non-`2xx` responses are retried (0.5 s, 1 s, 2 s), then the event goes to `payments.events.DLT`.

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
# or
docker compose up -d && ./mvnw spring-boot:run
```

## Roadmap

- [x] Core domain: money, state machine, audit trail, PCI-aware card handling
- [x] Idempotency keys (request fingerprint, response replay, concurrent-request handling)
- [x] Transactional outbox → Kafka, HMAC-signed webhooks, dead-letter topic
- [ ] Double-entry ledger and reconciliation
- [ ] API-key auth per merchant, card vault tokenization, rate limiting
- [ ] Acquirer resilience: timeouts, circuit breaker, decline-code-aware retry
- [ ] ML fraud scoring (ONNX) with explainable reasons
- [ ] MCP server for natural-language payment operations
- [ ] OpenTelemetry, Prometheus/Grafana, CI pipeline, load tests
