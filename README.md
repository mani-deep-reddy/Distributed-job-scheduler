# Distributed Job Scheduler

A PostgreSQL-backed distributed job scheduler for **one-off**, **delayed**, and
**cron** jobs, with priority-aware pull workers, parent-only DAG dependencies,
retries with exponential backoff, idempotent ingestion, API rate limiting, and an
audited dead-letter queue (DLQ).

The only stateful dependency is PostgreSQL. There is no Kafka, Redis, or external
broker in v1: the database is the queue, the lock, and the audit log.

- **Requirements and design decisions:** [`docs/requirements.md`](docs/requirements.md)
- **High-level design:** [`docs/hld/`](docs/hld/)
- **Low-level design:** [`docs/lld/`](docs/lld/)

---

## Architecture

```mermaid
flowchart LR
    Client[Client / Operator] -->|JWT + Idempotency-Key| API[Spring Boot API]
    API -->|jobs, dependencies, runs| PG[(PostgreSQL)]

    subgraph SchedulerReplicas[Scheduler replicas]
        Leader[Leader holding scheduler_leader_lease]
        Follower[Follower - no sweeps]
        Leader -->|cron ticks, DAG validation, retry promotion, stale-lease recovery| PG
    end

    subgraph Workers[Worker replicas]
        Worker[Pull worker]
        Worker -->|SELECT ... FOR UPDATE OF r SKIP LOCKED| PG
        Worker -->|fenced heartbeat / completion| PG
        Worker --> Handler[Registered JobHandler SPI]
    end

    PG -->|PENDING / due RETRY_WAIT runs| Worker
```

### How a run flows

1. **Ingestion** — `POST /jobs` validates the request, applies defaults, and writes
   the job and (for one-off jobs) its initial run in one transaction. `Idempotency-Key`
   is unique per `(owner_id, idempotency_key)`, so a retried POST returns the original
   job instead of creating a duplicate.
2. **Scheduling** — the elected leader runs short, repeatable sweeps: it materializes
   cron ticks, validates parent-only DAGs, promotes due retries, and recovers expired
   worker leases. Non-leaders never sweep.
3. **Claiming** — workers pull due runs ordered by priority (`HIGH > MEDIUM > LOW`)
   with age-based starvation guards. A short `SKIP LOCKED` transaction commits
   `RUNNING`, the owning worker, `attempt + 1`, and the lease **before** any handler
   code executes.
4. **Execution** — the worker runs the registered `JobHandler` on a Java 21 virtual
   thread. A heartbeat renews the lease; completion and heartbeat writes are fenced
   by `status = 'RUNNING' AND claimed_by_instance = :workerId`.
5. **Outcome** — success completes the run (and job, for one-offs). Retryable failures
   move to `RETRY_WAIT` with capped, jittered exponential backoff. Exhausted or
   non-retryable failures become terminal `FAILED` runs, which are the DLQ and can be
   replayed with an audit record.

### Safety invariants

- **PostgreSQL is the single source of truth.** Ownership, attempts, leases, and
  results are committed transactionally.
- **One leader at a time.** Leadership is a conditional update on a singleton lease
  row with a monotonic `fencing_token`; any renewal failure steps the node down
  immediately. v1 gates sweeps by lease ownership (token-scoped sweep writes are
  future work).
- **Fenced writes.** A reclaimed worker's late heartbeat or completion affects zero
  rows, so it cannot overwrite a newer attempt.
- **Crash recovery does not consume retries.** Reclaiming an expired lease decrements
  `attempt` with `GREATEST(attempt - 1, 0)` before requeueing.
- **At-least-once delivery.** Handlers receive the `runId` in `JobExecutionContext`
  so downstream effects can be deduplicated.
- **RFC 9457 errors.** All 4xx/5xx responses are `application/problem+json`;
  `429` responses include `Retry-After`.

---

## Quickstart

### Prerequisites

- **JDK 21**
- **PostgreSQL 16** (or Docker)
- **Docker** for the Testcontainers integration/load tests
- No local Maven install required — the wrapper downloads Maven 3.9.9

### 1. Start PostgreSQL

```bash
docker run --name job-scheduler-db \
  -e POSTGRES_PASSWORD=postgres \
  -e POSTGRES_DB=job_scheduler \
  -p 5432:5432 \
  -d postgres:16-alpine
```

The defaults in `src/main/resources/application.yml` already match this container
(`jdbc:postgresql://localhost:5432/job_scheduler`, user/password `postgres`).
Flyway applies `V1`–`V6` automatically on startup.

