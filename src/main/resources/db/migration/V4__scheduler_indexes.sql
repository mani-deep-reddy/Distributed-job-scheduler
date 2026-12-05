-- Retry promotion scans only due RETRY_WAIT rows; the partial index keeps that
-- sweep proportional to waiting work rather than total run history.
CREATE INDEX idx_job_runs_retry_wait ON job_runs (next_run_at ASC)
WHERE status = 'RETRY_WAIT';

-- DAG sweeps read only unstarted dependency runs.
CREATE INDEX idx_job_runs_waiting_deps ON job_runs (scheduled_for ASC)
WHERE status = 'WAITING_DEPS';

-- Active cron discovery filters on these two columns; the partial index avoids
-- scanning one-off definitions and terminal cron jobs.
CREATE INDEX idx_jobs_active_cron ON jobs (updated_at ASC)
WHERE status = 'ACTIVE' AND schedule_type = 'CRON';
