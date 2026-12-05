# LLD — Block 3: Worker Pool & Execution Engine (`docs/lld/03-worker-pool-and-execution.md`)

## 1. Component Context & Boundary
- **Role:** Stateless worker nodes that poll ready `PENDING` runs from PostgreSQL, acquire time-bounded leases, deserialize `JSONB` payloads into typed Java `record`s, execute `JobHandler` implementations with per-job timeouts, maintain lease heartbeats, and commit terminal or retry outcomes.
- **Upstream Inputs:** `job_runs` (`status = 'PENDING'` and `next_run_at <= NOW()`) joined with `jobs` (`payload`, `job_type`, `priority`, `max_retries`, `backoff_base_ms`, `timeout_ms`).
- **Downstream Collaborators:**
  - **Handler Registry (`JobHandlerRegistry`):** Routes `job_type` to a registered `JobHandler<P>` and deserializes `payload` into a typed Java `record`.
  - **Retry & Rate-Limiter Policies (Block 4):** Computes exponential backoff (`RETRY_WAIT`) vs. terminal `FAILED` (DLQ) and enforces per-`job_type` / per-owner concurrency or rate caps.
- **Explicit v1 Boundaries:**
  - Workers are completely stateless; all run state, lease ownership, and execution attempts live in PostgreSQL.
  - No mid-flight cancellation of `RUNNING` tasks in v1 (handled via timeout enforcement + lease expiry).
  - Bounded local execution pool per node (`ExecutorService` / Virtual Threads or bounded platform thread pool capped by `maxConcurrentRuns` so DB connections and downstream dependencies aren't overwhelmed).

---

## 2. Database Schema & Indexes (`job_runs`)

```sql
CREATE TABLE job_runs (
    id UUID PRIMARY KEY,
    job_id UUID NOT NULL REFERENCES jobs(id) ON DELETE CASCADE,
    scheduled_for TIMESTAMPTZ NOT NULL,
    next_run_at TIMESTAMPTZ NOT NULL,
    status VARCHAR(16) NOT NULL CHECK (
        status IN ('WAITING_DEPS', 'PENDING', 'RUNNING', 'RETRY_WAIT', 'SUCCEEDED', 'FAILED', 'CANCELLED')
    ),
    attempt INT NOT NULL DEFAULT 0 CHECK (attempt >= 0),
    claimed_by_instance VARCHAR(128),
    lease_expires_at TIMESTAMPTZ,
    started_at TIMESTAMPTZ,
    finished_at TIMESTAMPTZ,
    duration_ms BIGINT,
    result_summary JSONB,
    failure_code VARCHAR(64),
    failure_reason TEXT,
    retryable BOOLEAN NOT NULL DEFAULT TRUE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_job_runs_job_scheduled UNIQUE (job_id, scheduled_for)
);

-- Hot polling index for workers claiming due PENDING runs ordered by priority and readiness time
CREATE INDEX idx_job_runs_pending_poll ON job_runs (next_run_at ASC, id ASC)
WHERE status = 'PENDING';

-- Fast lookup for stale lease sweeping on RUNNING rows
CREATE INDEX idx_job_runs_running_lease ON job_runs (lease_expires_at ASC)
WHERE status = 'RUNNING';

-- Fast lookup for run history per job
CREATE INDEX idx_job_runs_job_id_created ON job_runs (job_id, created_at DESC);
```

---

## 3. Atomic Claiming (`FOR UPDATE SKIP LOCKED`) & Priority Ordering

### Claim Query Mechanics
Workers poll only when local capacity slots are available (`availableSlots > 0`) and the node is not draining (`SIGTERM`). Each claim executes in a short, dedicated `@Transactional` DB call:

```sql
WITH candidate AS (
    SELECT r.id
    FROM job_runs r
    JOIN jobs j ON j.id = r.job_id
    WHERE r.status = 'PENDING'
      AND r.next_run_at <= NOW()
      AND j.status = 'ACTIVE'
    ORDER BY
        CASE
            WHEN j.priority = 'HIGH' THEN 1
            WHEN j.priority = 'MEDIUM' AND r.next_run_at <= NOW() - (:medAgeThresholdMs * INTERVAL '1 millisecond') THEN 1
            WHEN j.priority = 'LOW' AND r.next_run_at <= NOW() - (:lowAgeThresholdMs * INTERVAL '1 millisecond') THEN 2
            WHEN j.priority = 'MEDIUM' THEN 2
            ELSE 3
        END ASC,
        r.next_run_at ASC,
        r.id ASC
    FOR UPDATE OF r SKIP LOCKED
    LIMIT :batchSize
)
UPDATE job_runs r
SET status = 'RUNNING',
    attempt = r.attempt + 1,
    claimed_by_instance = :instanceId,
    lease_expires_at = NOW() + :leaseDuration,
    started_at = COALESCE(r.started_at, NOW()),
    updated_at = NOW()
FROM candidate
WHERE r.id = candidate.id
RETURNING r.*;
```

### Why This Works Cleanly
- **Zero lock contention across worker nodes:** `FOR UPDATE OF r SKIP LOCKED` skips rows already locked by concurrent pollers without blocking or double-claiming.
- **Short DB transactions:** Claiming commits immediately before `JobHandler.execute(...)` starts, so HikariCP connections are never held idle during external HTTP calls or I/O work.
- **Starvation guard (optional weighted aging):** High-priority runs execute first (`HIGH -> MEDIUM -> LOW`), with FIFO tie-breaking by `(next_run_at, id)`.

---

## 4. Execution Lifecycle, Heartbeats & Timeouts

1. **Typed Payload Deserialization (Stateless Java `record`):**
   - Look up `JobHandler<P>` by `job.jobType()`.
   - Deserialize `job.payload()` (`JSONB`) into the handler's immutable Java `record` type `P` (e.g., `HttpWebhookPayload`, `ReportExportPayload`).
   - If payload deserialization fails unexpectedly at runtime, classify as non-retryable (`INVALID_PAYLOAD`, `retryable = false`) and mark `FAILED`.

2. **Lease Heartbeat Renewal:**
   - Default lease duration: `30s`; heartbeat renewal interval: every `10s`.
   - Heartbeat SQL uses ownership fencing:
     ```sql
     UPDATE job_runs
     SET lease_expires_at = NOW() + :leaseDuration,
         updated_at = NOW()
     WHERE id = :runId
       AND status = 'RUNNING'
       AND claimed_by_instance = :instanceId;
     ```
   - If `0` rows are updated (meaning the stale-lease sweeper already reclaimed the run), the worker interrupts/aborts post-processing and skips writing terminal state.

3. **Per-Job Timeout Enforcement:**
   - Execution is bounded by `jobs.timeout_ms` via `CompletableFuture.orTimeout(timeoutMs, TimeUnit.MILLISECONDS)` (or bounded executor timeout).
   - On timeout, classify the attempt failure as `EXECUTION_TIMEOUT` (`retryable = true`, subject to `max_retries`).

4. **Completion & Outcome Commit (Fenced Update):**
   - **Success:**
     ```sql
     UPDATE job_runs
     SET status = 'SUCCEEDED',
         finished_at = NOW(),
         duration_ms = :durationMs,
         result_summary = :resultSummary,
         claimed_by_instance = NULL,
         lease_expires_at = NULL,
         updated_at = NOW()
     WHERE id = :runId
       AND status = 'RUNNING'
       AND claimed_by_instance = :instanceId;
     ```
     - If `schedule_type = 'ONE_OFF'`, also transition parent `jobs.status` from `ACTIVE` to `COMPLETED`.
   - **Failure:** Hand off to Block 4 retry evaluation (`RETRY_WAIT` with `next_run_at` if `retryable && attempt <= max_retries`, otherwise terminal `FAILED` / DLQ), clearing `claimed_by_instance` and `lease_expires_at` under the same `WHERE id = :runId AND status = 'RUNNING' AND claimed_by_instance = :instanceId` guard.

---

## 5. Graceful Shutdown (`SIGTERM`) & Connection Pool Sizing
- **Graceful Drain on `SIGTERM`:**
  1. Flip `acceptingWork = false` immediately so polling stops claiming new `PENDING` runs.
  2. Allow in-flight runs up to a configurable shutdown grace window (e.g., `20s–25s`) to finish and commit normally.
  3. Any run still unfinished when the shutdown window expires is either explicitly released back to `PENDING` (if safe/idempotent) or left for the Scheduler's stale-lease sweeper once `lease_expires_at` passes.
- **HikariCP & Pool Sizing:**
  - Keep `maxConcurrentRuns` per node aligned with HikariCP `maximum-pool-size` (e.g., `15–20` connections per node) since DB connections are only checked out briefly during claim, heartbeat, and completion commits.

---

## 6. Verification Checklist (Block 3)
1. **Concurrent Claim Isolation:** Multiple worker threads/instances polling simultaneously with `SKIP LOCKED` never claim the same `run_id`, and `HIGH` runs are claimed ahead of `MEDIUM` and `LOW`.
2. **Typed Java `record` Payload Mapping:** Valid `JSONB` payloads map cleanly into handler-specific Java `record`s; malformed payloads fail fast with `INVALID_PAYLOAD` (`retryable = false`).
3. **Heartbeat & Ownership Fencing:** Active runs extend `lease_expires_at` every `10s`; if a run's lease was reclaimed by the Scheduler, the late worker's completion `UPDATE` affects `0` rows.
4. **Timeout & Graceful Drain:** Slow handlers exceeding `timeout_ms` transition cleanly to `EXECUTION_TIMEOUT`, and `SIGTERM` stops new claims while letting in-flight runs finish within the drain window.