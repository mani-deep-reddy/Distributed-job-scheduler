package com.distributedjobscheduler.application.scheduler;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Pins scheduler time so due/not-due assertions are deterministic.
 */
@TestConfiguration
public class SchedulerTestClockConfig {

    public static final Instant FIXED_NOW = Instant.parse("2026-01-01T00:10:00Z");

    @Bean
    @Primary
    public Clock fixedClock() {
        return Clock.fixed(FIXED_NOW, ZoneOffset.UTC);
    }
}
