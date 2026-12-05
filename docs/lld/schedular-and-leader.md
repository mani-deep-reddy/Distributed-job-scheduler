# LLD — Block 2: Scheduler & Leader Coordinator (`docs/lld/02-scheduler-and-leader.md`)

## 1. Component Context & Boundary
- **Role:** Singleton coordinator (one active leader per cluster) that materializes due cron runs, evaluates DAG dependencies and non-retryable graph errors, promotes due retries, and reclaims expired worker leases on PostgreSQL.
- **Upstream Inputs:** `jobs` (`ACTIVE`, `PAUSED`, `CANCELLED`, `INVALID`, `COMPLETED`), `job_dependencies`, and `job_runs` (`WAITING_DEPS`, `PENDING`, `RUNNING`, `RETRY_WAIT`, `SUCCEEDED`, `FAILED`, `CANCELLED`).
- **Downstream Effects:** Inserts due `job_runs` rows (each with its own `run_id`), transitions run/job states, records non-retryable dependency/cycle failures (`CYCLE_DETECTED`, `MISSING_DEPENDENCY`, `UPSTREAM_FAILED`, `UPSTREAM_CANCELLED`), and returns expired `RUNNING` leases to `PENDING` (or `FAILED` when retries are exhausted).
- **Explicit v1 Boundaries:**
  - Only the node holding the active PostgreSQL lease runs coordinator sweeps.
  - Immediate `ONE_OFF` jobs (`run_at` omitted or `<= NOW()`) with no dependencies can insert their initial `job_runs` row directly during ingestion; scheduled/delayed `ONE_OFF`s, `CRON` ticks, DAG resolution, and stale-lease recovery run via due-up-to-now (`<= NOW()`) sweeps.
  - Workers pull `PENDING` runs with `next_run_at <= NOW()` using `SELECT ... FOR UPDATE SKIP LOCKED`; the Scheduler never pushes directly to workers.

---

## 2. Leader Election & Lease Coordination

### Schema (PostgreSQL)
```sql
CREATE TABLE scheduler_leader_lease (
    lease_name VARCHAR(64) PRIMARY KEY,
    leader_instance_id VARCHAR(128) NOT NULL,
    lease_expires_at TIMESTAMPTZ NOT NULL,
    fencing_token BIGINT NOT NULL DEFAULT 1,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
```

### Lease & Fencing Rules
- **Singleton Row:** Seeded with `lease_name = 'primary-scheduler'`.
- **Acquire / Renew:** A candidate node acquires or renews the lease when `lease_expires_at <= NOW()` (or `leader_instance_id = :instanceId`), advancing `lease_expires_at = NOW() + :leaseDuration` (e.g., `30s`) and incrementing `fencing_token`.
- **Renewal & Step-Down:** Renewed periodically (e.g., every `5s–10s`). If a DB error or renewal failure occurs, the node stops coordinator sweeps locally.
- **Graceful Shutdown (`SIGTERM`):** If the leader receives `SIGTERM`, it releases its lease (`lease_expires_at = NOW()`) for its `leader_instance_id` before shutting down so failover happens quickly.
- **Fencing Protection:** `fencing_token` increments on lease acquisition/renewal, and state updates on `job_runs` include expected state/ownership predicates (`WHERE id = :runId AND status = :expectedStatus ...`) so delayed or split-brain writes cannot overwrite newer state.

---

## 3. Scheduler Responsibilities (`<= NOW()` Sweeps)

Each coordinator sweep evaluates work due up to the current time (`<= NOW()`):

1. **Cron Tick Materialization (`CRON` + `ACTIVE`):**
   - For `ACTIVE` `CRON` jobs with due ticks `tick_time <= NOW()`, insert a `job_runs` row with a new `run_id`, `job_id`, `scheduled_for = tick_time`, `next_run_at = tick_time`, and `status = 'PENDING'`.
   - Guarded by `UNIQUE(job_id, scheduled_for)` (`ON CONFLICT DO NOTHING`) so each cron tick produces one `run_id` even across leader handoffs.

2. **DAG Validation, Readiness & Upstream Failure/Cancel Propagation (`ONE_OFF`):**
   - **Cycle & Missing Parent Check:** Inspect `job_dependencies` (`WHERE job_id = :jobId`) for `ONE_OFF` jobs:
     - Cycle detected -> mark involved/affected job `INVALID` with `failure_code = 'CYCLE_DETECTED'` (`retryable = false`).
     - Referenced parent missing/non-existent -> mark job/run with `failure_code = 'MISSING_DEPENDENCY'` (`retryable = false`).
   - **Readiness Promotion:** Once all parent jobs for a `WAITING_DEPS` run have `SUCCEEDED` and `scheduled_for <= NOW()`, transition the run to `PENDING` (`next_run_at = GREATEST(scheduled_for, NOW())`).
   - **Upstream Failure / Cancellation:**
     - Parent run in `FAILED` -> transition waiting run to `FAILED` with `failure_code = 'UPSTREAM_FAILED'` (`retryable = false`).
     - Parent run/job in `CANCELLED` -> transition waiting unstarted run to `CANCELLED` with `failure_code = 'UPSTREAM_CANCELLED'` (`retryable = false`).

3. **Retry Backoff Promotion (`RETRY_WAIT` -> `PENDING`):**
   - Promote runs in `RETRY_WAIT` whose `next_run_at <= NOW()` back to `PENDING` so workers can claim them.

4. **Stale Lease Sweeping (`RUNNING` with `lease_expires_at < NOW()`):**
   - Reclaim runs whose lease expired under optimistic state/ownership fencing:
     - If `attempt <= max_retries`, return to `PENDING` (clearing `claimed_by_instance` and `lease_expires_at`, and decrementing `attempt = GREATEST(attempt - 1, 0)` so the crash does not burn a retry attempt).
     - Once retries are exhausted (`attempt > max_retries`), transition to `FAILED` (DLQ).

---

## 4. Verification Checklist (Block 2)
1. **Leader Election & Failover:** Only one instance holds `primary-scheduler`; losing renewal or receiving `SIGTERM` hands leadership cleanly and increments `fencing_token`.
2. **Per-Tick `run_id` & Cron Idempotency:** Multiple due cron ticks create distinct `run_id` rows on `job_runs`; re-running sweep for the same `scheduled_for` creates no duplicates (`UNIQUE(job_id, scheduled_for)`).
3. **DAG Validation & Promotion:** Cycles (`CYCLE_DETECTED`), missing parents (`MISSING_DEPENDENCY`), upstream failures (`UPSTREAM_FAILED`), and upstream cancellations (`UPSTREAM_CANCELLED`) set `retryable = false`; satisfied parents with `scheduled_for <= NOW()` promote `WAITING_DEPS` to `PENDING`.
4. **Stale Lease & Fencing:** Expired `RUNNING` leases are reclaimed safely and stale state updates do not overwrite newer run states.