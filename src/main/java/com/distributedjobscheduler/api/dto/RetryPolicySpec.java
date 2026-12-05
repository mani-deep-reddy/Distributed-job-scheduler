package com.distributedjobscheduler.api.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

public record RetryPolicySpec(
        @Min(0) Integer maxRetries,
        @PositiveOrZero Long backoffBaseMs,
        @Positive Long timeoutMs) {
}