### 2. Configure a JWT secret

The API requires a stateless HS256 JWT (`Authorization: Bearer <token>`). The secret
must decode to at least 32 bytes. A raw string containing non-base64 characters is
used as-is; otherwise it is interpreted as base64.

**PowerShell**

```powershell
$env:JWT_SECRET = "local-dev-only!secret#change-me-32-bytes-min"
$env:DB_URL = "jdbc:postgresql://localhost:5432/job_scheduler"
.\mvnw.cmd spring-boot:run
```

**Bash**

```bash
export JWT_SECRET='local-dev-only!secret#change-me-32-bytes-min'
export DB_URL='jdbc:postgresql://localhost:5432/job_scheduler'
./mvnw spring-boot:run
```

Other useful environment variables:

| Variable | Default | Purpose |
| :--- | :--- | :--- |
| `DB_USERNAME` / `DB_PASSWORD` | `postgres` / `postgres` | Database credentials |
| `SERVER_PORT` | `8080` | HTTP port |
| `JWT_ISSUER` | `distributed-job-scheduler` | Required JWT issuer |
| `SCHEDULER_ENABLED` | `true` | Run the leader/sweep loop |
| `WORKER_ENABLED` | `true` | Run the pull-worker loop |
| `WORKER_MAX_CONCURRENT_RUNS` | `10` | Per-process handler concurrency |
| `API_RATE_LIMIT_ENABLED` | `true` | Enable per-owner ingestion limits |
| `API_RATE_LIMIT_REQUESTS_PER_WINDOW` | `120` | Requests per owner window |
| `API_RATE_LIMIT_WINDOW` | `1m` | Fixed rate-limit window |
| `API_RATE_LIMIT_GLOBAL_REQUESTS_PER_WINDOW` | `0` | Global bucket; `0` disables it |

Scheduler and worker instance IDs are generated from hostname, PID, and a UUID when
not explicitly configured.

### 3. Mint a local token

There is no login endpoint: the service verifies tokens issued by your identity
provider or by `JwtService.issue(ownerId, admin)`. For a local smoke test, mint an
HS256 token with the same secret:

```python
import base64, hashlib, hmac, json, time

secret = b"local-dev-only!secret#change-me-32-bytes-min"

def b64(data: bytes) -> bytes:
    return base64.urlsafe_b64encode(data).rstrip(b"=")

header = b64(json.dumps({"alg": "HS256", "typ": "JWT"}, separators=(",", ":")).encode())
payload = b64(json.dumps({
    "sub": "local-owner",
    "role": "USER",
    "iss": "distributed-job-scheduler",
    "iat": int(time.time()),
    "exp": int(time.time()) + 3600,
}, separators=(",", ":")).encode())

signing_input = header + b"." + payload
signature = b64(hmac.new(secret, signing_input, hashlib.sha256).digest())
print((signing_input + b"." + signature).decode())
```

Set the result as `TOKEN`. `sub` becomes the owner id; `role=ADMIN` bypasses owner
scoping for operator access. Issuer and expiry are enforced.

### 4. Submit and inspect a job

```bash
curl -s -X POST http://localhost:8080/jobs \
  -H "Authorization: Bearer $TOKEN" \
  -H "Idempotency-Key: smoke-test-1" \
  -H "Content-Type: application/json" \
  -d '{
    "jobType": "NO_OP",
    "payload": {},
    "scheduleType": "ONE_OFF",
    "priority": "HIGH"
  }'
```

A one-off job without dependencies returns `201 Created` with a `Location` header.
Cron jobs and DAG jobs return `202 Accepted` because they need asynchronous scheduler
work. Reference handlers available out of the box:

| `jobType` | Behaviour |
| :--- | :--- |
| `NO_OP` | Succeeds immediately |
| `ECHO` | Echoes the payload in the result summary |
| `SIMULATED_FAILURE` | Fails; payload `{"retryable": false}` exercises the terminal DLQ path |
| `SIMULATED_SLOW` | Sleeps `sleepMs` (default `30000`), for timeout/drain tests |

List the owner's jobs and inspect runs:

```bash
curl -s -H "Authorization: Bearer $TOKEN" "http://localhost:8080/jobs?limit=20"
curl -s -H "Authorization: Bearer $TOKEN" "http://localhost:8080/jobs/$JOB_ID/runs"
curl -s -H "Authorization: Bearer $TOKEN" "http://localhost:8080/dlq?limit=20"
```

