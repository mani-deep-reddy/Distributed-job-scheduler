# 02 — API & Network Boundary (v1 HLD)

## 1. Purpose & Scope
This document defines the HTTP/REST API surface, authentication and ownership rules, lifecycle controls, rate limiting, and network/synchronicity boundaries for the Distributed Job Scheduler (v1).

- **In Scope:** Stateless JWT authentication, user-scoped job ownership, idempotent job submission, cron/cancel/trigger/DLQ endpoints, per-caller rate limiting, overload/pile-up awareness, load balancing basics, and sync-ingress vs. async-execution behavior.
- **Out of Scope (v1):** CDNs, database or application sharding/consistent hashing, mid-flight cancellation of already-running tasks, and complex DAG override triggers when upstream dependencies are unmet.

---

## 2. Authentication, Secrets & Ownership

- **Stateless JWT Authentication:** Callers pass `Authorization: Bearer <token>`. The API layer validates the signature/claims statelessly (either using pre-minted tokens or tokens issued by a simple auth flow) and maps `jwt.sub` to `owner_id`.
- **Ownership & Access Control:** Jobs and runs store `owner_id`. Callers can inspect or control resources they own, with an optional `ADMIN` role override.
- **Secrets Hygiene:** All secrets (`JWT_SECRET`, database credentials, webhook/SMTP/API keys) are injected via environment variables or a local `.env` file excluded by `.gitignore`. No secrets are committed to source control.

---

## 3. REST Endpoints & Lifecycle Behavior

### Job Ingestion & Inspection
- **`POST /jobs`**
  - Requires an `Idempotency-Key` header, scoped per owner (`UNIQUE(owner_id, idempotency_key)`).
  - Performs fast syntactic, auth, payload-size, and cron validation, persists the job definition, parent dependency edges (`dependsOn`, scoped to one-off jobs in v1), and initial run (`PENDING` or `WAITING_FOR_DEPS`) to PostgreSQL, and returns `201 Created` or `202 Accepted`.
  - May include a non-blocking advisory warning in the response if a high density of scheduled/delayed jobs targets the same timestamp window, without rejecting valid work.
  - Deeper graph checks (missing upstream IDs, dependency cycles, or impossible constraints) run asynchronously in the Scheduler, routing unrunnable jobs to DLQ (`FAILED`) with a clear failure reason.
- **`GET /jobs`** and **`GET /jobs/{id}`**
  - Lists or fetches job definitions scoped to the caller, exposing upstream parent dependency metadata (`dependsOn` job IDs) rather than tracking downstream child lists on parent jobs.

### Schedule, Cancellation & Manual Trigger Controls
- **`POST /jobs/{id}/pause`** and **`POST /jobs/{id}/resume`**
  - Pauses or resumes future recurring cron schedule ticks without interrupting runs that are already executing.
- **`POST /jobs/{id}/cancel?cascade=true|false`**
  - Marks queued (`PENDING`) runs as `CANCELED` and stops future cron ticks.
 - Does **not** attempt mid-flight cancellation of already-`RUNNING` tasks on API cancel in v1 (though a node receiving `SIGTERM` drains in-flight runs for `15–30s` and releases unfinished stragglers back to `PENDING` without burning a retry).
  - If downstream DAG dependents exist and `cascade` is not specified, returns `409 Conflict` listing affected downstream job IDs so the caller can confirm:
    - `cascade=true`: Cancels the target job and downstream dependents together.
    - `cascade=false`: Cancels only the target job; upstream work completes as normal while downstream jobs fail/block when their unmet dependency cannot succeed.
- **`POST /jobs/{id}/trigger`**
  - Enqueues an immediate ad-hoc run without dropping future scheduled cron ticks by default.
  - Rejects with `409 Conflict` in v1 if unmet upstream DAG dependencies exist.

### Run History & DLQ Retry
- **`GET /jobs/{id}/runs`** and **`GET /runs/{runId}`**
  - Returns run history, states, timestamps, and failure reasons for owned jobs.
- **`POST /runs/{runId}/retry`**
  - Creates a new retry run attempt (`new run_id`) from DLQ only when the failure reason is retryable (e.g., transient error, timeout, worker crash).
  - Blocks retries (`400`/`409`) when the failure stems from invalid or impossible job configuration.

---

## 4. Network Topology, Rate Limiting & Overload Protection

- **Synchronous Ingress vs. Asynchronous Execution:**
  - HTTP endpoints handle authentication, validation, idempotency lookup, and PostgreSQL persistence synchronously so callers get immediate feedback (`201`/`202`, `409`, `429`).
  - Cron evaluation, DAG dependency resolution/cascading, worker claiming, retries, and DLQ routing execute asynchronously in the background.
- **Two-Layer Overload Protection:**
  - **API Rate Limiting:** Per-caller/endpoint rate limits return `429 Too Many Requests` with a `Retry-After` header to protect HTTP ingress and DB write connections from spikes or runaway callers.
  - **Worker & Queue Backpressure:** Even if many jobs target the same timestamp, the Worker Pool's concurrency cap and PostgreSQL `SELECT ... FOR UPDATE SKIP LOCKED` absorb bursts safely while Prometheus/Grafana metrics highlight queue pile-ups.
- **Load Balancing, Timeouts & Client Retries:**
  - Multiple stateless Spring Boot instances sit behind a load balancer using health checks (`/actuator/health`) with no sticky sessions required.
  - No CDN and no sharding/consistent hashing in v1 (avoiding cross-shard DAG coordination overhead).
  - Handlers enforce explicit execution timeouts so hung external calls do not hold worker slots indefinitely, while `Idempotency-Key` allows callers to safely retry timed-out requests.