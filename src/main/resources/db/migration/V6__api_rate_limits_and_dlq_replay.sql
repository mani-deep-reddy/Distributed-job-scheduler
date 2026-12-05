-- Fixed-window API counters live in PostgreSQL in v1 instead of Redis. The
-- bucket key already encodes owner/scope, so the primary key is the full
-- identity and concurrent upserts are atomic per bucket.
CREATE TABLE rate_limit_buckets (
    bucket_key VARCHAR(256) PRIMARY KEY,
    window_started_at TIMESTAMPTZ NOT NULL,
    request_count INT NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT chk_rate_limit_buckets_count CHECK (request_count >= 0)
);

-- Operators replay failed runs; the run row is reset, so this immutable trail
-- preserves the prior failure/attempt and who performed each replay.
CREATE TABLE job_run_replays (
    id UUID PRIMARY KEY,
    run_id UUID NOT NULL REFERENCES job_runs(id) ON DELETE CASCADE,
    job_id UUID NOT NULL,
    replayed_by VARCHAR(128) NOT NULL,
    previous_status VARCHAR(16) NOT NULL,
    previous_failure_code VARCHAR(64),
    previous_attempt INT NOT NULL,
    replayed_at TIMESTAMPTZ NOT NULL
);

CREATE INDEX idx_job_run_replays_run ON job_run_replays (run_id, replayed_at DESC);

-- DLQ listing is always "FAILED rows newest first"; the partial index keeps the
-- keyset scan off successful run history.
CREATE INDEX idx_job_runs_dlq ON job_runs (created_at DESC, id DESC)
WHERE status = 'FAILED';

-- Run history pages within one job use the same (created_at DESC, id DESC)
-- ordering as the DLQ feed.
CREATE INDEX idx_job_runs_job_page ON job_runs (job_id, created_at DESC, id DESC);
