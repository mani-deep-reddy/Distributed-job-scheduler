package com.distributedjobscheduler.infrastructure.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Injects a {@link Clock} instead of calling {@link java.time.Instant#now()} directly,
 * so time-dependent ingestion and control logic can be tested deterministically.
 */
@Configuration
public class ClockConfig {

    @Bean
    public Clock clock() {
        return Clock.systemUTC();
    }
}
