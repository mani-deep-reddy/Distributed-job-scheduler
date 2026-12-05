package com.distributedjobscheduler.domain.policy;

/**
 * Claim ordering priority. The worker claim query orders {@code HIGH > MEDIUM > LOW}
 * and relies on age-based starvation guards so old low-priority runs still surface.
 */
public enum Priority {
    HIGH,
    MEDIUM,
    LOW
}
