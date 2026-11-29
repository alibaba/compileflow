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
package com.alibaba.compileflow.engine.core.concurrent;

import java.util.Objects;
import java.util.concurrent.RejectedExecutionHandler;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.LongSupplier;

/**
 * Live observations for one engine-owned bounded executor.
 *
 * @author yusu
 */
public final class ProcessExecutorMetrics {
    private final LongSupplier active;
    private final LongSupplier pending;
    private final LongAdder rejected = new LongAdder();

    ProcessExecutorMetrics(ThreadPoolExecutor executor) {
        this(executor, executor::getActiveCount, () -> executor.getQueue().size());
    }

    ProcessExecutorMetrics(ThreadPoolExecutor executor, LongSupplier active, LongSupplier pending) {
        Objects.requireNonNull(executor, "executor");
        this.active = Objects.requireNonNull(active, "active");
        this.pending = Objects.requireNonNull(pending, "pending");
        RejectedExecutionHandler delegate = executor.getRejectedExecutionHandler();
        executor.setRejectedExecutionHandler((task, pool) -> {
            rejected.increment();
            delegate.rejectedExecution(task, pool);
        });
    }

    /**
     * Returns the approximate number of occupied execution slots. A coordinator slot includes
     * admitted work being handed to a worker after the preceding computation completed.
     *
     * @return active task count
     */
    public long activeCount() {
        return active.getAsLong();
    }

    /**
     * Returns the number of tasks waiting beyond the executor's execution capacity.
     *
     * @return pending task count
     */
    public long pendingCount() {
        return pending.getAsLong();
    }

    /**
     * Returns the cumulative number of rejected submissions for this executor.
     *
     * @return rejected submission count
     */
    public long rejectedCount() {
        return rejected.sum();
    }
}
