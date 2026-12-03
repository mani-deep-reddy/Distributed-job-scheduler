# 01 — Requirements & Design Decisions (v1 Scope)

## 1. Functional Requirements

* **Job Types & Triggers:** Supports one-off (immediate or delayed) and recurring (cron) jobs, triggered on-demand via REST API or automatically by schedule.
* **DAG Workflows & Dependencies:** ID-based dependency references (`dependsOn: [jobIds]`), cycle rejection upon submission, automatic failure cascading (upstream failure marks dependent downstream jobs as failed), and stateless event-driven execution per run to prevent recurring schedule collisions.
* **Priority & Rate Limiting:** Priority tiers (`HIGH`, `MEDIUM`, `LOW`) govern queue dispatch order, paired with configurable per-job retry policies (`maxRetries`, exponential backoff, execution timeout) and per-job-type rate limits.
* **Reliability & Dead-Letter Handling:** Automatic retries with exponential backoff, hard timeouts for hung tasks, worker heartbeats with automatic task reassignment on node crash, and a dead-letter state (`FAILED` / DLQ) for permanently failed runs.
* **Idempotency & Execution Semantics:** Dual-ID model leveraging a caller-supplied `Idempotency-Key` (enforced via `UNIQUE` constraint on submission to prevent duplicate job creation on network retries) and a scheduler-generated `run_id` (enforced via `UNIQUE(job_id, scheduled_for)` for cron ticks) with at-least-once execution semantics.
* **Security & Observability:** JWT-secured REST API, OpenAPI documentation, run history and failure log querying, alongside live operational metrics (queue depth, failure rate, latency) exported via Spring Boot Actuator, Prometheus, and Grafana.
* **Out of Scope (v1):** Deep historical BI/analytics reporting and distributed two-phase commit rollbacks across external services.

---

## 2. Non-Functional / System Requirements

* **High Availability & Fault Tolerance:** Zero single point of failure (SPOF); horizontal scalability across stateless workers; distributed leader election so multiple scheduler instances never double-trigger a job.
* **Concurrency & Consistency:** Safe task claiming across concurrent workers via PostgreSQL `SELECT ... FOR UPDATE SKIP LOCKED`; strict ACID transactions for all internal scheduler state transitions.
* *(To be refined next: target throughput, dispatch latency SLA, and retention policies)*

---

## 3. Key Design Decisions & Trade-Offs

| Decision Area | Choice | Rationale |
| :--- | :--- | :--- |
| **Dependency Referencing** | ID-based (`dependsOn: [jobIds]`) | Establishes an unambiguous contract, clean audit logs, and simplified cycle validation upon submission. |
| **Execution State Model** | Stateless workers + payload/event triggers | Avoids fragile in-memory handoffs; isolates concurrent cron runs cleanly without shared execution state. |
| **Priority vs. Retries** | Priority governs dispatch order; retry policies configured per-job | Decouples urgency from tolerance: a low-priority batch job may need many retries, while a high-priority OTP job expires quickly. |
| **Submission vs. Execution Idempotency** | Caller `Idempotency-Key` + Scheduler `run_id` | Prevents duplicate job creation when network drops before the client receives `jobId`, while tracking discrete run attempts. |
| **Transactionality & Semantics** | ACID DB state + At-least-once execution with `run_id` | Database rollbacks cannot undo external HTTP calls or emails; passing `run_id` allows target downstream services to deduplicate safely. |