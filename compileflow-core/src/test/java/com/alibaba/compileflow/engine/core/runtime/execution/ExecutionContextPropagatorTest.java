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
package com.alibaba.compileflow.engine.core.runtime.execution;

import static com.alibaba.compileflow.engine.core.runtime.RuntimeTestFixtures.rejectingProcessCallInvoker;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessExecutorConfig;
import com.alibaba.compileflow.engine.core.concurrent.ProcessEngineExecutors;
import com.alibaba.compileflow.engine.core.runtime.context.EngineExecutionContext;
import com.alibaba.compileflow.engine.core.runtime.context.EngineExecutionContextHolder;
import com.alibaba.compileflow.engine.core.runtime.context.EngineExecutionScope;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.spi.execution.ProcessContextPropagator;
import com.alibaba.compileflow.engine.spi.execution.ActionExecutionContext;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class ExecutionContextPropagatorTest {
    private static final ThreadLocal<String> AMBIENT = new ThreadLocal<>();
    private ProcessEngineExecutors engineExecutors;
    private ExecutorService worker;

    @AfterEach
    void tearDown() throws InterruptedException {
        AMBIENT.remove();
        try {
            if (worker != null) {
                worker.shutdownNow();
                assertThat(worker.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            }
        } finally {
            if (engineExecutors != null) {
                engineExecutors.close();
            }
        }
    }

    @Test
    void nullContextClassLoaderReplacesWorkerLoaderAndRestoresItAfterward() throws Exception {
        worker = Executors.newSingleThreadExecutor();
        ClassLoader workerLoader = new ClassLoader(getClass().getClassLoader()) {
        };
        worker
            .submit(() -> Thread.currentThread().setContextClassLoader(workerLoader))
            .get(5, TimeUnit.SECONDS);
        ClassLoader callerLoader = Thread.currentThread().getContextClassLoader();
        ExecutionContextPropagator.ContextSnapshot snapshot;
        try {
            Thread.currentThread().setContextClassLoader(null);
            snapshot = ExecutionContextPropagator.capture(false);
        } finally {
            Thread.currentThread().setContextClassLoader(callerLoader);
        }

        Callable<ClassLoader> task = () -> Thread.currentThread().getContextClassLoader();
        assertThat(worker.submit(ExecutionContextPropagator.wrap(task, snapshot)).get(5, TimeUnit.SECONDS)).isNull();
        assertThat(worker.submit(task).get(5, TimeUnit.SECONDS)).isSameAs(workerLoader);
    }

    @Test
    void applicationContextIsBoundForTheTaskAndWorkerContextIsRestored() throws Exception {
        worker = Executors.newSingleThreadExecutor();
        worker
            .submit(() -> AMBIENT.set("worker"))
            .get(5, TimeUnit.SECONDS);
        engineExecutors = ProcessEngineExecutors.create("context-propagation-test",
                ProcessExecutorConfig.builder().runtimeLoadMaxConcurrency(1).actionTimeoutMaxConcurrency(1).build());
        EngineExecutionContext context = EngineExecutionContext
            .builder()
            .namespace("default")
            .processCode("context.process")
            .modelType(ProcessModelType.TBBPM)
            .processCallInvoker(rejectingProcessCallInvoker())
            .executors(engineExecutors)
            .componentResolver(ProcessComponentResolver.disabled())
            .scriptExecutors(ScriptExecutorRegistry.from(List.of()))
            .contextPropagator(threadLocalPropagator())
            .build();

        AMBIENT.set("caller");
        ExecutionContextPropagator.ContextSnapshot snapshot;
        try (EngineExecutionScope scope = EngineExecutionScope.open(context)) {
            assertThat(scope.context()).isSameAs(context);
            snapshot = ExecutionContextPropagator.capture();
        }

        String observed =
                worker.submit(ExecutionContextPropagator.wrap(AMBIENT::get, snapshot)).get(5, TimeUnit.SECONDS);
        assertThat(observed).isEqualTo("caller");
        assertThat(worker.submit(AMBIENT::get).get(5, TimeUnit.SECONDS)).isEqualTo("worker");
    }

    @Test
    void leavesWorkerMdcUntouchedWhenItsSnapshotCannotBeRead() {
        MDC.setContextMap(Map.of("tenant", "caller"));
        var snapshot = ExecutionContextPropagator.capture(true);
        MDC.setContextMap(Map.of("tenant", "worker"));
        try {
            try (var mdc = mockStatic(MDC.class, CALLS_REAL_METHODS)) {
                mdc.when(MDC::getCopyOfContextMap).thenThrow(new IllegalStateException("capture failed"));
                ExecutionContextPropagator.wrap((Runnable) () -> assertThat(MDC.get("tenant")).isEqualTo("worker"),
                        snapshot).run();
            }
            assertThat(MDC.getCopyOfContextMap()).containsExactlyEntriesOf(Map.of("tenant", "worker"));
        } finally {
            MDC.clear();
        }
    }

    @Test
    void taskFailureRemainsPrimaryWhenContextCleanupAlsoFails() {
        IllegalStateException taskFailure = new IllegalStateException("task failed");
        IllegalArgumentException cleanupFailure = new IllegalArgumentException("cleanup failed");
        ExecutionContextPropagator.ContextSnapshot snapshot = new ExecutionContextPropagator.ContextSnapshot(Thread
            .currentThread()
            .getContextClassLoader(), null, null, null, null, () -> () -> {
            throw cleanupFailure;
        });
        Callable<Object> callable = () -> {
            throw taskFailure;
        };
        assertThatThrownBy(() -> ExecutionContextPropagator.wrap(callable, snapshot).call())
            .isSameAs(taskFailure)
            .hasSuppressedException(cleanupFailure);
        assertThat(ActionExecutionContext.currentOptional()).isEmpty();
        assertThat(EngineExecutionContextHolder.current()).isNull();

        IllegalStateException runnableFailure = new IllegalStateException("runnable failed");
        Runnable runnable = () -> {
            throw runnableFailure;
        };
        assertThatThrownBy(() -> ExecutionContextPropagator.wrap(runnable, snapshot).run())
            .isSameAs(runnableFailure)
            .hasSuppressedException(cleanupFailure);
        assertThat(ActionExecutionContext.currentOptional()).isEmpty();
        assertThat(EngineExecutionContextHolder.current()).isNull();
    }

    @Test
    void callablePreservesErrorWhenContextCleanupRethrowsTheSameInstance() {
        AssertionError failure = new AssertionError("shared task and cleanup failure");
        ExecutionContextPropagator.ContextSnapshot snapshot = new ExecutionContextPropagator.ContextSnapshot(Thread
            .currentThread()
            .getContextClassLoader(), null, null, null, null, () -> () -> {
            throw failure;
        });
        Callable<Object> callable = () -> {
            throw failure;
        };

        assertThatThrownBy(() -> ExecutionContextPropagator.wrap(callable, snapshot).call()).isSameAs(failure);
        assertThat(failure.getSuppressed()).isEmpty();
        assertThat(ActionExecutionContext.currentOptional()).isEmpty();
        assertThat(EngineExecutionContextHolder.current()).isNull();
    }

    @Test
    void runnablePreservesErrorWhenContextCleanupRethrowsTheSameInstance() {
        AssertionError failure = new AssertionError("shared task and cleanup failure");
        ExecutionContextPropagator.ContextSnapshot snapshot = new ExecutionContextPropagator.ContextSnapshot(Thread
            .currentThread()
            .getContextClassLoader(), null, null, null, null, () -> () -> {
            throw failure;
        });
        Runnable runnable = () -> {
            throw failure;
        };

        assertThatThrownBy(() -> ExecutionContextPropagator.wrap(runnable, snapshot).run()).isSameAs(failure);
        assertThat(failure.getSuppressed()).isEmpty();
        assertThat(ActionExecutionContext.currentOptional()).isEmpty();
        assertThat(EngineExecutionContextHolder.current()).isNull();
    }

    private static ProcessContextPropagator threadLocalPropagator() {
        return () -> {
            String captured = AMBIENT.get();
            return () -> {
                String previous = AMBIENT.get();
                setAmbient(captured);
                return () -> setAmbient(previous);
            };
        };
    }

    private static void setAmbient(String value) {
        if (value == null) {
            AMBIENT.remove();
        } else {
            AMBIENT.set(value);
        }
    }
}
