package com.distributedjobscheduler.application.service;

import com.distributedjobscheduler.application.exception.RateLimitExceededException;
import com.distributedjobscheduler.infrastructure.config.RateLimitProperties;
import com.distributedjobscheduler.infrastructure.persistence.RateLimitBucketRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ApiRateLimiterTest {

    private static final Instant NOW = Instant.parse("2026-01-01T00:00:15Z");

    private final RateLimitCounter counter = mock(RateLimitCounter.class);
    private final SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void disabledLimiterNeverTouchesTheDatabase() {
        ApiRateLimiter limiter = limiter(new RateLimitProperties(
                false, 2, Duration.ofMinutes(1), 0));

        assertThatCode(() -> limiter.checkIngestion("owner-a")).doesNotThrowAnyException();
        verify(counter, never()).consume(anyString(), any(), any());
    }

    @Test
    void requestsBelowTheLimitPass() {
        when(counter.consume(anyString(), any(), any())).thenReturn(snapshot(2));
        ApiRateLimiter limiter = limiter(new RateLimitProperties(
                true, 2, Duration.ofMinutes(1), 0));

        assertThatCode(() -> limiter.checkIngestion("owner-a")).doesNotThrowAnyException();
    }

    @Test
    void ownerLimitRejectionCarriesRetryAfterAndScope() {
        when(counter.consume(anyString(), any(), any())).thenReturn(snapshot(3));
        ApiRateLimiter limiter = limiter(new RateLimitProperties(
                true, 2, Duration.ofMinutes(1), 0));

        assertThatThrownBy(() -> limiter.checkIngestion("owner-a"))
                .isInstanceOfSatisfying(RateLimitExceededException.class, exception -> {
                    assertThat(exception.scope()).isEqualTo("api");
                    // NOW is 15s into a 60s aligned window -> 45s remain.
                    assertThat(exception.retryAfterSeconds()).isEqualTo(45L);
                });

        assertThat(meterRegistry.get("rate.limit.rejections")
                .tag("scope", "api")
                .counter()
                .count()).isEqualTo(1.0);
    }

    @Test
    void globalLimitRejectionIsLabelledAsGlobal() {
        when(counter.consume(anyString(), any(), any())).thenAnswer(invocation -> {
            String bucketKey = invocation.getArgument(0);
            return snapshot("global".equals(bucketKey) ? 3 : 1);
        });
        ApiRateLimiter limiter = limiter(new RateLimitProperties(
                true, 10, Duration.ofMinutes(1), 2));

        assertThatThrownBy(() -> limiter.checkIngestion("owner-a"))
                .isInstanceOfSatisfying(RateLimitExceededException.class,
                        exception -> assertThat(exception.scope()).isEqualTo("global"));

        assertThat(meterRegistry.get("rate.limit.rejections")
                .tag("scope", "global")
                .counter()
                .count()).isEqualTo(1.0);
    }

    private ApiRateLimiter limiter(RateLimitProperties properties) {
        return new ApiRateLimiter(counter, properties, clock, meterRegistry);
    }

    private RateLimitBucketRepository.BucketSnapshot snapshot(long count) {
        return new RateLimitBucketRepository.BucketSnapshot(count, NOW);
    }
}
