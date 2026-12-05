# 00 — Requirements & Design Decisions (v1 Scope)

> **Status:** v1 is implemented and verified. This document is reconciled with the
> code in `src/main`, the Flyway migrations `V1`–`V6`, and the Testcontainers test
> suites. All configuration values below are the defaults in
> `src/main/resources/application.yml` unless a different source is stated.

## 1. Functional Requirements

* **Job Types & Triggers:** One-off jobs (immediate or delayed) and recurring cron
  jobs, submitted through the REST API. Cron ticks are materialized by the elected
  leader; one-off jobs can also be triggered on demand. Execution targets are
  registered `JobHandler` Spring beans (see §6), not outbound HTTP callbacks.
* **DAG Workflows & Dependencies:** Parent-only ID references
  (`dependsOn: [jobIds]`) for one-off workflows in v1. The scheduler asynchronously
  validates graphs, invalidates definitions on `CYCLE_DETECTED`,
  `MISSING_DEPENDENCY`, or `INVALID_DEPENDENCY_TYPE`, and propagates upstream
  failures/cancellations as `UPSTREAM_FAILED` / `UPSTREAM_CANCELLED`. Runs execute
  independently and never mutate their parents.
* **Priority & Rate Limiting:** Priority tiers (`HIGH`, `MEDIUM`, `LOW`) govern
  claim order, with age-based starvation guards. Retry policy is per job
  (`maxRetries`, exponential backoff with jitter, per-attempt timeout). API
  ingestion is protected by a fixed-window, per-owner rate limit
  (**120 requests/minute by default**), with an optional cluster-wide bucket
  (disabled by default with a limit of `0`).
* **Reliability & Dead-Letter Handling:** Automatic retries with capped
  exponential backoff, handler timeouts, worker heartbeats, stale-lease
  reassignment, and a terminal `FAILED` state used as the dead-letter queue (DLQ).
  Replay is explicit and audited.
* **Idempotency & Execution Semantics:** A caller-supplied `Idempotency-Key` is
  unique per `(owner_id, idempotency_key)`; same key + same body returns the
  original job, same key + different body returns `409 Conflict`, and an in-flight
  duplicate also returns `409`. Each run has a system-generated `run_id`, with
  `UNIQUE(job_id, scheduled_for)` protecting cron ticks. Delivery is
  **at-least-once**; handlers receive the run identity so downstream systems can
  deduplicate.
* **Security & Observability:** Stateless JWT-secured REST API, owner scoping with
  an `ADMIN` bypass, run/DLQ inspection, RFC 9457 errors, and operational metrics
  via Spring Boot Actuator and Prometheus. springdoc OpenAPI endpoints
  (`/v3/api-docs`, `/swagger-ui/**`) are available; Grafana dashboards are not
  bundled in v1.
* **Explicitly Out of Scope (v1):** Cron-to-cron or cron-to-one-off dependency
  workflows, mid-flight cancellation of `RUNNING` runs, external brokers (Kafka,
  Redis, etc.), outbound webhook/HTTP callbacks, per-job-type outbound pacing,
  Grafana dashboards, deep historical BI/analytics, and distributed two-phase
  commit across external services.

---

## 2. Non-Functional / System Requirements

* **Consistency over Execution Latency:** Jobs are durably persisted before the
  API acknowledges (`201 Created` for a one-off without dependencies, `202
  Accepted` for cron/DAG work). Claiming is a short `SELECT ... FOR UPDATE OF r
  SKIP LOCKED` transaction that commits ownership and lease fields **before** any
  handler runs.
* **High Throughput & Burst Absorption:** Java 21 virtual threads keep handler
  execution off the claim/connection path, while PostgreSQL remains the queue.
  The repository's repeatable load test verifies a **120-job burst** ingested by
  **12 concurrent threads**, then claimed by **8 concurrent workers** (batch size
  **5**, lease **30s**) with no duplicate claims, no double attempts, and no
  leaked leases. v1 does **not** claim a jobs/sec SLA: throughput depends on
  database capacity, handler cost, and deployment size, and the load test is a
  correctness/concurrency check rather than a wall-clock benchmark.
