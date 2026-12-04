# 00 — Requirements & Design Decisions (v1 Scope)

## 1. Functional Requirements

* **Job Types & Triggers:** Supports one-off (immediate or delayed) and recurring (cron) jobs, triggered on-demand via REST API or automatically by schedule.
* **DAG Workflows & Dependencies:** Parent-only ID-based dependency references (`dependsOn: [jobIds]`) scoped to one-off workflows in v1, asynchronous cycle/feasibility checks in the Scheduler (routing invalid graphs to `FAILED` / DLQ with a failure reason), automatic failure cascading when an upstream parent fails, and stateless execution per run without downstream registries on parent jobs.
* **Priority & Rate Limiting:** Priority tiers (`HIGH`, `MEDIUM`, `LOW`) govern queue dispatch order, paired with configurable per-job retry policies (`maxRetries`, exponential backoff + jitter, execution timeout), per-caller API rate limits, and in-process per-job-type outbound rate pacing.
* **Reliability & Dead-Letter Handling:** Automatic retries with exponential backoff, hard timeouts for hung tasks, worker heartbeats with automatic task reassignment on node crash, and a dead-letter state (`FAILED` / DLQ) for permanently failed runs.
* **Idempotency & Execution Semantics:** Dual-ID model leveraging a caller-supplied `Idempotency-Key` (enforced via `UNIQUE` constraint on submission to prevent duplicate job creation on network retries) and a scheduler-generated `run_id` (enforced via `UNIQUE(job_id, scheduled_for)` for cron ticks) with at-least-once execution semantics.
* **Security & Observability:** JWT-secured REST API, OpenAPI documentation, run history and failure log querying, alongside live operational metrics (queue depth, failure rate, latency) exported via Spring Boot Actuator, Prometheus, and Grafana.
* **Out of Scope (v1):** Recurring-to-recurring DAG dependencies, mid-flight cancellation of `RUNNING` tasks, external message/payload brokers (e.g., Kafka), deep historical BI/analytics reporting, and distributed two-phase commit rollbacks across external services.

---

## 2. Non-Functional / System Requirements

* **Consistency over Execution Latency:** Fast synchronous API acknowledgement (`202 Accepted` / `201 Created`) upon persisting the job; relaxed background dispatch latency in favor of strict ACID state transitions, `SELECT ... FOR UPDATE SKIP LOCKED` concurrency safety, and DAG dependency integrity.
* **High Throughput & Burst Absorption:** Distributed worker execution powered by Java 21 virtual threads and PostgreSQL queue claiming to sustain high job volumes (~10–25 jobs/sec steady baseline, ~100–200+ jobs/sec burst simulations) without lock thrashing or dropped requests.
* **High Availability & Crash Recovery:** Zero single point of failure (SPOF) in the application tier; active leader election for cron scheduling, DAG evaluation, and stale-run sweeping; worker heartbeats (`5–10s` interval) with lease expiration (`30s`), optimistic ownership checks on completion, and graceful shutdown draining (`15–30s`) so crashed or restarting nodes never leave runs stuck in `RUNNING`.
* **Priority-Aware Durability:** Strongest durability and recovery guarantees enforced for `HIGH` priority jobs (strict persistence before ack, full retry/DLQ tracking), with pragmatic, lightweight overhead for lower-priority tasks.
* **Resource-Conscious Footprint (Cost):** No external billing budget for v1 simulated load testing; optimized for a modest single-node/local resource footprint with bounded HikariCP connection pools, poll rates, and concurrency limits.
* **Security & Observability:** JWT-secured REST endpoints, per-job-type rate limiting, structured correlation logs (`job_id`, `run_id`), and operational metrics exported via Spring Boot Actuator, Prometheus, and Grafana.

---

## 3. Key Design Decisions & Trade-Offs

| Decision Area | Choice | Rationale |
| :--- | :--- | :--- |
| **Dependency Referencing** | Parent-only IDs (`dependsOn: [jobIds]`), one-off workflows only | Decouples parent jobs from downstream lists and avoids cross-schedule ambiguity on cron jobs; invalid graphs route to `FAILED` (DLQ) asynchronously. |
| **Execution State Model** | Stateless workers + bounded DB payloads | Avoids fragile in-memory handoffs and removes the need for an external payload broker in v1. |
| **Priority vs. Retries** | Priority governs dispatch order; retry policies configured per-job | Decouples urgency from tolerance: a low-priority batch job may need many retries, while a high-priority OTP job expires quickly. |
| **Submission vs. Execution Idempotency** | Caller `Idempotency-Key` + Scheduler `run_id` | Prevents duplicate job creation when network drops before the client receives `jobId`, while tracking discrete run attempts. |
| **Transactionality & Semantics** | ACID DB state + At-least-once execution with `run_id` | Database rollbacks cannot undo external HTTP calls or emails; passing `run_id` allows target downstream services to deduplicate safely. |