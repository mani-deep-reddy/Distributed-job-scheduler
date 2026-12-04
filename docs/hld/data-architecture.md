# 04 — Data & Storage Architecture (v1 HLD)

## 1. Purpose & Scope
This document defines the high-level data model, logical entity boundaries, and storage/indexing principles for the Distributed Job Scheduler (v1) using PostgreSQL as the single source of truth.

- **In Scope:** Logical separation of job definitions/schedules, parent-only one-off DAG dependencies, execution runs/queue state, and leader lease state; ACID invariants; targeted access paths; and payload size bounds.
- **Out of Scope (v1):** Column-level DDL/LLD specifications, external event/payload brokers (such as Kafka, since v1 jobs are stateless), database or application sharding/consistent hashing, and multi-region active-active replication.

---

## 2. Logical Entity-Relationship Overview

```mermaid
erDiagram
    JOBS ||--o{ JOB_RUNS : "spawns"
    JOBS ||--o{ JOB_DEPENDENCIES : "declares_parents"
    JOBS ||--o{ JOB_DEPENDENCIES : "referenced_as_parent"

    JOBS {
    }

    JOB_DEPENDENCIES {
    }

    JOB_RUNS {
    }

    SCHEDULER_LEADER {
    }
```

---

## 3. Core Logical Entities & Separation of Concerns

- **Job Definitions & Schedules (`JOBS`):** Captures the static or recurring job blueprint (owner, idempotency key, job type, bounded payload, schedule config, lifecycle state, priority, and retry/timeout policy). Keeping blueprints separate from execution runs prevents recurring schedules from colliding or overwriting run history.
- **DAG Dependency Relationships (`JOB_DEPENDENCIES`):** Models parent-only dependency edges where a job declares its upstream parent prerequisites (supporting multiple upstream parents per job, scoped to one-off workflows in v1). Parent jobs stay completely decoupled without storing downstream child lists, and no external payload broker is needed in v1 because jobs execute statelessly.
- **Execution Runs & Queue Seam (`JOB_RUNS`):** Represents each discrete execution attempt or schedule tick, acting as the central queue seam for claiming, heartbeats, retries, and dead-letter (`FAILED`) routing.
- **Leader Coordination State (`SCHEDULER_LEADER`):** Standalone singleton lease state tracking the active leader instance and lease expiration timestamp for cron evaluation, DAG progression, and stale-lease sweeping.

---

## 4. HLD Persistence & Indexing Principles

- **Single PostgreSQL Source of Truth:** Enforces ACID state transitions, caller idempotency uniqueness, and row-level queue claiming (`SELECT ... FOR UPDATE SKIP LOCKED`) without external coordination stores or v1 sharding complexity.
- **Targeted Access Paths:** Focuses indexing and query design on the system's core hot paths:
  - Claimable-queue lookup ordered by priority and due/retry time.
  - Active-lease sweep lookup by lease expiration timestamp.
  - Upstream parent readiness checks when evaluating whether a dependent job can transition to `PENDING` (and parent-reference lookups when cascading failure or cancellation).
- **Payload Bounds & Worker Availability:** Enforces maximum payload size limits at API ingestion to protect JVM heap and GC stability under concurrency while keeping payloads readily available in PostgreSQL for stateless workers.