* **High Availability & Crash Recovery:** The application tier is stateless and can
  run multiple replicas; PostgreSQL remains the stateful dependency. A single
  coordinator lease (`lease-duration` **30s**, renewed every **5s**) gates cron,
  DAG, retry, and stale-lease sweeps. `fencing_token` is monotonic on the lease row
  (incremented on each successful acquisition/renewal); v1 sweeps are gated by
  lease ownership, and passing the token into sweep writes is future work.
  Workers heartbeat every **10s** against a **30s** lease; the leader reclaims
  expired leases, decrements `attempt` so a crash does not consume a user retry,
  and sends exhausted runs to terminal `FAILED`. Graceful worker shutdown drains
  for **20s**; the HTTP server allows **25s**.
* **Uniform Durability with Priority-Aware Ordering:** Every priority is persisted
  and recovered identically. Priority affects only claim order (with starvation
  aging) and retry backoff multipliers; v1 does not weaken durability for
  lower-priority jobs.
* **Resource-Conscious Footprint (Cost):** No external broker or cache. Defaults
  are a HikariCP pool of **20 max / 5 idle**, worker poll interval **250ms**, claim
  batch **10**, and max concurrent runs **10** per worker process (overridable via
  environment variables). This is tuned for a modest local/single-node footprint;
  scale out with more worker replicas rather than a larger in-process pool.
* **Security & Observability:** Stateless JWT authentication (`Authorization:
  Bearer <JWT>`; HS256, secret at least 32 bytes, issuer and expiry enforced),
  owner-scoped data access, structured logs, RFC 9457 problem responses, and
  Actuator health/liveness/readiness plus a Prometheus scrape endpoint.

---

## 3. Key Design Decisions & Trade-Offs

| Decision Area | Choice | Rationale |
| :--- | :--- | :--- |
| **Dependency Referencing** | Parent-only IDs (`dependsOn: [jobIds]`), one-off workflows only | Decouples parent jobs from downstream lists and avoids cross-schedule ambiguity on cron jobs; invalid graphs become `INVALID` jobs with terminal `FAILED` runs. |
| **Execution State Model** | Stateless workers + bounded JSONB payloads (64 KiB) | Avoids in-memory handoffs and removes the need for an external payload broker in v1. |
| **Priority vs. Retries** | Priority governs claim order and backoff multiplier; policy is per job | Decouples urgency from tolerance: a low-priority batch job may need many retries, while a high-priority OTP job expires quickly. |
| **Submission vs. Execution Idempotency** | Caller `Idempotency-Key` + system-generated `run_id` | Prevents duplicate job creation when a network drops before the client receives `jobId`, while tracking discrete run attempts. |
| **Queue Implementation** | PostgreSQL `job_runs` + `SKIP LOCKED` claiming | One source of truth, transactional ownership, and no extra infrastructure in v1. |
| **Rate Limiting** | PostgreSQL fixed-window counters keyed by owner (and optional global) | Survives restarts and works across replicas without Redis; a rejected request still consumes its window budget. |
| **Pagination** | Opaque keyset cursors on `(created_at DESC, id DESC)` | Stable pages under concurrent inserts, no deep `OFFSET` scans; `limit` default 20, max 100. |
| **DLQ Replay** | Fenced `FAILED → PENDING` reset + immutable `job_run_replays` audit | Operators can retry transient failures without losing the prior failure/attempt history or duplicating a concurrent replay. |
| **Transactionality & Semantics** | ACID DB state + at-least-once execution with `run_id` | Database rollbacks cannot undo external work; passing `run_id` allows target services to deduplicate safely. |

---

## 4. Implemented v1 Configuration (Source of Truth)

