# LLD — Block 1: Jobs & DAG Dependencies (`docs/lld/01-jobs-and-dag.md`)

## 1. Component Context & Boundary
- **Owned Entities:** `jobs`, `job_dependencies` (plus initial `job_runs` creation on ingestion).
- **Upstream Callers:** Authenticated REST clients (`POST /jobs`, `GET /jobs`, `GET /jobs/{id}`, `POST /jobs/{id}/pause`, `POST /jobs/{id}/resume`, `POST /jobs/{id}/cancel`, `POST /jobs/{id}/trigger`).
- **Downstream Collaborators:**
  - **Scheduler / Coordinator:** Runs async DAG cycle and parent validation, promotes `WAITING_DEPS` runs to `PENDING`, and cascades failures/cancellations.
  - **Worker Pool & Job Handlers:** Consumes bounded `payload` per `job_type` during execution.
- **Explicit v1 Boundaries:**
  - Only two schedule types exist: `ONE_OFF` (immediate when `run_at` is omitted/now; delayed when `run_at` is a future timestamp) and `CRON`.
  - DAG `dependsOn` is parent-only and restricted to `ONE_OFF` jobs. `CRON` jobs declaring `dependsOn` are rejected synchronously with `400 Bad Request`.
  - No Kafka or external payload broker in v1; `payload` is stored as bounded `JSONB` in PostgreSQL.

---

## 2. Database Schema & Indexes (PostgreSQL)

```sql
CREATE TABLE jobs (
    id UUID PRIMARY KEY,
    owner_id VARCHAR(128) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    job_type VARCHAR(64) NOT NULL,
    payload JSONB NOT NULL,
    schedule_type VARCHAR(16) NOT NULL CHECK (schedule_type IN ('ONE_OFF', 'CRON')),
    scheduled_for TIMESTAMPTZ,
    cron_expression VARCHAR(128),
    priority VARCHAR(16) NOT NULL CHECK (priority IN ('HIGH', 'MEDIUM', 'LOW')),
    max_retries INT NOT NULL CHECK (max_retries >= 0),
    backoff_base_ms BIGINT NOT NULL CHECK (backoff_base_ms >= 0),
    timeout_ms BIGINT NOT NULL CHECK (timeout_ms > 0),
    status VARCHAR(16) NOT NULL CHECK (status IN ('ACTIVE', 'PAUSED', 'CANCELLED', 'COMPLETED', 'INVALID')),
    failure_code VARCHAR(64),
    failure_reason TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_jobs_owner_idempotency UNIQUE (owner_id, idempotency_key),
    CONSTRAINT chk_jobs_payload_size CHECK (octet_length(payload::text) <= 65536),
    CONSTRAINT chk_jobs_schedule_config CHECK (
        (schedule_type = 'ONE_OFF' AND scheduled_for IS NOT NULL AND cron_expression IS NULL)
        OR
        (schedule_type = 'CRON' AND cron_expression IS NOT NULL)
    )
);

CREATE TABLE job_dependencies (
    job_id UUID NOT NULL REFERENCES jobs(id) ON DELETE CASCADE,
    depends_on_job_id UUID NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (job_id, depends_on_job_id),
    CONSTRAINT chk_no_self_dependency CHECK (job_id <> depends_on_job_id)
);

-- Fast lookup of all downstream jobs depending on a given parent job
CREATE INDEX idx_job_deps_parent ON job_dependencies (depends_on_job_id);

-- Fast cursor pagination and owner filtering on jobs
CREATE INDEX idx_jobs_owner_created ON jobs (owner_id, created_at DESC, id DESC);
```

> **Why no FK on `depends_on_job_id`:** Ingestion persists the job and dependency edges quickly without blocking on missing parent IDs. Async DAG validation in the Scheduler flags missing parents (`MISSING_DEPENDENCY`), cycles (`CYCLE_DETECTED`), or non-one-off parents (`INVALID_DEPENDENCY_TYPE`) with `retryable = false` and transitions affected jobs/runs to `INVALID` / `FAILED`.

---

## 3. State Machine & DAG Invariants

### `JobStatus` Transitions
- `ACTIVE -> PAUSED` (`POST /jobs/{id}/pause`, for `CRON` jobs)
- `PAUSED -> ACTIVE` (`POST /jobs/{id}/resume`)
- `ACTIVE -> COMPLETED` (when all required `ONE_OFF` runs succeed)
- `ACTIVE -> INVALID` (when async DAG validation detects a cycle, missing parent, or invalid parent schedule type)
- `ACTIVE | PAUSED -> CANCELLED` (`POST /jobs/{id}/cancel`)
- Any illegal state jump throws `IllegalStateException` in domain logic (mapped to `409 Conflict` at the API boundary).

### DAG & Cancellation Rules
1. **Initial Run Creation on `POST /jobs`:**
   - `ONE_OFF` with empty `dependsOn` -> initial `job_runs` row created in `PENDING` (`next_run_at = scheduled_for`).
   - `ONE_OFF` with non-empty `dependsOn` -> initial `job_runs` row created in `WAITING_DEPS` until graph validation passes and all upstream parents succeed.
   - `CRON` -> recurring ticks are materialized by the Scheduler with `UNIQUE(job_id, scheduled_for)`.
