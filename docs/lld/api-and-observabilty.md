# LLD — Block 5: API Contracts, Security & Observability (`docs/lld/05-api-and-observability.md`)

## 1. Component Context & Boundary
- **Role:** Defines external REST endpoints, idempotency behavior, RFC 9457 `ProblemDetail` error responses, stateless JWT authentication and per-owner access control, and Prometheus metrics, structured logging, and re-queue/failure tracing across the system.
- **Upstream Callers:** Authenticated API clients, operators inspecting runs or DLQ items, and Prometheus/Grafana or log/trace collectors.
- **Downstream Collaborators:**
  - **Block 1 (`JobIngestionService`, `JobControlService`):** Job creation, idempotency checks, status/schedule controls (`pause`, `resume`, `trigger`), and `cancel` with optional upstream `cascade`.
  - **Block 2 (Scheduler / Leader Coordinator):** Leader status, sweep metrics, and non-retryable graph failure codes (`CYCLE_DETECTED`, `MISSING_DEPENDENCY`, `UPSTREAM_FAILED`, `UPSTREAM_CANCELLED`).
  - **Block 3 (Worker Pool & Execution):** Claim/execution metrics, priority queue wait-age visibility, and heartbeat/timeout outcomes.
  - **Block 4 (Retries, Rate Limiting & DLQ):** Rate limit throttling (`429` + `Retry-After`), DLQ inspection, and controlled retry/replay (`POST /runs/{runId}/retry` or `/dlq/{runId}/retry`).
- **Explicit v1 Boundaries:**
  - Stateless JWT authentication/authorization only (no server-side session store).
  - All error responses use RFC 9457 `application/problem+json` (`ProblemDetail`).
  - Repeatedly failing ("bad job") detection and re-queue tracing are handled via metrics, structured logs, and trace correlation in v1—no separate quarantine state machine or heavy external APM required.

---

## 2. REST API Contracts & Idempotency

### Endpoints
- **`POST /jobs`** (Requires `Idempotency-Key` header):
  - Creates a `ONE_OFF` or `CRON` job.
  - Matching `(owner_id, Idempotency-Key)` with identical request payload returns the stored response (`201 Created` / `202 Accepted`) without duplicating rows.
  - Matching `(owner_id, Idempotency-Key)` with a different payload returns `409 Conflict` (`ProblemDetail`).
  - Concurrent in-flight request with the same key returns `409 Conflict` (`ProblemDetail`).
- **`GET /jobs?cursor=...&limit=...`**: Cursor-paginated list of the caller's jobs ordered by `(created_at DESC, id DESC)`.
- **`GET /jobs/{id}`**: Returns job configuration, `depends_on` list, and current status.
- **`GET /jobs/{id}/runs?status=...&cursor=...&limit=...`**: Lists runs (`run_id`, `attempt`, `status`, `failure_code`, `retryable`, timestamps) for a job.
- **`POST /jobs/{id}/pause`**: Transitions an `ACTIVE` `CRON` job to `PAUSED`.
- **`POST /jobs/{id}/resume`**: Transitions a `PAUSED` `CRON` job back to `ACTIVE`.
- **`POST /jobs/{id}/trigger`**: Triggers an immediate run when valid and upstream dependencies are satisfied (`409 Conflict` if upstream dependencies are unmet).
- **`POST /jobs/{id}/cancel?cascade=true|false`**: Cancels unstarted runs/future ticks; with `cascade=true`, cancels eligible unstarted upstream work and returns `alreadyRanUpstreamJobIds` for upstream jobs already started or completed.
- **`GET /dlq?cursor=...&limit=...`**: Cursor-paginated view of `FAILED` runs (`failure_code`, `failure_reason`, `attempt`, `retryable`) scoped to `owner_id`.
- **`POST /runs/{runId}/retry`** (or `/dlq/{runId}/retry`): Re-queues an eligible `FAILED` run into `PENDING` (`next_run_at = NOW()`), rejecting non-retryable failures (`CYCLE_DETECTED`, `MISSING_DEPENDENCY`, `UPSTREAM_FAILED`, `UPSTREAM_CANCELLED`, `INVALID_PAYLOAD`) with `409 Conflict`.

