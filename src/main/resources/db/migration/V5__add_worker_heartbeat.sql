-- Workers renew leases on a heartbeat cadence. Keeping the timestamp on the run
-- makes lease health observable without changing the run state machine.
ALTER TABLE job_runs ADD COLUMN heartbeat_at TIMESTAMPTZ;

-- Heartbeat renewal and shutdown fencing both target the owning worker's active
-- leases, so keep the lookup partial to the small RUNNING slice.
CREATE INDEX idx_job_runs_running_owner ON job_runs (claimed_by_instance, lease_expires_at)
WHERE status = 'RUNNING';
