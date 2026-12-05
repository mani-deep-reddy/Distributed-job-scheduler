package com.distributedjobscheduler.application.scheduler;

/**
 * Minimal sweep result used for metrics and test assertions.
 *
 * @param inspected number of candidate rows examined by the phase
 * @param changed number of rows actually transitioned or materialized
 */
public record SweepSummary(int inspected, int changed) {

    public static SweepSummary empty() {
        return new SweepSummary(0, 0);
    }
}
