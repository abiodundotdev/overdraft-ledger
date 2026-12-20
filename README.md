# overdraft-ledger

A **double-entry ledger microservice for revolving credit lines** (overdrafts) in Java 21 and Spring Boot 3. It handles authorisation holds, captures, fees, repayments and daily interest accrual. Every movement is posted as a balanced, immutable journal entry, so the books always add up and every balance can be proved from its postings.

## Why double entry

A single `balance` column can drift: a bug, a retry or a race silently changes money with no trail. Here each change is a journal entry whose debits must equal its credits, or it is refused. Balances on the credit line are a cached view, updated in the same transaction as the entry, and `/lines/{id}/reconciliation` recomputes them from the postings to prove that the two agree.

## Chart of accounts

| Account | Type | Meaning |
|---|---|---|
| `ASSET:LINE:{id}:PRINCIPAL` | asset | money the customer has drawn |
| `ASSET:LINE:{id}:INTEREST` | asset | interest charged and not yet repaid |
| `ASSET:LINE:{id}:FEES` | asset | fees charged and not yet repaid |
| `ASSET:SETTLEMENT` | asset | the bank's settlement (cash) account |
| `INCOME:INTEREST` | income | interest earned |
| `INCOME:FEES` | income | fees earned |

## Postings

| Event | Debit | Credit |
|---|---|---|
| Hold captured (drawdown) | line principal | settlement |
| Daily interest | line interest | interest income |
| Fee | line fees | fee income |
| Repayment | settlement | line interest, then fees, then principal (one entry, several credits) |

Holds post nothing: they only reserve available credit until the payment settles.

## Lifecycle of a card payment

```mermaid
stateDiagram-v2
    [*] --> ACTIVE: POST /holds (reserves credit)
    ACTIVE --> CAPTURED: capture (posts the drawdown, amount <= hold)
    ACTIVE --> RELEASED: release (reservation returned)
    ACTIVE --> EXPIRED: expiry job (reservation returned)
```

**Available credit** = limit − principal − interest − fees − active holds.

## Design decisions

**Balanced entries, enforced in code and schema.** `JournalEntry` refuses to exist unless debits equal credits and it has at least two postings. Postings must be positive with exactly two decimals (a third decimal throws rather than rounding silently), and the database repeats the rule with `check (amount > 0)`. Entries are never updated or deleted.

**Idempotent by reference.** Every entry has a unique business reference: the payment id for repayments, `hold:{line}:{ref}:capture` for captures, `interest:{line}:{date}` for accrual. A retried request finds its reference and returns the current state without posting twice. Holds are unique per line and reference.

**Interest without lost fractions.** Interest accrues daily on drawn principal (actual/365). Daily amounts are computed to 6 decimal places, whole cents are posted, and the remainder is carried in `accrued_unposted` to the next day. Over a year nothing is lost to rounding, and nothing is over-charged.

**Safe batch job.** The nightly accrual runs each line in its own transaction. A unique `(line_id, accrual_date)` row makes reruns harmless. A line that changes during the run (a repayment landing at the same moment) raises an optimistic lock conflict on that line only; it is counted and picked up on the next run.

**Optimistic locking.** `CreditLine` has a JPA `@Version`, so two concurrent captures can never both spend the same available credit. The loser gets `409 Conflict`.

**Repayment order.** Interest first, then fees, then principal. A repayment above the total owed is refused, rather than leaving an unexplained credit balance.

**Trial balance.** `/ledger/trial-balance` sums debits and credits per account straight from the postings and reports whether the whole ledger balances.

**Schema and operations.** Flyway owns the schema (Hibernate only validates it), with a check constraint that balances never go negative. Actuator health with Kubernetes probes, Prometheus metrics, OpenAPI UI, and RFC 7807 problem details for errors.

## API

| Method | Path | Purpose |
|---|---|---|
| `POST` | `/lines` | Open a credit line (limit, annual rate) |
| `GET` | `/lines/{id}` | Balances and available credit |
| `POST` | `/lines/{id}/holds` | Place an authorisation hold |
| `POST` | `/lines/{id}/holds/{ref}/capture` | Capture a hold (optionally for less) |
| `POST` | `/lines/{id}/holds/{ref}/release` | Release a hold |
| `POST` | `/lines/{id}/fees` | Charge a fee |
| `POST` | `/lines/{id}/repayments` | Apply a repayment |
| `GET` | `/lines/{id}/statement` | Journal entries for the line |
| `GET` | `/lines/{id}/reconciliation` | Cached balances vs ledger |
| `GET` | `/ledger/trial-balance` | Debits and credits per account |
| `POST` | `/jobs/interest-accrual?date=` | Run accrual for a date |

