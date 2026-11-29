/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.alibaba.compileflow.workbench.server.durable;

import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.run.ProcessRunCursor;
import com.alibaba.compileflow.durable.api.run.ProcessRunQuery;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.workbench.server.config.WorkbenchPreviewProperties;
import java.time.Clock;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import com.alibaba.compileflow.workbench.server.config.ConditionalOnWorkbenchExecution;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties.Target;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties.Environment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Requests cancellation of expired preview Runs. It never deletes state or resolves uncertain Effects.
 * The disposable scan cursor is not a second Run authority and restarts safely after a host restart.
 */
@Component
@ConditionalOnWorkbenchExecution(value = Target.DURABLE, environment = Environment.PREVIEW)
public final class DurablePreviewReaper {
    private final DurableProcessEngine engine;
    private final WorkbenchPreviewProperties policy;
    private final Clock clock;
    private ProcessRunCursor cursor;

    @Autowired
    public DurablePreviewReaper(DurableProcessEngine engine, WorkbenchPreviewProperties policy) {
        this(engine, policy, Clock.systemUTC());
    }

    DurablePreviewReaper(DurableProcessEngine engine, WorkbenchPreviewProperties policy, Clock clock) {
        this.engine = engine;
        this.policy = policy;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${compileflow.workbench.preview.sweep-interval:30s}")
    public synchronized void sweep() {
        var page = engine.listRuns(
                new ProcessRunQuery(ProcessRef.DEFAULT_NAMESPACE, null,
                        Set.of(ProcessRunStatus.RUNNABLE, ProcessRunStatus.RUNNING, ProcessRunStatus.WAITING), cursor,
                        policy.pageSize()));
        var cutoff = clock.instant().minus(policy.maxRunAge());
        for (var run : page.items()) {
            if (run.createdAt().isBefore(cutoff) && run.termination() == null) {
                engine.cancel(run.runId());
            }
        }
        cursor = page.nextCursor();
    }
}
