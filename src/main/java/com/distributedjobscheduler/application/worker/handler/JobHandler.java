package com.distributedjobscheduler.application.worker.handler;

/**
 * Execution SPI for one job type.
 *
 * <p>Implementations are stateless Spring beans. The registry deserializes the
 * JSONB payload into {@link #payloadType()} before calling {@link #execute}, and
 * the dispatcher owns lease renewal, timeout enforcement, and outcome commits.
 */
public interface JobHandler<P> {

    String jobType();

    Class<P> payloadType();

    JobExecutionResult execute(P payload, JobExecutionContext context) throws Exception;
}