API documentation is exposed at `/v3/api-docs` and `/swagger-ui.html`; health,
liveness/readiness, and Prometheus metrics are at `/actuator/health`,
`/actuator/health/liveness`, `/actuator/health/readiness`, and
`/actuator/prometheus`.

---

## API surface

All `/jobs`, `/runs`, and `/dlq` endpoints require a bearer JWT. Results are
owner-scoped unless the token carries `role=ADMIN`.

| Method | Path | Purpose | Success |
| :--- | :--- | :--- | :--- |
| `POST` | `/jobs` | Create a job; requires `Idempotency-Key` | `201` one-off without dependencies, otherwise `202` |
| `GET` | `/jobs` | List jobs with keyset pagination | `200` |
| `GET` | `/jobs/{id}` | Get one job and its dependencies | `200` |
| `GET` | `/jobs/{id}/runs` | List runs, optional `status` filter | `200` |
| `POST` | `/jobs/{id}/pause` | Pause an active job | `200` |
| `POST` | `/jobs/{id}/resume` | Resume a paused job | `200` |
| `POST` | `/jobs/{id}/trigger` | Create an on-demand run | `202` |
| `POST` | `/jobs/{id}/cancel?cascade=false` | Cancel; `cascade=true` also cancels unstarted upstream/dependent work | `200` or `409` |
| `GET` | `/runs/{runId}` | Inspect a run, including lease and failure fields | `200` |
| `POST` | `/runs/{runId}/retry` | Replay an eligible failed run | `200` |
| `GET` | `/dlq` | Owner-scoped feed of `FAILED` runs | `200` |
| `POST` | `/dlq/{runId}/retry` | Same replay operation as `/runs/{runId}/retry` | `200` |

### Create-job fields

| Field | Required | Notes |
| :--- | :--- | :--- |
| `jobType` | yes | ≤ 64 chars; must match a registered `JobHandler` |
| `payload` | yes | JSON object; ≤ 64 KiB (65,536 bytes) |
| `scheduleType` | yes | `ONE_OFF` or `CRON` |
| `runAt` | no | One-off start instant; defaults to now |
| `cronExpression` | for `CRON` | Spring 6-field cron in UTC; cron jobs may not declare `dependsOn` |
| `priority` | yes | `HIGH`, `MEDIUM`, or `LOW` |
| `dependsOn` | no | Parent job IDs; one-off workflows only in v1 |
| `retryPolicy` | no | `{maxRetries, backoffBaseMs, timeoutMs}`; defaults `3`, `1000`, `30000` |

Pagination uses an opaque keyset cursor on `(created_at DESC, id DESC)`:
`limit` defaults to `20` and is capped at `100`; responses contain `items`,
`nextCursor`, and `hasMore`.

Cron example:

```bash
curl -s -X POST http://localhost:8080/jobs \
  -H "Authorization: Bearer $TOKEN" \
  -H "Idempotency-Key: cron-demo-1" \
  -H "Content-Type: application/json" \
  -d '{
    "jobType": "NO_OP",
    "payload": {},
    "scheduleType": "CRON",
    "cronExpression": "0 */5 * * * *",
    "priority": "MEDIUM"
  }'
```

### Errors

Failures use RFC 9457 `application/problem+json` with a stable `code` where
applicable (for example `IDEMPOTENCY_CONFLICT`, `INVALID_LIMIT`,
`CANCEL_CONFLICT`, or `REPLAY_NOT_ALLOWED`). Rate-limited requests return `429` with
`Retry-After`.

---

## Verification

The project is verified with **125 automated unit, integration, and load tests**
against Testcontainers PostgreSQL `16-alpine`. The verified run completed with
**0 failures / 0 errors**.

```bash
# Windows
.\mvnw.cmd -B clean test

# macOS / Linux
./mvnw -B clean test
```

Docker must be running because integration tests start a disposable PostgreSQL
container. To compile without running tests:

```bash
.\mvnw.cmd -B test-compile
```

### What the tests prove