### 4.1 Schema (Flyway `V1`–`V6`)

| Migration | Contents |
| :--- | :--- |
| `V1__create_jobs_and_dependencies.sql` | `jobs`, `job_dependencies`; owner/idempotency uniqueness, 64 KiB payload guard, schedule/priority/status constraints, parent lookup and owner pagination indexes. |
| `V2__create_scheduler_leader_lease.sql` | Singleton `scheduler_leader_lease` row with `fencing_token` (starts at 1). |
| `V3__create_job_runs.sql` | `job_runs`; `UNIQUE(job_id, scheduled_for)`, canonical run statuses, pending-poll, active-lease, and per-job history indexes. |
| `V4__scheduler_indexes.sql` | Partial indexes for `RETRY_WAIT`, `WAITING_DEPS`, and active cron discovery. |
| `V5__add_worker_heartbeat.sql` | `job_runs.heartbeat_at` plus a partial `(claimed_by_instance, lease_expires_at)` index for heartbeat/owner fencing. |
| `V6__api_rate_limits_and_dlq_replay.sql` | `rate_limit_buckets`, `job_run_replays`, DLQ keyset index (`status = 'FAILED'`), and per-job run-page index. |

Canonical run statuses: `WAITING_DEPS`, `PENDING`, `RUNNING`, `RETRY_WAIT`,
`SUCCEEDED`, `FAILED`, `CANCELLED`.

### 4.2 Defaults and Bounds

| Area | Implemented v1 value |
| :--- | :--- |
| HTTP server | Port `8080`; graceful shutdown `25s` |
| Database pool | HikariCP max `20`, min idle `5`, connection timeout `30s` |
| Payload / identifiers | JSON payload **≤ 64 KiB (65,536 bytes)**; `jobType` ≤ 64 chars; `cronExpression` ≤ 128 chars; `owner_id`/`idempotency_key` ≤ 128 chars |
| Schedules | `ONE_OFF` uses `runAt` (defaults to now); `CRON` uses a Spring 6-field cron in UTC and may not declare `dependsOn` |
| Retry defaults | `maxRetries=3`, `backoffBaseMs=1000`, `timeoutMs=30000` per attempt |
| Retry backoff | Cap `5m`; jitter `0.2`; priority multipliers `HIGH=1x`, `MEDIUM=2x`, `LOW=4x` |
| Worker | Poll `250ms`; claim batch `10` (capped by concurrency); max concurrent runs `10`; lease `30s`; heartbeat `10s`; shutdown grace `20s` |
| Starvation guards | MEDIUM older than `30s` joins the HIGH tier; LOW older than `60s` joins the MEDIUM tier |
| Scheduler | Lease `30s`; renew every `5s`; sweep every `1s`; cron catch-up cap `100` ticks per job per sweep |
| API rate limit | `120` requests per aligned `1m` window per owner; optional global bucket default `0` (disabled); rejects with `429`, `Retry-After`, and an RFC 9457 body |
| Pagination | Default `limit=20`, maximum `100`; opaque keyset cursor, newest first |
| JWT | HS256, secret ≥ 32 bytes, issuer required, expiry enforced; `sub` = owner, `role=ADMIN` for operator access |
| Metrics | Queue gauges refreshed every `15s`; Actuator exposes `health`, `info`, `prometheus`; probes enabled |

**Test profile overrides (determinism only):** `scheduler.enabled=false`,
`worker.enabled=false`, worker poll `1s`, concurrency `4`, claim batch `4`, lease
`20m`, heartbeat `10m`, rate limiting disabled, queue-metric refresh `1h`. Tests
drive claims/sweeps explicitly and pin the clock.

### 4.3 Verified Behaviour and Limits

* Claiming orders by priority with age-based starvation; the SQL uses
  `FOR UPDATE OF r SKIP LOCKED` and commits `RUNNING`, `attempt + 1`,
  `claimed_by_instance`, `lease_expires_at`, and `heartbeat_at` atomically.
