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
package com.alibaba.compileflow.durable.spring.boot.autoconfigure;

import com.alibaba.compileflow.durable.api.DurableProcessEngine.WorkerState;
import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.common.diagnostics.SafeFailureDiagnostics;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;

/**
 * Adapts Spring startup and shutdown timing to the framework-neutral worker owner.
 */
public final class DurableWorkerLifecycle implements SmartLifecycle {
    private static final Logger LOGGER = LoggerFactory.getLogger(DurableWorkerLifecycle.class);
    private final DurableProcessEngine engine;

    public DurableWorkerLifecycle(DurableProcessEngine engine) {
        this.engine = Objects.requireNonNull(engine, "engine");
    }

    @Override
    public void start() {
        engine.startWorkers();
    }

    @Override
    public void stop() {
        engine.stopWorkers();
    }

    @Override
    public void stop(Runnable callback) {
        Objects.requireNonNull(callback, "callback");
        engine
            .stopWorkersAsync()
            .whenComplete((ignored, failure) -> {
                try {
                    if (failure != null) {
                        BestEffortLogging.run(() -> LOGGER.error("Durable worker shutdown failed after termination: "
                                + "diagnostic={}", SafeFailureDiagnostics.summarize(failure)));
                    }
                } finally {
                    callback.run();
                }
            });
    }

    @Override
    public boolean isRunning() {
        WorkerState state = engine.workerState();
        return state == WorkerState.RUNNING || state == WorkerState.STOPPING;
    }

    @Override
    public int getPhase() {
        return DEFAULT_PHASE - 1500;
    }
}
