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
package com.alibaba.compileflow.engine.core.runtime.interpreted;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntime;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.core.controlflow.StructuredControlFlowAnalyzer;
import com.alibaba.compileflow.engine.core.java.compiler.JdkJavaCompiler;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompiler.ProcessSemanticCompilation;
import com.alibaba.compileflow.engine.core.semantic.plan.IterationPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan.NodeKind;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan.NodePlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan.TransitionPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan.VariablePlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan.VariableRole;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;

class InterpretedFailureLoggingTest {
    @Test
    void conditionFailureRetainsItsCauseWithoutLoggingSensitiveExceptionDetails() {
        String sensitive = "credential=private-token <source>business-input</source>";
        IllegalStateException failure = new IllegalStateException(sensitive, new IllegalArgumentException(sensitive));
        failure.addSuppressed(new IllegalStateException(sensitive));
        BooleanSupplier probe = () -> {
            throw failure;
        };
        ProcessRuntime runtime = runtime();

        Logger logger = (Logger) LoggerFactory.getLogger(InterpretedProcessRuntime.class);
        Level priorLevel = logger.getLevel();
        boolean priorAdditive = logger.isAdditive();
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        logger.addAppender(logged);
        logger.setLevel(Level.DEBUG);
        logger.setAdditive(false);
        try {
            assertThatThrownBy(() -> runtime.execute(Map.of("probe", probe)))
                .isInstanceOf(CompileFlowException.class)
                .cause()
                .isSameAs(failure);
            assertThat(logged.list)
                .hasSize(1)
                .allSatisfy(event -> {
                    assertThat(event.getThrowableProxy()).isNull();
                    assertThat(event.getFormattedMessage())
                        .contains("Interpreted Process invocation failed", IllegalStateException.class.getName())
                        .doesNotContain(sensitive);
                });
            assertThat(failure.getCause().getMessage()).isEqualTo(sensitive);
            assertThat(failure.getSuppressed()).hasSize(1);
        } finally {
            logger.detachAppender(logged);
            logged.stop();
            logger.setLevel(priorLevel);
            logger.setAdditive(priorAdditive);
        }
    }

    @Test
    void loggingProviderFailureDoesNotReplaceOriginalConditionFailure() {
        IllegalStateException failure = new IllegalStateException("condition failed");
        BooleanSupplier probe = () -> {
            throw failure;
        };
        ProcessRuntime runtime = runtime();
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        AtomicInteger failedLogs = new AtomicInteger();
        TurboFilter filter = new TurboFilter() {
            @Override
            public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] arguments,
                    Throwable throwable) {
                if (logger.getName().equals(InterpretedProcessRuntime.class.getName())) {
                    failedLogs.incrementAndGet();
                    throw new IllegalStateException("logging unavailable");
                }
                return FilterReply.NEUTRAL;
            }
        };
        filter.start();
        context.addTurboFilter(filter);
        try {
            assertThatThrownBy(() -> runtime.execute(Map.of("probe", probe)))
                .isInstanceOf(CompileFlowException.class)
                .cause()
                .isSameAs(failure);
            assertThat(failedLogs).hasValue(1);
        } finally {
            context.getTurboFilterList().remove(filter);
            filter.stop();
        }
    }

    private ProcessRuntime runtime() {
        ProcessSemanticPlan plan = new ProcessSemanticPlan("logging.interpreted",
                Map.of("probe", new VariablePlan("probe", BooleanSupplier.class.getName(), VariableRole.PARAM, null)),
                Map.of("start", node("start", NodeKind.START, "loop", null), "loop",
                        node("loop", NodeKind.ACTIVITY, "end",
                                new IterationPlan.While("probe.getAsBoolean()", IterationPlan.ConditionTiming.BEFORE, 1,
                                        IterationPlan.LimitBehavior.STOP, null)), "end",
                        node("end", NodeKind.END, null, null)));
        InterpretedProcessRuntimeFactory factory = new InterpretedProcessRuntimeFactory(new JdkJavaCompiler(),
                JavaDiagnosticsConfig.defaults(), ProcessComponentResolver.disabled(),
                ScriptExecutorRegistry.from(List.of()));
        return factory.createRuntime(new ProcessSemanticCompilation(plan,
                        new StructuredControlFlowAnalyzer().analyze(plan)), getClass().getClassLoader());
    }

    private static NodePlan node(String id, NodeKind kind, String target, IterationPlan iteration) {
        return new NodePlan(id, kind, ProcessSemanticPlan.ROOT_SCOPE_ID, null,
                target == null ? List.of() : List.of(new TransitionPlan(target, null, false)), null, null, iteration);
    }
}
