package com.distributedjobscheduler.application;

import com.distributedjobscheduler.domain.Job;
import com.distributedjobscheduler.domain.JobRun;

public record TriggerJobResult(Job job, JobRun run) {
}
