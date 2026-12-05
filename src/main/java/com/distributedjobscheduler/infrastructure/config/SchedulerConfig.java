package com.distributedjobscheduler.infrastructure.config;

import com.distributedjobscheduler.application.scheduler.SchedulerInstanceId;
import java.net.InetAddress;
import java.util.UUID;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.SimpleAsyncTaskScheduler;

/**
 * Scheduler wiring.
 *
 * <p>Only one instance in a cluster may run sweeps; leadership is enforced inside
 * {@code LeaderElectionService}, not by deploying different code per node.
 */
@Configuration
@EnableScheduling
@EnableConfigurationProperties(SchedulerProperties.class)
public class SchedulerConfig {

    @Bean
    public SchedulerInstanceId schedulerInstanceId(SchedulerProperties properties) {
        String configured = properties.instanceId();
        if (configured != null && !configured.isBlank()) {
            return new SchedulerInstanceId(configured);
        }

        // Host + PID makes local multi-instance tests distinguishable; the random
        // suffix keeps identity unique across restarts that reuse a PID.
        String generated = hostName() + "-" + ProcessHandle.current().pid() + "-" + UUID.randomUUID();
        return new SchedulerInstanceId(generated.length() <= 128
                ? generated
                : generated.substring(0, 128));
    }

    @Bean
    public SimpleAsyncTaskScheduler taskScheduler() {
        // Sweeps are short blocking JDBC calls; virtual threads avoid tying up a
        // platform thread per scheduled task while the pool stays bounded.
        SimpleAsyncTaskScheduler scheduler = new SimpleAsyncTaskScheduler();
        scheduler.setVirtualThreads(true);
        scheduler.setThreadNamePrefix("scheduler-");
        return scheduler;
    }

    private String hostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "unknown-host";
        }
    }
}
