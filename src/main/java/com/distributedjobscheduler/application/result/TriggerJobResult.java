package com.distributedjobscheduler.application.result;

import com.distributedjobscheduler.domain.model.Job;
import com.distributedjobscheduler.domain.model.JobRun;

public record TriggerJobResult(Job job, JobRun run) {
}
