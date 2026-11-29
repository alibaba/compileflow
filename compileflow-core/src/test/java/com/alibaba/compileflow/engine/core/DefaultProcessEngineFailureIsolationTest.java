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
package com.alibaba.compileflow.engine.core;

import static org.assertj.core.api.Assertions.assertThat;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.concurrent.ProcessEngineExecutors;
import com.alibaba.compileflow.engine.core.runtime.ownership.ProcessRuntimeOwnership;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessExecutionOptions;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.ProcessTrigger;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.core.assembly.EngineAssembly;
import com.alibaba.compileflow.engine.core.assembly.EngineDependencies;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DefaultProcessEngineFailureIsolationTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void doesNotMutateSharedFailuresWithInvocationContext(boolean trigger) throws Exception {
        CompileFlowException sharedFailure = new CompileFlowException(ErrorCode.CF_RESOURCE_001,
                "Definition unavailable")
            .withContext("origin", "shared-definition");
        ProcessEngineConfig config = ProcessEngineConfig.builder().build();
        EngineDependencies assembled = EngineAssembly.assemble(config);
        CountDownLatch callersReady = new CountDownLatch(2);
        AtomicInteger loads = new AtomicInteger();
        EngineDependencies dependencies = new EngineDependencies((definition, binding, classLoader) -> {
                    loads.incrementAndGet();
                    callersReady.countDown();
                    try {
                        if (!callersReady.await(5, TimeUnit.SECONDS)) {
                            throw new AssertionError("Both callers must reach the shared failure");
                        }
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(interrupted);
                    }
                    throw sharedFailure;
                }, assembled.scriptExecutors(), assembled.javaCompiler(), assembled.localRoutingState(),
                assembled.aliasAdmission(), assembled.componentResolver(), assembled.extensions());
        ExecutorService callers = Executors.newFixedThreadPool(2);
        try (DefaultProcessEngine engine = new DefaultProcessEngine(config, dependencies)) {
            Future<ProcessResult<Map<String, Object>>> first = callers.submit(() -> invoke(engine, trigger, "first"));
            Future<ProcessResult<Map<String, Object>>> second = callers.submit(() -> invoke(engine, trigger, "second"));
            ProcessResult<Map<String, Object>> firstResult = first.get(5, TimeUnit.SECONDS);
            ProcessResult<Map<String, Object>> secondResult = second.get(5, TimeUnit.SECONDS);

            assertThat(loads).hasValue(2);
            assertThat(firstResult.isFailure()).isTrue();
            assertThat(secondResult.isFailure()).isTrue();
            assertThat(firstResult.getError().getCode()).isEqualTo(ErrorCode.CF_RESOURCE_001.getCode());
            assertThat(secondResult.getError().getCode()).isEqualTo(ErrorCode.CF_RESOURCE_001.getCode());
            assertThat(firstResult.getExecution().getInvocationId()).isEqualTo("first");
            assertThat(secondResult.getExecution().getInvocationId()).isEqualTo("second");
            assertThat(sharedFailure.getContext()).containsExactlyEntriesOf(Map.of("origin", "shared-definition"));
        } finally {
            callers.shutdownNow();
            assertThat(callers.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void loggingFailureDoesNotReplaceInvocationFailureOrShutdownOutcome() {
        ProcessEngineConfig config = ProcessEngineConfig.builder().build();
        EngineDependencies assembled = EngineAssembly.assemble(config);
        EngineDependencies dependencies = new EngineDependencies((definition, binding, classLoader) -> {
                    throw new CompileFlowException(ErrorCode.CF_RESOURCE_001, "Definition unavailable");
                }, assembled.scriptExecutors(), assembled.javaCompiler(), assembled.localRoutingState(),
                assembled.aliasAdmission(), assembled.componentResolver(), assembled.extensions());

        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        AtomicInteger failedLogs = new AtomicInteger();
        TurboFilter filter = new TurboFilter() {
            @Override
            public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] arguments,
                    Throwable failure) {
                String name = logger.getName();
                if (name.equals(DefaultProcessEngine.class.getName())
                        || name.equals(ProcessEngineExecutors.class.getName())
                        || name.endsWith(".InflightRuntimeLoadRegistry")) {
                    failedLogs.incrementAndGet();
                    throw new IllegalStateException("logging unavailable");
                }
                return FilterReply.NEUTRAL;
            }
        };
        filter.start();
        context.addTurboFilter(filter);
        try {
            DefaultProcessEngine engine = new DefaultProcessEngine(config, dependencies);
            try (engine) {
                for (boolean trigger : new boolean[] {false, true}) {
                    ProcessResult<Map<String, Object>> result = invoke(engine, trigger, "logging");
                    assertThat(result.isFailure()).isTrue();
                    assertThat(result.getError().getCode()).isEqualTo(ErrorCode.CF_RESOURCE_001.getCode());
                }
            }
            assertThat(engine.releaseOwned("owner", ProcessRef.version("default", "failure.logging", "v1")))
                .isEqualTo(ProcessRuntimeOwnership.ReleaseOutcome.NOT_OWNED);

            ProcessEngineExecutors executors = ProcessEngineExecutors.create(config.getExecutorConfig());
            try (executors) {
                assertThat(executors.runtimeLoad().isShutdown()).isFalse();
            }
            assertThat(executors.runtimeLoad().isTerminated()).isTrue();
            assertThat(executors.preflight().isTerminated()).isTrue();
            assertThat(executors.action().isTerminated()).isTrue();
            assertThat(executors.parallel().isTerminated()).isTrue();
            assertThat(executors.parallelCoordinator().isTerminated()).isTrue();
            assertThat(executors.event().isTerminated()).isTrue();
            assertThat(failedLogs.get()).isGreaterThanOrEqualTo(6);
        } finally {
            context.getTurboFilterList().remove(filter);
            filter.stop();
        }
    }

    private static ProcessResult<Map<String, Object>> invoke(DefaultProcessEngine engine, boolean trigger,
            String invocationId) {
        ProcessDefinition definition =
                ProcessDefinition.inline(ProcessModelType.TBBPM, "failure." + invocationId, "<process/>");
        ProcessExecutionOptions options = ProcessExecutionOptions.builder().invocationId(invocationId).build();
        return trigger
                ? engine.trigger(definition, ProcessTrigger.on("entry." + invocationId, "event." + invocationId),
                        Map.of(), options)
                : engine.execute(definition, Map.of(), options);
    }
}
