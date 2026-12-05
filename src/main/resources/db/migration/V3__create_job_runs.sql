CREATE TABLE job_runs (
    id UUID PRIMARY KEY,
    job_id UUID NOT NULL REFERENCES jobs(id) ON DELETE CASCADE,
    scheduled_for TIMESTAMPTZ NOT NULL,
    next_run_at TIMESTAMPTZ NOT NULL,
    status VARCHAR(16) NOT NULL,
    attempt INT NOT NULL DEFAULT 0,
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
    CONSTRAINT uq_job_runs_job_scheduled UNIQUE (job_id, scheduled_for),
    CONSTRAINT chk_job_runs_status CHECK (
        status IN ('WAITING_DEPS', 'PENDING', 'RUNNING', 'RETRY_WAIT', 'SUCCEEDED', 'FAILED', 'CANCELLED')
    ),
    CONSTRAINT chk_job_runs_attempt CHECK (attempt >= 0)
);

-- Hot polling index for workers claiming due PENDING runs ordered by priority and readiness time.
CREATE INDEX idx_job_runs_pending_poll ON job_runs (next_run_at ASC, id ASC)
WHERE status = 'PENDING';

-- Fast lookup for stale lease sweeping on RUNNING rows.
CREATE INDEX idx_job_runs_running_lease ON job_runs (lease_expires_at ASC)
WHERE status = 'RUNNING';

-- Fast lookup for run history per job.
CREATE INDEX idx_job_runs_job_id_created ON job_runs (job_id, created_at DESC);