2. **Failure & Cycle Classification (`retryable = false`):**
   - Cycle in `dependsOn` -> `CYCLE_DETECTED` (only cycle-forming nodes tagged with `CYCLE_DETECTED`; downstream nodes waiting on them fail with `UNSATISFIED_DEPENDENCY` / `UPSTREAM_FAILED`).
   - Referenced `depends_on_job_id` does not exist -> `MISSING_DEPENDENCY`
   - Upstream parent failed -> `UPSTREAM_FAILED`
   - Upstream parent cancelled -> `UPSTREAM_CANCELLED`
3. **Cancellation (`POST /jobs/{id}/cancel?cascade=true|false`):**
   - Cancels unstarted (`WAITING_DEPS` / `PENDING`) runs for the target job and stops future cron ticks without attempting mid-flight cancellation of `RUNNING` tasks in v1.
   - **Upstream cancellation happens only when `cascade=true`.**
   - For any upstream job that has already started or completed (`RUNNING`, `SUCCEEDED`, `FAILED`), do **not** mark it cancelled—return an explicit notice in the response listing upstream job IDs that already ran (`alreadyRanUpstreamJobIds`).
   - If `cascade=false` and unstarted upstream dependencies exist (or if upstream cancellation is required), return `409 Conflict` listing affected upstream job IDs.

---

## 4. Public Interface & Error Contracts

### Endpoints & Java `record` DTOs
- **`POST /jobs`** (Header: `Idempotency-Key` required):
  - Request:
    ```java
    public record CreateJobRequest(
        String jobType,
        JsonNode payload,
        ScheduleType scheduleType,
        Instant runAt,
        String cronExpression,
        Priority priority,
        List<UUID> dependsOn,
        RetryPolicySpec retryPolicy
    ) {}
    ```
  - Response (`201 Created` / `202 Accepted`):
    ```java
    public record JobResponse(
        UUID id,
        JobStatus status,
        ScheduleType scheduleType,
        Instant scheduledFor,
        Priority priority,
        List<UUID> dependsOn,
        List<String> warnings
    ) {}
    ```
- **`GET /jobs?cursor=...&limit=...` & `GET /jobs/{id}`:** Cursor-paginated job listing (`(created_at, id)`) and single-job inspection including `dependsOn`.
- **`POST /jobs/{id}/pause`, `POST /jobs/{id}/resume`, `POST /jobs/{id}/trigger`**
- **`POST /jobs/{id}/cancel?cascade=true|false`:**
  - Response:
    ```java
    public record CancelJobResponse(
        UUID jobId,
        JobStatus status,
        List<UUID> cancelledJobIds,
        List<UUID> alreadyRanUpstreamJobIds,
        List<String> notes
    ) {}
    ```

### RFC 9457 `ProblemDetail` Error Mapping
- `400 Bad Request`: Invalid `jobType` payload schema, payload `> 64 KB`, invalid `cronExpression`, or `CRON` job declaring `dependsOn`.
- `401 / 403`: Missing/invalid JWT or `owner_id` mismatch (non-admin).
- `404 Not Found`: Unknown `jobId`.
- `409 Conflict`: Idempotency key currently `IN_PROGRESS` with conflicting body, `cascade=true` required for upstream cancellation, or `/trigger` called while upstream dependencies are unmet.
- `429 Too Many Requests`: Caller exceeded API rate limit (`Retry-After` header included).

---

## 5. Package & Layer Boundaries (Java 21 + Spring Boot)
- `api/JobController` + `api/dto/*`: HTTP routing, Jakarta Validation, RFC 9457 `ProblemDetail` translation.
- `domain/Job`, `domain/JobStatus`, `domain/ScheduleType`, `domain/Priority`: Pure Java domain model and state transition guards (no Spring/JPA annotations).
- `application/JobIngestionService` & `application/JobControlService`: `@Transactional` DB boundaries, idempotency lookup, and cancel/cascade orchestration.
- `infrastructure/persistence/JpaJobRepository` & `JpaJobDependencyRepository`: Spring Data JPA / native PostgreSQL queries.

---

## 6. Verification Checklist (Block 1)
1. **Unit Tests (JUnit 5 + `Clock`):**
   - `ONE_OFF` defaults `runAt` to `clock.instant()` when omitted and uses the caller timestamp when provided.
   - `JobStatus` rejects invalid transitions with `IllegalStateException`.
   - `CreateJobRequest` rejects `CRON` + `dependsOn`, invalid `jobType` payload shapes, and oversized payloads (`> 64 KB`).
2. **Persistence & Constraint Tests (`@DataJpaTest` + Testcontainers PostgreSQL):**
   - `uq_jobs_owner_idempotency` enforces uniqueness per `(owner_id, idempotency_key)` while allowing the same key for different `owner_id`s.
   - `chk_no_self_dependency` blocks `job_id = depends_on_job_id` in `job_dependencies`.
   - `idx_job_deps_parent` and `idx_jobs_owner_created` exist and support dependency/cursor queries.
3. **Cancel & Cascade Tests:**
   - `cascade=false` with dependents returns `409 Conflict` with dependent IDs.
   - `cascade=true` cancels unstarted upstream/dependent work and reports any upstream jobs already in `RUNNING`, `SUCCEEDED`, or `FAILED` under `alreadyRanUpstreamJobIds` without mutating their status.