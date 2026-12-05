CREATE TABLE jobs (
    id UUID PRIMARY KEY,
    owner_id VARCHAR(128) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    job_type VARCHAR(64) NOT NULL,
    payload JSONB NOT NULL,
    schedule_type VARCHAR(16) NOT NULL,
    scheduled_for TIMESTAMPTZ,
    cron_expression VARCHAR(128),
    priority VARCHAR(16) NOT NULL,
    max_retries INT NOT NULL,
    backoff_base_ms BIGINT NOT NULL,
    timeout_ms BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    failure_code VARCHAR(64),
    failure_reason TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_jobs_owner_idempotency UNIQUE (owner_id, idempotency_key),
    CONSTRAINT chk_jobs_payload_size CHECK (octet_length(payload::text) <= 65536),
    CONSTRAINT chk_jobs_schedule_type CHECK (schedule_type IN ('ONE_OFF', 'CRON')),
    CONSTRAINT chk_jobs_priority CHECK (priority IN ('HIGH', 'MEDIUM', 'LOW')),
    CONSTRAINT chk_jobs_status CHECK (status IN ('ACTIVE', 'PAUSED', 'CANCELLED', 'COMPLETED', 'INVALID')),
    CONSTRAINT chk_jobs_max_retries CHECK (max_retries >= 0),
    CONSTRAINT chk_jobs_backoff_base_ms CHECK (backoff_base_ms >= 0),
    CONSTRAINT chk_jobs_timeout_ms CHECK (timeout_ms > 0),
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

-- Fast lookup of all downstream jobs depending on a given parent job.
CREATE INDEX idx_job_deps_parent ON job_dependencies (depends_on_job_id);

-- Fast cursor pagination and owner filtering on jobs.
CREATE INDEX idx_jobs_owner_created ON jobs (owner_id, created_at DESC, id DESC);
