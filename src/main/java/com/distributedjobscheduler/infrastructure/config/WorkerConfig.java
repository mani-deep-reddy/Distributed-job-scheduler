package com.distributedjobscheduler.infrastructure.config;

import com.distributedjobscheduler.application.worker.WorkerInstanceId;
import com.distributedjobscheduler.domain.policy.RetryBackoffPolicy;
import java.net.InetAddress;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Worker wiring.
 *
 * <p>Every node runs the same polling code; ownership is fenced in PostgreSQL by
 * {@code claimed_by_instance} rather than by deployment roles.
 */
@Configuration
@EnableConfigurationProperties(WorkerProperties.class)
public class WorkerConfig {

    @Bean
    public WorkerInstanceId workerInstanceId(WorkerProperties properties) {
        String configured = properties.instanceId();
        if (configured != null && !configured.isBlank()) {
            return new WorkerInstanceId(configured);
        }

        // Host + PID distinguishes local multi-worker tests; the random suffix
        // prevents identity reuse after a restart that happens to keep the PID.
        String generated = hostName() + "-" + ProcessHandle.current().pid() + "-" + UUID.randomUUID();
        return new WorkerInstanceId(generated.length() <= 128
                ? generated
                : generated.substring(0, 128));
    }

    @Bean
    public RetryBackoffPolicy retryBackoffPolicy(WorkerProperties properties) {
        // Jitter is sourced per call so retries from the same worker are not
        // synchronized to the same millisecond.
        return new RetryBackoffPolicy(
                properties.retry().maxBackoff(),
                properties.retry().jitterRatio(),
                () -> ThreadLocalRandom.current().nextDouble());
    }

    private String hostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "unknown-host";
        }
    }
}
