package com.distributedjobscheduler.domain.policy;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class ReplayPolicyTest {

    @Test
    void graphAndPayloadFailuresAreNotReplayable() {
        assertThat(ReplayPolicy.isReplayable(JobFailureCode.CYCLE_DETECTED)).isFalse();
        assertThat(ReplayPolicy.isReplayable(JobFailureCode.MISSING_DEPENDENCY)).isFalse();
        assertThat(ReplayPolicy.isReplayable(JobFailureCode.INVALID_DEPENDENCY_TYPE)).isFalse();
        assertThat(ReplayPolicy.isReplayable(JobFailureCode.UPSTREAM_FAILED)).isFalse();
        assertThat(ReplayPolicy.isReplayable(JobFailureCode.UPSTREAM_CANCELLED)).isFalse();
        assertThat(ReplayPolicy.isReplayable(JobFailureCode.INVALID_PAYLOAD)).isFalse();
    }

    @Test
    void transientAndUnknownFailuresRemainReplayable() {
        assertThat(ReplayPolicy.isReplayable(JobFailureCode.EXECUTION_TIMEOUT)).isTrue();
        assertThat(ReplayPolicy.isReplayable(JobFailureCode.HANDLER_FAILURE)).isTrue();
        assertThat(ReplayPolicy.isReplayable(JobFailureCode.LEASE_EXPIRED)).isTrue();
        assertThat(ReplayPolicy.isReplayable("LEGACY_CODE")).isTrue();
        assertThat(ReplayPolicy.isReplayable(null)).isTrue();
    }
}
