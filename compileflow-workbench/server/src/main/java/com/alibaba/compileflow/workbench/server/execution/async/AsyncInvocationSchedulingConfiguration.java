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
package com.alibaba.compileflow.workbench.server.execution.async;

import com.alibaba.compileflow.workbench.server.config.CompileFlowWorkbenchServerProperties;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.springframework.beans.factory.annotation.Qualifier;
import com.alibaba.compileflow.workbench.server.config.ConditionalOnWorkbenchExecution;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties.Target;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.Trigger;
import org.springframework.scheduling.TriggerContext;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/**
 * Schedules async invocation dispatch and lease maintenance.
 *
 * @author yusu
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnWorkbenchExecution(Target.PROCESS)
final class AsyncInvocationSchedulingConfiguration implements SchedulingConfigurer {
    static final String SCHEDULER_BEAN_NAME = "asyncInvocationTaskScheduler";
    static final int SCHEDULER_PHASE = AsyncInvocationWorker.LIFECYCLE_PHASE - 1;
    private static final int SCHEDULER_THREADS = 3;
    private static final Duration BACKLOG_YIELD = Duration.ofMillis(1);
    private final AsyncInvocationWorker worker;
    private final CompileFlowWorkbenchServerProperties.AsyncInvocation properties;
    private final TaskScheduler scheduler;

    AsyncInvocationSchedulingConfiguration(AsyncInvocationWorker worker,
            CompileFlowWorkbenchServerProperties serverProperties,
            @Qualifier(SCHEDULER_BEAN_NAME) TaskScheduler scheduler) {
        this.worker = worker;
        this.properties = serverProperties.getAsyncInvocation();
        this.scheduler = scheduler;
    }

    @Bean(name = SCHEDULER_BEAN_NAME)
    static ThreadPoolTaskScheduler asyncInvocationTaskScheduler() {
        ThreadPoolTaskScheduler scheduler = new InvocationTaskScheduler();
        scheduler.setPoolSize(SCHEDULER_THREADS);
        scheduler.setThreadNamePrefix("compileflow-async-scheduler-");
        scheduler.setDaemon(true);
        scheduler.setRemoveOnCancelPolicy(true);
        // Context close stops new claims, but renewal must survive until worker drain completes.
        scheduler.setAcceptTasksAfterContextClose(true);
        scheduler.setWaitForTasksToCompleteOnShutdown(false);
        scheduler.setPhase(SCHEDULER_PHASE);
        return scheduler;
    }

    private static void addFixedDelayTask(ScheduledTaskRegistrar taskRegistrar, Runnable task, Duration interval) {
        taskRegistrar.addFixedDelayTask(new FixedDelayTask(task, interval, randomInitialDelay(interval)));
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar taskRegistrar) {
        taskRegistrar.setScheduler(scheduler);
        AdaptiveTask dispatch = new AdaptiveTask(() -> worker.isAcceptingWork(), worker::dispatchQueuedInvocations,
                properties.getDispatchInterval());
        taskRegistrar.addTriggerTask(dispatch, dispatch);
        addFixedDelayTask(taskRegistrar, whenWorkerRunning(worker::renewLocalRunningLeases),
                properties.leaseRenewalDelay());
        AdaptiveTask recovery = new AdaptiveTask(() -> worker.isAcceptingWork(),
                worker::recoverExpiredRunningInvocations, properties.getLeaseRecoveryInterval());
        taskRegistrar.addTriggerTask(recovery, recovery);
    }

    private Runnable whenWorkerRunning(Runnable task) {
        return () -> {
            if (worker.isRunning()) {
                task.run();
            }
        };
    }

    private static Duration randomInitialDelay(Duration interval) {
        long upper = interval.toNanos();
        return upper <= 1L ? Duration.ZERO : Duration.ofNanos(ThreadLocalRandom.current().nextLong(upper));
    }

    /**
     * Keeps borrowed worker dependencies alive until maintenance tasks have actually returned.
     */
    private static final class InvocationTaskScheduler extends ThreadPoolTaskScheduler {
        private static final long serialVersionUID = 1L;
        private static final ThreadLocal<InvocationTaskScheduler> CURRENT_TASK = new ThreadLocal<>();

        @Override
        protected void beforeExecute(Thread thread, Runnable task) {
            super.beforeExecute(thread, task);
            CURRENT_TASK.set(this);
        }

        @Override
        protected void afterExecute(Runnable task, Throwable failure) {
            try {
                super.afterExecute(task, failure);
            } finally {
                CURRENT_TASK.remove();
            }
        }

        @Override
        public void shutdown() {
            if (CURRENT_TASK.get() == this) {
                throw new IllegalStateException("Async invocation scheduler cannot be shut down from its own task");
            }
            ScheduledExecutorService executor;
            try {
                executor = getScheduledExecutor();
            } catch (IllegalStateException notInitialized) {
                // Spring may destroy a bean before its executor has been initialized.
                super.shutdown();
                return;
            }
            super.shutdown();
            boolean interrupted = false;
            try {
                while (!executor.isTerminated()) {
                    try {
                        executor.awaitTermination(Long.MAX_VALUE, TimeUnit.NANOSECONDS);
                    } catch (InterruptedException requested) {
                        interrupted = true;
                    }
                }
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private static final class AdaptiveTask implements Runnable, Trigger {
        private final BooleanSupplier enabled;
        private final BooleanSupplier work;
        private final Duration idleDelay;
        private final Duration initialDelay;
        private final AtomicBoolean saturated = new AtomicBoolean();

        private AdaptiveTask(BooleanSupplier enabled, BooleanSupplier work, Duration idleDelay) {
            this.enabled = Objects.requireNonNull(enabled, "enabled");
            this.work = Objects.requireNonNull(work, "work");
            this.idleDelay = Objects.requireNonNull(idleDelay, "idleDelay");
            this.initialDelay = randomInitialDelay(idleDelay);
        }

        @Override
        public void run() {
            // A failed cycle must not retain the previous cycle's fast backlog cadence.
            saturated.set(false);
            saturated.set(enabled.getAsBoolean() && work.getAsBoolean());
        }

        @Override
        public Instant nextExecution(TriggerContext context) {
            Instant completed = context.lastCompletion();
            if (completed == null) {
                return context.getClock().instant().plus(initialDelay);
            }
            return completed.plus(saturated.get() ? BACKLOG_YIELD : idleDelay);
        }
    }
}
