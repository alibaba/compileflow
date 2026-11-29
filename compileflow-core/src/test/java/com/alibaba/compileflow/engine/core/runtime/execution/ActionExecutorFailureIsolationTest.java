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
import static org.assertj.core.api.Assertions.catchThrowable;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessExecutorConfig;
import com.alibaba.compileflow.engine.core.concurrent.ProcessEngineExecutors;
import com.alibaba.compileflow.engine.core.model.action.EffectiveInvocationPolicy;
import com.alibaba.compileflow.engine.core.model.action.RetryJitter;
import com.alibaba.compileflow.engine.core.runtime.context.EngineExecutionContext;
import com.alibaba.compileflow.engine.core.runtime.context.EngineExecutionContextHolder;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.spi.execution.ActionExecutionContext;
import com.alibaba.compileflow.engine.spi.execution.FailureContext;
import com.alibaba.compileflow.engine.spi.execution.FailureHandler;
import com.alibaba.compileflow.engine.spi.execution.FailureResolution;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ActionExecutorFailureIsolationTest {
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void sharedClassifiedFailureDoesNotAcquireAnotherActionsContext(boolean directScope) throws Exception {
        CompileFlowException shared = new CompileFlowException(ErrorCode.CF_EXEC_008, "shared action failure")
            .withContext("origin", "shared-component");
        Map<String, ActionExecutionContext> attempts = new ConcurrentHashMap<>();
        Map<String, FailureContext> failures = new ConcurrentHashMap<>();
        CountDownLatch entered = new CountDownLatch(2);
        FailureHandler handler = new RecordingFailureHandler(context -> failures.put(context.getNodeId(), context));
        ProcessEngineExecutors engineExecutors =
                ProcessEngineExecutors.create("action-isolation", ProcessExecutorConfig.builder().build());
        ExecutorService callers = Executors.newFixedThreadPool(2);
        try {
            Future<Throwable> first = callers.submit(() -> invoke(directScope, "first", shared, entered, attempts,
                    context(engineExecutors, "invocation-first", handler)));
            Future<Throwable> second = callers.submit(() -> invoke(directScope, "second", shared, entered, attempts,
                    context(engineExecutors, "invocation-second", handler)));

            assertThat(first.get(5, TimeUnit.SECONDS)).isSameAs(shared);
            assertThat(second.get(5, TimeUnit.SECONDS)).isSameAs(shared);
            assertThat(shared.getContext()).containsExactlyInAnyOrderEntriesOf(Map.of("origin", "shared-component"));
            assertThat(attempts).hasSize(2);
            for (String node : List.of("first", "second")) {
                ActionExecutionContext action = attempts.get(node);
                assertThat(action.getNodeId()).isEqualTo(node);
                assertThat(action.getProcessInvocationId()).isEqualTo("invocation-" + node);
                assertThat(action.getAttemptNumber()).isEqualTo(directScope ? 1 : 2);
                if (!directScope) {
                    FailureContext failure = failures.get(node);
                    assertThat(failure.getActionExecution()).isSameAs(action);
                    assertThat(failure.getNodeId()).isEqualTo(node);
                    assertThat(failure.getAttemptCount()).isEqualTo(2);
                    assertThat(failure.getCause()).isSameAs(shared);
                }
            }
            assertThat(attempts.get("first").getInvocationKey()).isNotEqualTo(attempts
                .get("second")
                .getInvocationKey());
            assertThat(failures).hasSize(directScope ? 0 : 2);
        } finally {
            callers.shutdownNow();
            try {
                assertThat(callers.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            } finally {
                engineExecutors.close();
            }
        }
    }

    @Test
    void loggingFailureDoesNotChangeActionPolicyOutcome() throws Exception {
        LoggerContext loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory();
        AtomicInteger failedLogs = new AtomicInteger();
        TurboFilter filter = new TurboFilter() {
            @Override
            public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] arguments,
                    Throwable failure) {
                if (logger.getName().equals(ActionExecutor.class.getName())) {
                    failedLogs.incrementAndGet();
                    throw new IllegalStateException("logging unavailable");
                }
                return FilterReply.NEUTRAL;
            }
        };
        filter.start();
        loggerContext.addTurboFilter(filter);
        try (ProcessEngineExecutors executors = ProcessEngineExecutors.create(ProcessExecutorConfig.builder().build())) {
            EngineExecutionContextHolder.set(
                    context(executors, "logging-failure", new RecordingFailureHandler(f -> {})));
            try {
                AtomicInteger committed = new AtomicInteger(42);
                ActionExecutor.callAndCommit("continue",
                        () -> {
                            throw new IllegalStateException("weak dependency failed");
                        }, EffectiveInvocationPolicy.of(0L, 0L, 1, 0L, 1.0, 0L, RetryJitter.NONE, "never", "continue"),
                        committed::set);
                assertThat(committed).hasValue(42);

                EffectiveInvocationPolicy timed =
                        EffectiveInvocationPolicy.of(0L, 50L, 1, 0L, 1.0, 0L, RetryJitter.NONE, "never", "propagate");
                Throwable timeout =
                        catchThrowable(() -> ActionExecutor.run("timeout", () -> new CountDownLatch(1).await(), timed));
                assertThat(timeout)
                    .isInstanceOfSatisfying(CompileFlowException.class, failure -> assertThat(failure.getErrorCode())
                        .isEqualTo(ErrorCode.CF_EXEC_004));

                executors.action().shutdown();
                Throwable rejected = catchThrowable(() -> ActionExecutor.run("rejected", () -> {}, timed));
                assertThat(rejected)
                    .isInstanceOfSatisfying(CompileFlowException.class, failure -> assertThat(failure.getErrorCode())
                        .isEqualTo(ErrorCode.CF_EXEC_005));
                assertThat(failedLogs.get()).isGreaterThanOrEqualTo(3);
            } finally {
                EngineExecutionContextHolder.clear();
            }
        } finally {
            loggerContext.getTurboFilterList().remove(filter);
            filter.stop();
        }
    }

    private static Throwable invoke(boolean directScope, String nodeId, CompileFlowException shared,
            CountDownLatch entered, Map<String, ActionExecutionContext> attempts, EngineExecutionContext context) {
        EngineExecutionContextHolder.set(context);
        try {
            return catchThrowable(() -> {
                ActionExecutor.ThrowingRunnable action =
                        () -> {
                    attempts.put(nodeId, ActionExecutionContext.current());
                    entered.countDown();
                    assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                    throw shared;
                };
                if (directScope) {
                    ActionExecutor.ActionScope scope = ActionExecutor.open(nodeId);
                    try (scope) {
                        action.run();
                    } catch (Exception failure) {
                        throw scope.failure(failure);
                    }
                } else {
                    ActionExecutor.run(nodeId, action,
                            EffectiveInvocationPolicy.of(0L, 0L, 2, 0L, 1.0, 0L, RetryJitter.NONE, "always", "record"));
                }
            });
        } finally {
            EngineExecutionContextHolder.clear();
        }
    }

    private static EngineExecutionContext context(ProcessEngineExecutors executors, String invocationId,
            FailureHandler handler) {
        return EngineExecutionContext
            .builder()
            .invocationId(invocationId)
            .namespace("default")
            .processCode("action.isolation")
            .modelType(ProcessModelType.TBBPM)
            .sourceDigest("a".repeat(64))
            .processCallInvoker(rejectingProcessCallInvoker())
            .executors(executors)
            .componentResolver(ProcessComponentResolver.disabled())
            .scriptExecutors(ScriptExecutorRegistry.from(List.of()))
            .failureHandlers(Map.of(handler.name(), handler))
            .build();
    }

    private record RecordingFailureHandler(Consumer<FailureContext> recorder) implements FailureHandler {
        @Override
        public String name() {
            return "record";
        }

        @Override
        public FailureResolution handle(FailureContext context) {
            recorder.accept(context);
            return FailureResolution.FAIL_PROCESS;
        }
    }
}
