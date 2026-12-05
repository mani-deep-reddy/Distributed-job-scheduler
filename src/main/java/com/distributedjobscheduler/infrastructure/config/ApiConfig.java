package com.distributedjobscheduler.infrastructure.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * API-layer infrastructure wiring.
 *
 * <p>Rate-limit counters are stored in PostgreSQL, so this configuration only binds
 * the limits; the counting service owns its own short transaction.
 */
@Configuration
@EnableConfigurationProperties(RateLimitProperties.class)
public class ApiConfig {
}