### RFC 9457 `ProblemDetail` Error Mapping
- `400 Bad Request`: Invalid request schema, invalid `cronExpression`, payload `> 64 KB`, or `CRON` job declaring `depends_on`.
- `401 Unauthorized` / `403 Forbidden`: Missing/expired/invalid JWT or attempting to access/mutate another `owner_id`'s job or run.
- `404 Not Found`: Unknown `jobId` or `runId` within caller scope.
- `409 Conflict`: Illegal state transition, missing required `cascade=true`, unmet dependencies on `/trigger`, idempotency conflict, or retrying a non-retryable failure.
- `429 Too Many Requests`: Rate limit exceeded; includes `Retry-After` header.

---

## 3. Security & Ownership Isolation
- **Stateless JWT Verification:** Spring Security filter validates JWT signature, issuer, expiration, and claims (`sub` / `owner_id`, authorities).
- **Strict Per-Owner Filtering:** Service/repository operations scope reads and writes by `owner_id` (unless acting under an explicit admin/operator role) so users cannot inspect or control other tenants' resources.
- **Sensitive Field Redaction:** Strip or mask tokens, secrets, or sensitive headers from logs and `result_summary` before writing.

---

## 4. Observability: Metrics, Structured Logs & Re-Queue Tracing

### Prometheus Metrics
- **Scheduler & Leader:**
  - `scheduler_is_leader` (`0` or `1` gauge per instance)
  - `scheduler_leader_transitions_total` (counter)
  - `scheduler_sweep_duration_seconds` & `scheduler_sweep_errors_total` (by phase: `cron`, `dag`, `retry`, `stale_lease`)
- **Queue, Priority & Worker Pool:**
  - `job_runs_pending_count` (gauge) & `job_runs_oldest_pending_age_seconds` (gauge by `priority`—tracks `MEDIUM`/`LOW` aging and starvation guard effectiveness)
  - `job_runs_claimed_total` & `job_runs_completed_total` (counters by `job_type`, `priority`, outcome)
  - `job_run_duration_seconds` (histogram/summary by `job_type`, `status`)
  - `job_runs_stale_lease_reclaimed_total` (counter)
- **Retries, Rate Limiting, DLQ & Re-Queues:**
  - `job_runs_retries_scheduled_total` (counter by `job_type`, `priority`, `failure_code`)
  - `job_runs_dlq_total` (counter by `job_type`, `failure_code`)
  - `job_runs_requeued_total` (counter for manual DLQ/failed re-queues)
  - `rate_limit_rejections_total` (counter by scope: `api`, `job_type`, `owner_id`)

### Tracing Repeated Failures ("Bad Jobs") & Re-Queues
- **Correlation Context:** Attach `trace_id`, `job_id`, `run_id`, `attempt`, and `owner_id` to structured logs across ingestion, scheduling, claiming, retries, DLQ entry, and manual re-queue.
- **Re-Queue Trail:** When a run is re-queued via `/retry`, emit a structured log and increment `job_runs_requeued_total` recording the `run_id`, prior `failure_code`, and `attempt` count so operators can trace repeated failures per `job_id` or `job_type` and spot recurring "bad jobs" in dashboards/logs.

---

## 5. Verification Checklist (Block 5)
1. **Idempotency & `ProblemDetail` Responses:** Duplicate `POST /jobs` with matching key + payload is idempotent; mismatched payload, bad transitions, or non-retryable retries return `application/problem+json` with expected status codes.
2. **JWT & Ownership Boundaries:** Missing/invalid tokens return `401`; cross-tenant access to another `owner_id`'s job, run, or DLQ item is rejected.
3. **Metrics & Re-Queue Traceability:** Leader status, priority queue wait ages, stale-lease reclaims, `429` responses, DLQ counts, and re-queue logs (`job_id`, `run_id`, `attempt`, `failure_code`) surface accurately.