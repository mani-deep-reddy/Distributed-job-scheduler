package com.distributedjobscheduler.application.scheduler;

/** Ordered coordinator sweep phases; also used as a metrics tag. */
public enum SweepPhase {
    CRON,
    DAG,
    RETRY,
    STALE_LEASE
}
