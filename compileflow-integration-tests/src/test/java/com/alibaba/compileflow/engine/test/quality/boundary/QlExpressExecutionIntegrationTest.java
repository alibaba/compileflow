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
package com.alibaba.compileflow.engine.test.quality.boundary;

import com.alibaba.compileflow.engine.test.support.helpers.ProcessEngineTestFactory;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.spi.script.ScriptExecutor;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import com.alibaba.compileflow.engine.spring.boot.autoconfigure.CompileFlowEngineAutoConfiguration;
import com.alibaba.compileflow.engine.spring.boot.autoconfigure.CompileFlowEnginePropertiesAutoConfiguration;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Timeout;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class QlExpressExecutionIntegrationTest {
    private static final ProcessDefinition FLOW = ProcessDefinition.inline(ProcessModelType.TBBPM, "test.shared-ql",
            """
            <bpm code="test.shared-ql">
              <var name="value" dataType="java.lang.Integer" inOutType="param"/>
              <var name="result" dataType="java.lang.Integer" inOutType="return"/>
              <start id="start"><transition to="script"/></start>
              <scriptTask id="script"><action type="script" language="qlexpress">
                <input source="value" target="value" dataType="java.lang.Integer"/>
                <output target="result" dataType="java.lang.Integer"/>
                <code>value + 1</code>
              </action><transition to="end"/></scriptTask>
              <end id="end"/>
            </bpm>
            """);

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void twoEnginesOwnIndependentDiscoveredExecutors(ProcessRuntimeMode mode) {
        ProcessEngineConfig config = ProcessEngineConfig.builder().runtimeMode(mode).build();
        ProcessEngine first = ProcessEngineFactory.create(config);
        try (ProcessEngine second = ProcessEngineFactory.create(config)) {
            assertThat(first.execute(FLOW, Map.of("value", 1)).orElseThrow()).containsEntry("result", 2);
            assertThat(second.execute(FLOW, Map.of("value", 2)).orElseThrow()).containsEntry("result", 3);
            first.close();
            assertThat(second.execute(FLOW, Map.of("value", 3)).orElseThrow()).containsEntry("result", 4);
        } finally {
            first.close();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void failedQlActionDoesNotMutateMappedInputsWhenContextIsReused(ProcessRuntimeMode mode) {
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "test.ql-failed-mutation",
                """
                <bpm code="test.ql-failed-mutation">
                  <var name="items" dataType="java.util.List" inOutType="param"/>
                  <var name="result" dataType="java.lang.Integer" inOutType="return"/>
                  <start id="start"><transition to="script"/></start>
                  <scriptTask id="script"><action type="script" language="qlexpress">
                    <input source="items" target="items" dataType="java.util.List"/>
                    <output target="result" dataType="java.lang.Integer"/>
                    <code>items[0] = 7; 1 / 0</code>
                  </action><transition to="end"/></scriptTask>
                  <end id="end"/>
                </bpm>
                """);
        List<Integer> items = new ArrayList<>(List.of(1));
        Map<String, Object> input = Map.of("items", items);
        ProcessEngineConfig config = ProcessEngineConfig.builder().runtimeMode(mode).build();
        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            engine.runtime().warmUp(definition);
            for (int invocation = 0; invocation < 2; invocation++) {
                var result = engine.execute(definition, input);
                assertThat(result.isFailure()).isTrue();
                assertThat(input.get("items")).isSameAs(items);
                assertThat(items).containsExactly(1);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    @Timeout(30)
    void springContextCloseKeepsQlUsableByAnAdmittedFlow(ProcessRuntimeMode mode) throws Exception {
        GateExecutor gate = new GateExecutor();
        ExecutorService calls = Executors.newFixedThreadPool(2);
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        try {
            context.registerBean(GateExecutor.class, () -> gate);
            context.registerBean(ProcessRuntimeMode.class, () -> mode);
            context.register(ClosingContextConfiguration.class, CompileFlowEnginePropertiesAutoConfiguration.class,
                    CompileFlowEngineAutoConfiguration.class);
            context.refresh();
            ProcessEngine engine = context.getBean(ProcessEngine.class);
            try {
                engine.runtime().warmUp(GATED_FLOW);
                var result = calls.submit(() -> engine
                    .execute(GATED_FLOW, Map.of("value", 7, "unmappedHostObject", new Object()))
                    .orElseThrow());
                assertThat(gate.entered.await(5, TimeUnit.SECONDS)).isTrue();

                var closing = calls.submit(context::close);
                awaitClosingAdmission(engine);
                assertThatThrownBy(() -> closing.get(250, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                assertThat(result.isDone()).isFalse();
                assertThat(gate.closeCount).hasValue(0);
                gate.release.countDown();

                assertThat(result.get(5, TimeUnit.SECONDS)).containsEntry("result", 8);
                closing.get(5, TimeUnit.SECONDS);
                assertThat(gate.closeCount).hasValue(1);
            } finally {
                gate.release.countDown();
                calls.shutdown();
                assertThat(calls.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
                engine.close();
            }
        } finally {
            gate.release.countDown();
            calls.shutdownNow();
            context.close();
        }
    }

    private static void awaitClosingAdmission(ProcessEngine engine) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            try {
                engine.runtime().unload();
            } catch (IllegalStateException closing) {
                return;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        throw new AssertionError("Context shutdown did not close engine admission");
    }

    private static final ProcessDefinition GATED_FLOW = ProcessDefinition.inline(ProcessModelType.TBBPM,
            "test.ql-context-close",
            """
            <bpm code="test.ql-context-close">
              <var name="value" dataType="java.lang.Integer" inOutType="param"/>
              <var name="unmappedHostObject" dataType="java.lang.Object" inOutType="param"/>
              <var name="result" dataType="java.lang.Integer" inOutType="return"/>
              <start id="start"><transition to="gate"/></start>
              <scriptTask id="gate"><action type="script" language="gate">
                <code>await-release</code>
              </action><transition to="script"/></scriptTask>
              <scriptTask id="script"><action type="script" language="qlexpress">
                <input source="value" target="value" dataType="java.lang.Integer"/>
                <output target="result" dataType="java.lang.Integer"/>
                <code>value + 1</code>
              </action><transition to="end"/></scriptTask>
              <end id="end"/>
            </bpm>
            """);

    @Configuration(proxyBeanMethods = false)
    static class ClosingContextConfiguration {
        @Bean
        ProcessEngineConfig engineConfig(ProcessRuntimeMode mode, GateExecutor gate) {
            return ProcessEngineTestFactory.withFixtures(ProcessEngineConfig
                        .builder()
                        .runtimeMode(mode)
                        .shutdownTimeout(Duration.ofMillis(100))
                        .build(), gate);
        }
    }

    private static final class GateExecutor implements ScriptExecutor, AutoCloseable {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicInteger closeCount = new AtomicInteger();

        @Override
        public String language() {
            return "gate";
        }

        @Override
        public void validate(ScriptProgramSpec spec) {}

        @Override
        public ScriptProgram compile(ScriptProgramSpec spec) {
            return this::language;
        }

        @Override
        public Object evaluate(ScriptProgram script, Map<String, ?> context) {
            entered.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Test gate was not released");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Test gate was interrupted", interrupted);
            }
            assertThat(closeCount).hasValue(0);
            return null;
        }

        @Override
        public void close() {
            closeCount.incrementAndGet();
        }
    }
}
