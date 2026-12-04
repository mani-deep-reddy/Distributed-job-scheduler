# 03 — Distributed & Async Execution (v1 HLD)

## 1. Purpose & Scope
This document defines how stateless Spring Boot nodes coordinate leader responsibilities, claim queued runs safely, bound concurrency and database connections, and recover from crashes or graceful shutdowns in the Distributed Job Scheduler (v1).

- **In Scope:** PostgreSQL-backed leader election, pull-based `SELECT ... FOR UPDATE SKIP LOCKED` queue claiming, Java 21 virtual thread concurrency caps, HikariCP connection budgeting, worker heartbeats with optimistic fencing, retry/DLQ transitions, and `SIGTERM` graceful draining.
- **Out of Scope (v1):** Multi-round leader voting based on live worker counts, external outbound dispatch queues, and distributed consensus engines (e.g., ZooKeeper/Raft).

---

## 2. Leader Election & Singleton Coordination

- **Atomic PostgreSQL Lease:** Leader election uses a single row/lease (`leader_instance_id`, `lease_expires_at`) acquired and periodically renewed via an atomic upsert (`WHERE lease_expires_at < NOW()` or `leader_instance_id = :myInstanceId`).
- **Why No Worker-Load Voting:** The leader performs lightweight metadata sweeps rather than heavy task execution. Atomic lease grabbing avoids two-phase reporting barriers, clock-skew races, and frequent leadership flapping while failing over automatically if the leader stops renewing.
- **Leader Responsibilities:**
  - Evaluate due recurring cron schedules and insert discrete `PENDING` runs (`UNIQUE(job_id, scheduled_for)`).
  - Resolve DAG parent dependencies (promoting ready runs or cascading `FAILED` state when upstream dependencies fail).
  - Sweep expired worker leases (`WHERE status = 'RUNNING' AND lease_expires_at < NOW()`).

---

## 3. Queue Claiming & Pull-Based Distribution

- **Pull-Based `SKIP LOCKED`:** Worker pools query PostgreSQL directly using `SELECT ... FOR UPDATE SKIP LOCKED` ordered by priority tier (`HIGH`, `MEDIUM`, `LOW`) and due timestamp, atomically transitioning claimed runs to `RUNNING` with `claimed_by_instance` and `lease_expires_at`.
- **Configurable Batch Size:** Workers claim up to `claimBatchSize` runs per transaction (defaulting to `1` in v1 for simplicity, cross-node fairness, and minimal crash blast radius, while remaining configurable for burst load benchmarks).

---

## 4. Bounded Concurrency & Resource Budgeting

- **Virtual Threads + Local Semaphore:** Each replica executes I/O-bound `JobHandler` tasks on Java 21 virtual threads gated by a local per-replica `Semaphore`. Workers only poll when free permits exist, naturally balancing load across replicas without centralized quota tracking.
- **HikariCP Connection Budgeting:** Local worker concurrency is sized around the replica's HikariCP pool budget, reserving dedicated connection headroom for:
  - Synchronous REST API ingress (`POST /jobs`, status reads), and
  - Background leader sweeps and worker lease heartbeats (preventing heartbeat starvation under heavy worker load).
- **Payload, Timeout & Outbound Pacing Bounds:**
  - API ingestion enforces a maximum payload size limit to protect JVM heap and GC stability under high concurrency.
  - Handlers enforce hard execution timeouts and in-process per-`jobType` outbound rate pacing, keeping workers responsible for runs end-to-end in v1 (with a dedicated outbound dispatch queue noted as a v2 scaling option).

---

## 5. Heartbeats, Leases, Graceful Failure & Shutdown

- **Leases & Optimistic Fencing:**
  - Claimed runs receive a short lease (`30s`) renewed every `5–10s` by a lightweight background heartbeat while the virtual thread executes.
  - Final completion updates enforce an optimistic ownership predicate (`WHERE id = :runId AND status = 'RUNNING' AND claimed_by_instance = :myInstanceId`) so a frozen or late-waking worker never overwrites a run already reclaimed after lease expiry.
- **Graceful Failure (Retry vs. DLQ):**
  - Retryable errors and handler timeouts increment `attempt` and reschedule the run (`next_retry_at = NOW() + exponentialBackoff + jitter`) up to `maxRetries`.
  - Non-retryable errors or exhausted retries transition the run to `FAILED` (DLQ), persist structured failure diagnostics, and cascade failure to downstream DAG dependents.
- **Graceful Shutdown (`SIGTERM`):**
  - On receiving `SIGTERM`, the instance immediately stops polling for new runs and releases its leader lease if held.
  - In-flight virtual threads get a bounded drain window (`15–30s`) to complete and commit their final state.
  - Any straggler runs still unfinished when the drain window expires are released back to `PENDING` without penalizing user retry counts.