* Heartbeats and outcomes are fenced by
  `status = 'RUNNING' AND claimed_by_instance = :workerId`; a reclaimed worker's
  late write affects zero rows.
* Stale-lease recovery decrements `attempt` (`GREATEST(attempt - 1, 0)`) for
  requeue and records `LEASE_EXPIRED`, `retryable=false` once retries are
  exhausted.
* Cron tick creation is idempotent via `UNIQUE(job_id, scheduled_for)` and
  `ON CONFLICT DO NOTHING`; catch-up is capped but never skips ticks.
* DLQ replay is allowed only for `FAILED` runs with replayable failure codes and a
  non-`CANCELLED`/non-`INVALID` job; the reset clears result/lease fields, restarts
  `attempt` at 0, and inserts an immutable replay audit row.

---

## 5. Verification Evidence

* **Full suite:** `./mvnw -B clean test` (or `.\mvnw.cmd -B clean test`) runs
  **125 automated unit/integration/load tests** against Testcontainers PostgreSQL
  `16-alpine`, with **0 failures / 0 errors** in the verified run.
* **`ApiLoadIntegrationTest`:** 120 one-off jobs burst-ingested through **12**
  concurrent threads, then claimed by **8** concurrent worker identities using
  batch **5** and a **30s** lease. Asserts 120 jobs and 120 runs exist, every run
  is claimed exactly once, each claim is `RUNNING` with `attempt=1` and a lease, and
  after fenced completion there are 120 `SUCCEEDED` runs, 120 `COMPLETED` jobs, and
  zero leaked `claimed_by_instance`/`lease_expires_at` values.
* **`WorkerRunClaimIntegrationTest`:** 60 pending runs claimed by **8** concurrent
  claimers (batch **5**) with no double claims; separate cases verify HIGH before
  MEDIUM before LOW and the 30s/60s starvation promotions.
* **`ApiEndToEndIntegrationTest`:** HTTP idempotent ingestion, idempotency
  conflict, fenced claim/heartbeat, handler failure to DLQ, DLQ inspection, audited
  replay, successful re-execution, and Prometheus/Actuator exposure.
* **Reporting rule:** only the fixed workloads and concurrency levels above are
  asserted. No jobs/sec or latency SLA is claimed because the suite measures
  correctness and safety invariants, not sustained throughput.

---

## 6. v1 Scope vs. Future Work

| Capability | v1 status |
| :--- | :--- |
| Execution target | **In v1:** registered `JobHandler` SPI beans (for example `NO_OP`, `ECHO`, `SIMULATED_FAILURE`, `SIMULATED_SLOW`). **Future:** outbound HTTP/webhook callbacks. |
| Rate limiting | **In v1:** per-owner API ingestion windows plus optional global ingestion window, backed by PostgreSQL. **Future:** per-job-type outbound pacing at the handler boundary. |
| Leader coordination | **In v1:** single-row lease, immediate step-down on renewal failure, graceful release, monotonic `fencing_token`. **Future:** feed the token into sweep writes/consumer fences for hard generation checks. |
| Queue / transport | **In v1:** PostgreSQL queue with `SKIP LOCKED`. **Future:** optional broker adapters (Kafka, Redis) if scale requires them. |
| Observability | **In v1:** Actuator health/liveness/readiness, Prometheus scrape endpoint, queue/leader/worker/idempotency/rate-limit/DLQ metrics. **Future:** bundled Grafana dashboards and alert rules. |
| Cancellation | **In v1:** `cascade=false` refuses to silently mutate parents (`409 Conflict`); `cascade=true` cancels only unstarted upstream/dependent work and reports already-started/completed parents. **Out of scope:** mid-flight cancellation of `RUNNING` handlers. |
| DLQ operations | **In v1:** per-run inspection, owner/admin scoping, replay with audit. **Future:** bulk replay and scheduled replay policies. |