| Test suite | Verified behaviour |
| :--- | :--- |
| `ApiLoadIntegrationTest` | **120** one-off jobs ingested through **12** concurrent threads, then claimed by **8** concurrent worker identities (batch **5**, lease **30s**). Every run is claimed exactly once with `attempt=1`; all **120** runs reach `SUCCEEDED`, all **120** jobs reach `COMPLETED`, and no lease/owner fields leak. |
| `WorkerRunClaimIntegrationTest` | **60** pending runs claimed by **8** concurrent claimers with no double claims; HIGH-before-MEDIUM-before-LOW ordering and the 30s/60s starvation promotions. |
| `ApiEndToEndIntegrationTest` | HTTP idempotent ingestion and conflict handling, fenced claim/heartbeat, handler failure to DLQ, DLQ inspection, audited replay, successful re-execution, and Prometheus/Actuator exposure. |
| Scheduler suites | Single-leader election with advancing fencing token, cron tick materialization, DAG validation/failure cascading, retry promotion, and stale-lease recovery. |

These are **correctness and concurrency** assertions. The repository does not claim
a jobs/sec or latency SLA: sustained throughput depends on database capacity,
handler cost, and the number of worker replicas.

---

## Configuration notes

Defaults live in [`src/main/resources/application.yml`](src/main/resources/application.yml).
The important ones:

| Area | Default |
| :--- | :--- |
| HTTP | Port `8080`; graceful shutdown `25s` |
| Connection pool | HikariCP max `20`, min idle `5`, connection timeout `30s` |
| Worker | Poll `250ms`; claim batch `10`; max concurrent runs `10`; lease `30s`; heartbeat `10s`; shutdown grace `20s` |
| Scheduler | Leader lease `30s`, renewed every `5s`; sweeps every `1s`; cron catch-up cap `100` ticks per job per sweep |
| Retry | Defaults `maxRetries=3`, `backoffBaseMs=1000`, `timeoutMs=30000`; cap `5m`; jitter `0.2`; priority multipliers `HIGH=1x`, `MEDIUM=2x`, `LOW=4x` |
| Starvation | MEDIUM older than `30s` joins HIGH; LOW older than `60s` joins MEDIUM |
| API rate limit | `120` requests per aligned `1m` window per owner; optional global bucket `0` (disabled) |
| Pagination | Default `20`, maximum `100` |
| Metrics | Queue gauges refreshed every `15s`; Actuator exposes `health`, `info`, `prometheus` |

The test profile in [`src/test/resources/application.yml`](src/test/resources/application.yml)
disables polling/rate limiting and pins timings so tests can drive claims and sweeps
deterministically.

---

## Project layout

```text
src/main/java/com/distributedjobscheduler/
  api/            REST controllers, DTOs, mappers, RFC 9457 error handling
  application/    Ingestion, queries, control, scheduler sweeps, worker orchestration
  domain/         Job/run models and policies (priority, status, retry backoff)
  infrastructure/ Persistence, security, configuration, metrics
src/main/resources/db/migration/   Flyway V1–V6
docs/             Requirements, HLD, and authoritative LLDs
```

### Adding a job type

Implement `JobHandler<P>` as a stateless Spring bean. The registry discovers all
beans, maps `jobType()` to the handler, and deserializes the JSONB payload into
`payloadType()` before execution. The dispatcher — not the handler — owns lease
renewal, timeout enforcement, retries, and outcome commits.

---

## v1 scope and future work

**In v1**

- One-off, delayed, and cron jobs; parent-only DAG dependencies for one-off workflows
- PostgreSQL queue with `SKIP LOCKED`, priority ordering, and starvation guards
- Single-leader scheduler with a fenced lease and graceful step-down
- Retries, per-attempt timeouts, heartbeats, stale-lease recovery, and terminal DLQ
- Idempotent ingestion, per-owner/global API rate limits, and audited single-run replay
- Stateless JWT security, owner scoping with an `ADMIN` role, and Prometheus metrics
- Flyway-managed schema (`V1`–`V6`) and Testcontainers-based verification

**Out of scope for v1**

- Cron-to-cron or cron-to-one-off dependency workflows
- Mid-flight cancellation of `RUNNING` runs
- External brokers (Kafka, Redis, etc.)
- Outbound webhook/HTTP callbacks and per-job-type outbound pacing
- Bundled Grafana dashboards, alert rules, bulk replay, and scheduled replay policies
- Hard token-scoped sweep fences (the lease is owned by one leader, but the token is
  not yet passed into every sweep write)
- Distributed two-phase commit across external services

See [`docs/requirements.md`](docs/requirements.md) for the authoritative reconciled
specification, and the [`docs/hld/`](docs/hld/) and [`docs/lld/`](docs/lld/) folders
for architecture and implementation contracts.
