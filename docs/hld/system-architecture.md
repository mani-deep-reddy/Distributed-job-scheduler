# 01 — System Architecture Overview (v1 HLD)

## 1. Purpose & Scope
Defines the deployment topology, core service responsibilities, and end-to-end execution flow for the Distributed Job Scheduler (v1).

- **In Scope:** Stateless Spring Boot nodes (Java 21 with Virtual Threads), PostgreSQL leader lease and `SELECT ... FOR UPDATE SKIP LOCKED` queue claiming, parent-only one-off DAG resolution, modular `JobHandler` execution, and Actuator/Prometheus/Grafana observability.
- **Out of Scope (v1):** External message/payload brokers (e.g., Kafka), distributed consensus engines, sharding, and multi-region active-active replication.

## 1.1 Deployment Topology

The Distributed Job Scheduler uses a **unified service node topology** for v1: every Spring Boot application instance runs the same codebase and exposes the REST API while participating in background scheduling and worker execution.

* **Stateless Application Tier:** Multiple identical Spring Boot nodes (Java 21 with Virtual Threads) can run behind a load balancer with zero single point of failure (SPOF) in the application tier.
* **Leader-Guarded Coordination:** Distributed leader election ensures only one active leader instance runs time-based cron evaluation and stale-lease sweeping at any moment, while all instances serve API traffic and execute queued runs concurrently.
* **Authoritative State Store:** A primary PostgreSQL database serves as the single source of truth for job definitions, DAG dependency edges, queue state (`SELECT ... FOR UPDATE SKIP LOCKED`), and worker leases. Optional read replicas can offload read-heavy status/history queries without touching queue-claiming writes.

---

## 1.2 High-Level Architecture Diagram

```mermaid

flowchart LR
    Client["Client"] --> API["API & Ingestion"]
    API --> DB[("PostgreSQL")]
    Scheduler["Scheduler / Coordinator"] <--> DB
    Workers["Worker Pool"] <--> DB
    Workers --> Targets["External Targets"]
    API -.-> Obs["Observability"]
    Scheduler -.-> Obs
    Workers -.-> Obs
```

---

## 1.3 Core Component Responsibilities

### 1. Client / Caller Services
* Submits one-off, delayed, recurring (cron), or DAG-chained job definitions with caller-supplied `Idempotency-Key` headers and JWT tokens.
* Queries job execution status, run history, and failure logs asynchronously after receiving an immediate `201 Created` / `202 Accepted` acknowledgement.

### 2. API & Ingestion Layer
* **Security & Deduplication:** Authenticates requests via stateless JWT validation and enforces caller-level `Idempotency-Key` deduplication to prevent duplicate job creation on network retries.
* **Lightweight Validation:** Validates payload structure, cron syntax, and basic parameter constraints without maintaining distributed in-memory DAG caches across nodes.
* **Fast Persistence:** Writes validated job definitions and dependency metadata to PostgreSQL and returns immediately, keeping ingestion decoupled from execution latency.

### 3. Scheduler / Coordinator
* **Leader-Guarded Time & Sweep Loops:** Uses active leader election so only one coordinator evaluates due cron expressions (enforcing `UNIQUE(job_id, scheduled_for)`) and sweeps expired worker leases.
* **DAG Dependency Engine:** Evaluates dependency graphs at runtime—detecting invalid cycles, unlocking downstream runs once all `dependsOn` parent runs succeed, and cascading `FAILED` status downstream if an upstream dependency fails.
* **Queue Preparation:** Promotes eligible, unblocked runs (`WAITING_FOR_DEPS` -> `PENDING`) into the ready queue seam for the Worker Pool without executing heavy job payloads itself.

### 4. Worker Pool Service
* **Bounded Concurrency Control:** Uses Java 21 Virtual Threads paired with explicit concurrency caps/semaphores so traffic bursts never spawn unbounded threads or exhaust database/socket pools.
* **Safe Queue Claiming:** Pulls ready runs in bounded batches from PostgreSQL using `SELECT ... FOR UPDATE SKIP LOCKED` inside short transactions, immediately marking runs `RUNNING` before releasing DB locks.
* **Liveness & Monitoring:** Emits periodic worker heartbeats (`5–10s`) to renew active run leases, enforces hard execution timeouts, coordinates graceful shutdown draining (`15–30s`), and exposes worker-level observability metrics.

### 5. Job Handlers / Playbooks (`JobHandler` Interface)
* **Modular Execution Contracts:** Encapsulates job-type-specific execution steps behind a common `JobHandler` interface, keeping the core worker loop agnostic to business logic.
* **Self-Contained Service Wiring:** Each handler coordinates only the sub-services required for its `jobType` (e.g., an HTTP client for `WEBHOOK` jobs, or connection, template-parsing, and dispatch services for `SEND_EMAIL` jobs) and returns structured execution outcomes (status codes, summaries, retryable vs. fatal errors).

### 6. Persistence & Observability Stack
* **PostgreSQL Primary (and Optional Read Replica):** Provides ACID durability, unique constraints for idempotency/cron ticks, `SKIP LOCKED` queue semantics, and lease timestamps on primary, while optionally serving read-heavy history/log queries from replicas.
* **Observability (Actuator, Prometheus, Grafana):** Collects live operational metrics (queue depth, active workers, dispatch/execution latency, retries, DLQ counts) alongside structured correlation logs (`job_id`, `run_id`).

---

## 1.4 End-to-End Execution Flow

1. **Submission:** Client sends `POST /jobs` with a JWT and `Idempotency-Key`. The API layer validates the payload, persists the job definition and dependency links to PostgreSQL, and returns `201 Created` / `202 Accepted`.
2. **Scheduling & Readiness:** The Scheduler evaluates due cron schedules (inserting `PENDING` runs) and resolves parent-only DAG dependencies—promoting `WAITING_FOR_DEPS` runs to `PENDING` when parents succeed, or routing cyclic/upstream-failed runs to `FAILED` (DLQ).
3. **Claiming:** A Worker Pool poller claims a bounded batch of ready runs via `SELECT ... FOR UPDATE SKIP LOCKED`, updates them to `RUNNING` with a lease owner and timestamp, and commits immediately.
4. **Execution & Heartbeats:** A virtual thread hydrates the run context, starts periodic heartbeat ticks, and invokes the matching `JobHandler` playbook (with a hard timeout).
5. **Completion or Recovery:**
   * **Success:** Run is marked `SUCCEEDED` with output metadata, unblocking any downstream DAG dependents.
   * **Failure / Timeout:** Retried with exponential backoff up to `maxRetries`, or moved to `FAILED` (DLQ) with downstream failure cascading.
   * **Node Crash:** If heartbeats stop past the `30s` lease window, the leader's stale-lease reaper reclaims and re-queues/fails the orphaned run.