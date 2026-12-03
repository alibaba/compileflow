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
package com.alibaba.compileflow.engine.core.runtime.compiled;

import com.alibaba.compileflow.engine.core.runtime.executable.TriggerableProcess;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntime;
import com.alibaba.compileflow.engine.core.runtime.NoOpProcessRuntime;
import com.alibaba.compileflow.engine.core.runtime.RuntimeTestFixtures;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import com.alibaba.compileflow.engine.AliasRoutingOptions;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessAliasTarget;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.ProcessTrigger;
import com.alibaba.compileflow.engine.config.ProcessExecutorConfig;
import com.alibaba.compileflow.engine.core.concurrent.ProcessEngineExecutors;
import com.alibaba.compileflow.engine.core.routing.AliasAdmission;
import com.alibaba.compileflow.engine.core.routing.AliasSelection;
import com.alibaba.compileflow.engine.core.routing.AliasTargetSelector;
import com.alibaba.compileflow.engine.core.runtime.context.EngineExecutionContext;
import com.alibaba.compileflow.engine.core.runtime.context.EngineExecutionScope;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.spi.routing.AliasTargeting;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasRoute;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasTargetingContext;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasTargetingPolicy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;

class CoreDiagnosticIsolationTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void loggingFailureCannotChangeAliasAdmission(boolean brokenTargetingPolicy) {
        ProcessRef.Alias alias = ProcessRef.alias("shop", "order", "production");
        AtomicInteger policyCalls = new AtomicInteger();
        ProcessAliasTargetingPolicy policy = new ProcessAliasTargetingPolicy() {
            @Override
            public String name() {
                return "enterprise-cohort";
            }

            @Override
            public Optional<ProcessAliasTarget> target(ProcessAliasTargetingContext context) {
                policyCalls.incrementAndGet();
                throw new IllegalStateException("targeting unavailable");
            }
        };
        ProcessAliasRoute route = brokenTargetingPolicy
                ? ProcessAliasRoute.canary(alias, "v1", "v2", 9_999, new AliasTargeting(policy.name()), 9L)
                : ProcessAliasRoute.stable(alias, "v1", 9L);
        AliasAdmission admission = new AliasAdmission(requested -> Optional.of(route), Map.of(policy.name(), policy));

        Class<?> diagnosticOwner = brokenTargetingPolicy ? AliasTargetSelector.class : AliasAdmission.class;
        withBrokenLogger(diagnosticOwner, () -> {
            AliasSelection result = admission.admit(alias, new AliasRoutingOptions("customer"));
            assertThat(result.version()).isEqualTo(ProcessRef.version("shop", "order", "v1"));
            assertThat(result.target()).isEqualTo(ProcessAliasTarget.STABLE);
            assertThat(result.aliasRevision()).isEqualTo(9L);
        });
        assertThat(policyCalls).hasValue(brokenTargetingPolicy ? 1 : 0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    @SuppressWarnings("try")
    void loggingFailureCannotReplaceCompiledInvocationFailure(boolean trigger) {
        TimeoutException failure = new TimeoutException("application-private-message");
        ProcessRuntime runtime =
                new CompiledProcessRuntime(NoOpProcessRuntime.INSTANCE.getSemanticPlan(), FailingExecutable.class,
                        Map.of());
        try (ProcessEngineExecutors executors =
                ProcessEngineExecutors.create("compiled-diagnostic-test", ProcessExecutorConfig.builder().build())) {
            EngineExecutionContext context = EngineExecutionContext
                .builder()
                .namespace("shop")
                .processCode("order")
                .modelType(ProcessModelType.TBBPM)
                .processCallInvoker(RuntimeTestFixtures.rejectingProcessCallInvoker())
                .executors(executors)
                .componentResolver(ProcessComponentResolver.disabled())
                .scriptExecutors(ScriptExecutorRegistry.from(List.of()))
                .build();
            ClassLoader previous = Thread.currentThread().getContextClassLoader();
            try (EngineExecutionScope ignored = EngineExecutionScope.open(context)) {
                withBrokenLogger(CompiledProcessRuntime.class, () -> {
                    assertThatThrownBy(() -> {
                        if (trigger) {
                            runtime.trigger(ProcessTrigger.on("entry", "event"), Map.of("failure", failure));
                        } else {
                            runtime.execute(Map.of("failure", failure));
                        }
                    }).isInstanceOfSatisfying(CompileFlowException.class, classified -> {
                        assertThat(classified.getErrorCode()).isEqualTo(ErrorCode.CF_EXEC_004);
                        assertThat(classified.getCause()).isSameAs(failure);
                    });
                });
            }
            assertThat(Thread.currentThread().getContextClassLoader()).isSameAs(previous);
        }
    }

    private static void withBrokenLogger(Class<?> owner, Runnable operation) {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        AtomicInteger attempts = new AtomicInteger();
        TurboFilter filter = new TurboFilter() {
            @Override
            public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] arguments,
                    Throwable failure) {
                if (logger.getName().equals(owner.getName())) {
                    attempts.incrementAndGet();
                    throw new IllegalStateException("logging unavailable");
                }
                return FilterReply.NEUTRAL;
            }
        };
        filter.start();
        context.addTurboFilter(filter);
        try {
            operation.run();
            assertThat(attempts).hasValue(1);
        } finally {
            context.getTurboFilterList().remove(filter);
            filter.stop();
        }
    }

    public static final class FailingExecutable implements TriggerableProcess {
        @Override
        public ProcessRuntime.Outcome execute(Map<String, ?> variables) throws Exception {
            throw (Exception) variables.get("failure");
        }

        @Override
        public ProcessRuntime.Outcome trigger(String nodeId, Map<String, ?> variables) throws Exception {
            return execute(variables);
        }

        @Override
        public ProcessRuntime.Outcome trigger(String nodeId, String event, Map<String, ?> variables) throws Exception {
            return execute(variables);
        }
    }
}