```bash
curl -X POST localhost:8080/lines -H 'Content-Type: application/json' \
  -d '{"customerId":"cus-9","currency":"NGN","limit":500000,"annualRate":0.30}'
curl -X POST localhost:8080/lines/<id>/holds -H 'Content-Type: application/json' \
  -d '{"reference":"auth-77","amount":30000,"ttlMinutes":10080}'
```


## Kafka

| Topic | Direction | Key | Events |
|---|---|---|---|
| `card.authorisations` | consumed | credit line id | `AUTHORISE`, `CAPTURE`, `RELEASE` from the card processor |
| `ledger.entries-posted` | produced (outbox) | credit line id | `EntryPosted` with every posting, for statements, data warehouse and reconciliation |
| `card.authorisations.DLT` | produced on failure | credit line id | unreadable events and unknown lines |

Card events are idempotent on the hold reference, so a redelivered authorisation or capture changes nothing. A decline (not enough credit) is a normal outcome: it is counted in `ledger.card_events{outcome="declined"}` and committed, not retried. Each journal entry and its outbox event are written in one transaction; the relay publishes them in order, keyed by line, so consumers see a line's entries in the order they were posted.

## Concurrency control

| Race | Protection |
|---|---|
| Two holds or captures on one line both spend the same available credit | **Mutual exclusion per line:** every money movement loads the line with `SELECT ... FOR UPDATE`, so operations on one line run one at a time while different lines run in parallel. |
| A write path that skips the lock | `@Version` optimistic locking on the line as a second guard (`409` from the API). |
| The nightly accrual and a repayment on the same line | The accrual takes the same row lock per line, in its own transaction. |
| A retried payment, capture or accrual | Unique journal reference; unique `(line_id, accrual_date)`; unique `(line_id, reference)` for holds. |

`ConcurrencyAndKafkaTest` fires 10 parallel holds of 15,000 at a 100,000 line and asserts that exactly 6 succeed and 10,000 stays available.

## Observability

| Signal | How |
|---|---|
| Traces | OpenTelemetry, exported over OTLP to the collector and on to Jaeger. Micrometer Tracing bridges Spring to OpenTelemetry, and Spring Kafka observation puts the trace context in Kafka headers, so one trace follows a request from HTTP through the outbox to the consumer. |
| Metrics | Micrometer: HTTP latency histograms, JVM, connection pool, Kafka client and the business counters listed above, scraped by Prometheus at `/actuator/prometheus`. |
| Logs | Structured JSON (Elastic Common Schema) with `traceId` and `spanId` on every line. |
| Health | Actuator liveness and readiness groups, used by the Kubernetes probes. |

## Production readiness

- **Graceful shutdown:** in-flight requests and messages finish before the process stops; consumers commit and leave the group cleanly.
- **Containers:** multi-stage Dockerfile, non-root user, read-only root filesystem, all Linux capabilities dropped.
- **Kubernetes:** Deployment with liveness and readiness probes, resource requests and limits, a PodDisruptionBudget, and a HorizontalPodAutoscaler (`deploy/k8s`).
- **Configuration:** everything environment-specific comes from environment variables or a Secret; nothing sensitive is committed.
- **Database migrations:** Flyway, versioned SQL in `src/main/resources/db/migration`; Hibernate only validates.
- **CI:** build and test on every push and pull request, Docker image build, CodeQL code scanning, and Dependabot for dependency, Action and base-image updates.
- **Repository hygiene:** `SECURITY.md`, `CHANGELOG.md`, `Makefile`, `.editorconfig`, `.dockerignore`, MIT licence.

## Run it

```bash
make up        # or: docker compose up --build
```

| Service | Address |
|---|---|
| This service | http://localhost:8080 (OpenAPI UI at `/swagger-ui.html`) |
| Kafka (from the host) | localhost:9094 |
| Kafka UI | http://localhost:8090 |
| Jaeger (traces) | http://localhost:16686 |
| Prometheus (metrics) | http://localhost:9090 |

Compose also starts PostgreSQL where the service needs it, creates the Kafka topics with 6 partitions each, and runs an OpenTelemetry collector.

```bash
./gradlew build   # compile and run all tests
```

## Tests

- **Ledger rules:** balanced entries accepted; unbalanced, one-sided, zero and three-decimal postings refused.
- **Concurrency and Kafka (`ConcurrencyAndKafkaTest`):** 10 parallel holds against one limit; card events applied once when redelivered, with declines as outcomes; posted entries published keyed by line.
- **API** (Spring Boot test, H2 in PostgreSQL mode, real Flyway migration, fixed clock): hold, capture for less than the hold, release, and over-limit holds; daily accrual with fractions carried and reruns skipped; repayment order interest, then fees, then principal; duplicate and over-payment handling; statement entries, a balanced trial balance, and line balances that match the ledger.

## Licence

MIT
