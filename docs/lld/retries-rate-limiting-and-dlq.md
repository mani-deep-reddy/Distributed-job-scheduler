# LLD — Block 4: Retries, Rate Limiting & DLQ (`docs/lld/04-retries-rate-limiting-and-dlq.md`)

## 1. Component Context & Boundary
- **Role:** Governs transient failure backoff (`RETRY_WAIT`), terminal failure / Dead-Letter Queue (DLQ) routing (`FAILED`), manual/controlled retry re-entry, and rate/concurrency throttling at both API ingestion and execution/claiming boundaries.
- **Upstream Inputs:** Run execution outcomes from Block 3 (`SUCCEEDED`, `EXECUTION_TIMEOUT`, `INVALID_PAYLOAD`, handler/transient exceptions), DAG/scheduler failure classifications from Block 2 (`CYCLE_DETECTED`, `MISSING_DEPENDENCY`, `UPSTREAM_FAILED`, `UPSTREAM_CANCELLED`), and incoming API requests from Block 1.
- **Downstream Effects:** Schedules `next_run_at` for `RETRY_WAIT` runs, marks exhausted or non-retryable runs as `FAILED` (DLQ state in v1), rejects/throttles excess traffic with `429 Too Many Requests` (`Retry-After`), and exposes DLQ inspection/replay semantics.
- **Explicit v1 Boundaries:**
  - No separate external DLQ broker/topic in v1; `FAILED` runs with `failure_code` and `retryable` metadata on `job_runs` (plus job-level terminal status when applicable) serve as the DLQ view.
  - Rate limiting uses a lightweight PostgreSQL-backed token/window counter or bounded in-process/DB-enforced limit per owner/job_type—no Redis required in v1.
  - Repeatedly failing / "bad job" pattern tracking and tracing are deferred to Block 5 (Observability).

---

## 2. Retry Classification, Priority Backoff & Re-Entry

### Retryable vs. Non-Retryable Rules
- **Non-Retryable (`retryable = false` -> immediate `FAILED` / DLQ):**
  - Graph & dependency errors: `CYCLE_DETECTED`, `MISSING_DEPENDENCY`, `UPSTREAM_FAILED`, `UPSTREAM_CANCELLED`.
  - Structural/payload errors: `INVALID_PAYLOAD` or schema/contract validation failures.
  - Explicit non-retryable handler exceptions (e.g., permanent `4xx` / bad input).
- **Retryable (`retryable = true` -> `RETRY_WAIT` while `attempt <= max_retries`):**
  - `EXECUTION_TIMEOUT`
  - Transient downstream/network/IO errors or rate-limit responses from external targets.
  - Once `attempt > max_retries` (after initial run `attempt = 1` plus `max_retries` retry attempts), transition to `FAILED` (`retryable = false`).

### Priority-Aware Backoff & Jitter
- **Effective Base Delay by Priority:** `HIGH`-priority jobs can apply a lower effective base delay (or smaller tier multiplier) than `MEDIUM` and `LOW` so eligible retries become due faster, while still scaling exponentially (`effective_base_ms * 2^(attempt - 1)`) and capping at `max_backoff_ms`.
- **Bounded Jitter:** Add a small random jitter (e.g., `0–20%` of computed delay) to avoid thundering herds across retries.
- **State & Fencing:** Set `status = 'RETRY_WAIT'`, `next_run_at = NOW() + computedDelayMs`, and clear `claimed_by_instance` and `lease_expires_at` under ownership fencing (`WHERE id = :runId AND status = 'RUNNING' AND claimed_by_instance = :instanceId`).
- **Priority Re-Claim:** When `next_run_at <= NOW()`, the Scheduler promotes the run from `RETRY_WAIT` to `PENDING`, where it competes via the same priority-ordered `SKIP LOCKED` claim query (with age-based starvation guard) as other `PENDING` runs.

---

## 3. Rate Limiting & Concurrency Controls

1. **API Ingestion Rate Limiting (`POST /jobs` etc.):**
   - Enforce per-`owner_id` (and global/per-endpoint) request rate limits.
   - When exceeded, return HTTP `429 Too Many Requests` using RFC 9457 `ProblemDetail` with a `Retry-After` header.

2. **Execution / Claim-Time Throttling (Per `job_type` / Per `owner_id`):**
   - Prevents a single noisy `owner_id` or slow external `job_type` endpoint from flooding all workers even when `PENDING` runs exist.
   - Enforced before or during claiming/dispatch: if a `job_type` or `owner_id` has hit its active concurrency or rate cap, defer claiming that candidate by nudging `next_run_at` slightly (e.g., `+ :throttleBackoffMs`) or skipping it in the current claim batch so other healthy work can proceed.

---

## 4. DLQ Inspection & Controlled Retry / Replay

### DLQ Semantics in v1
- A run in DLQ is a `job_runs` row with `status = 'FAILED'`, carrying `failure_code`, `failure_reason`, `attempt`, and `retryable`.
- `GET /dlq` (or `GET /jobs/{id}/runs?status=FAILED`) supports cursor pagination for operators/owners to inspect failed runs and root causes.

### Re-Queue / Replay Rules
- **Blocked (`409 Conflict` / RFC 9457 `ProblemDetail`):** Runs whose `failure_code` is non-retryable (`CYCLE_DETECTED`, `MISSING_DEPENDENCY`, `UPSTREAM_FAILED`, `UPSTREAM_CANCELLED`, `INVALID_PAYLOAD`) cannot be blindly retried unless the underlying job/dependency issue is fixed.
- **Allowed Replay (`POST /runs/{runId}/retry` or `POST /dlq/{runId}/retry`):** For eligible failed runs (or operator-explicit replay after fixing upstream issue), re-queues the run back to `PENDING` (`next_run_at = NOW()`, `attempt = 0`, clearing prior failure/lease fields) with audit/timestamp updates.

---

## 5. Verification Checklist (Block 4)
1. **Non-Retryable Fast-Fail:** `CYCLE_DETECTED`, `MISSING_DEPENDENCY`, `UPSTREAM_FAILED`, `UPSTREAM_CANCELLED`, and `INVALID_PAYLOAD` move straight to `FAILED` (`retryable = false`) with zero retry attempts.
2. **Priority Backoff, Jitter & Re-Claim:** Transient failures and `EXECUTION_TIMEOUT` move to `RETRY_WAIT` with priority-appropriate base backoff, exponential growth, and jitter; once `next_run_at <= NOW()`, they promote to `PENDING` and follow priority + starvation-guard claiming.
3. **429 & Execution Throttling:** Exceeding API rate limits returns `429` + `Retry-After` (`ProblemDetail`); noisy `job_type` / `owner_id` bursts are throttled without starving other tenants/types.
4. **DLQ Inspection & Replay Guard:** Failed runs surface with `failure_code` and `failure_reason`; non-retryable failures reject blind retry with `409 Conflict` (`ProblemDetail`).