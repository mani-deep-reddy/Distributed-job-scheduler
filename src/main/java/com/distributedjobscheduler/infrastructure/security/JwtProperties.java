package com.distributedjobscheduler.infrastructure.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Externalized JWT settings. The issuer defaults to a stable service name so tokens
 * from other issuers are rejected even if they share a signing key.
 */
@ConfigurationProperties(prefix = "security.jwt")
public record JwtProperties(String secret, String issuer) {

    public JwtProperties {
        if (issuer == null || issuer.isBlank()) {
            issuer = "distributed-job-scheduler";
        }
    }
}
