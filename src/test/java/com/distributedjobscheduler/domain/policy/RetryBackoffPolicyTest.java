package com.distributedjobscheduler.domain.policy;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RetryBackoffPolicyTest {

    private static final Duration MAX_BACKOFF = Duration.ofMinutes(1);

    @Test
    void exponentialDelayGrowsPerAttempt() {
        RetryBackoffPolicy policy = policy(0.0);

        assertThat(policy.delay(Priority.HIGH, 1, 1_000L)).isEqualTo(Duration.ofSeconds(1));
        assertThat(policy.delay(Priority.HIGH, 2, 1_000L)).isEqualTo(Duration.ofSeconds(2));
        assertThat(policy.delay(Priority.HIGH, 3, 1_000L)).isEqualTo(Duration.ofSeconds(4));
    }

    @Test
    void lowerPriorityUsesLongerEffectiveBase() {
        RetryBackoffPolicy policy = policy(0.0);

        assertThat(policy.delay(Priority.MEDIUM, 1, 1_000L)).isEqualTo(Duration.ofSeconds(2));
        assertThat(policy.delay(Priority.LOW, 1, 1_000L)).isEqualTo(Duration.ofSeconds(4));
    }

    @Test
    void delayIsCappedAtMaxBackoff() {
        RetryBackoffPolicy policy = policy(0.0);

        assertThat(policy.delay(Priority.HIGH, 20, 1_000L)).isEqualTo(MAX_BACKOFF);
    }

    @Test
    void jitterStaysWithinConfiguredBound() {
        assertThat(policy(1.0).delay(Priority.HIGH, 1, 1_000L))
                .isEqualTo(Duration.ofMillis(1_200));
        assertThat(policy(0.5).delay(Priority.HIGH, 1, 1_000L))
                .isEqualTo(Duration.ofMillis(1_100));
    }

    @Test
    void zeroBaseProducesNoDelay() {
        assertThat(policy(0.2).delay(Priority.HIGH, 3, 0L)).isZero();
    }

    @Test
    void rejectsInvalidInputs() {
        assertThatThrownBy(() -> policy(0.0).delay(Priority.HIGH, 0, 1_000L))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetryBackoffPolicy(
                Duration.ofSeconds(1), 1.5, () -> 0.0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RetryBackoffPolicy(
                Duration.ZERO, 0.2, () -> 0.0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private RetryBackoffPolicy policy(double jitter) {
        return new RetryBackoffPolicy(MAX_BACKOFF, 0.2, () -> jitter);
    }
}
