package com.distributedjobscheduler.application.worker;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Pins worker time so lease and backoff assertions are deterministic.
 */
@TestConfiguration
public class WorkerTestClockConfig {

    public static final Instant FIXED_NOW = Instant.parse("2026-01-01T00:10:00Z");

    @Bean
    @Primary
    public Clock fixedClock() {
        return Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
    }
}
