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

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Exercises actual named actions through the public Factory and installed API/Core bridge.
 */
public class ProcessComponentResolverIntegrationTest {
    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    @SuppressWarnings("try")
    void twoEnginesUseTheirOwnOriginalObjectsAndNeverCloseBorrowedResources(ProcessRuntimeMode mode) {
        Component first = new Component("first");
        Component second = new Component("second");
        Components firstComponents = new Components(first);
        Components secondComponents = new Components(second);
        ProcessEngineConfig config =
                ProcessEngineConfig.builder().runtimeMode(mode).classLoader(getClass().getClassLoader()).build();
        try (ProcessEngine firstEngine = ProcessEngineFactory.create(config, firstComponents);
                ProcessEngine secondEngine = ProcessEngineFactory.create(config, secondComponents)) {
            assertThat(first.calls).hasValue(0);
            assertThat(second.calls).hasValue(0);
            assertThat(firstEngine.execute(definition(), Map.of()).orElseThrow()).containsEntry("result", "first:1");
            assertThat(secondEngine.execute(definition(), Map.of()).orElseThrow()).containsEntry("result", "second:1");
            firstEngine.close();
            assertThat(first.closed).hasValue(0);
            assertThat(firstComponents.closed).hasValue(0);
            assertThat(secondEngine.execute(definition(), Map.of()).orElseThrow()).containsEntry("result", "second:2");
            assertThat(first.calls).hasValue(1);
            assertThat(second.calls).hasValue(2);
        }
        assertThat(first.closed).hasValue(0);
        assertThat(second.closed).hasValue(0);
        assertThat(firstComponents.closed).hasValue(0);
        assertThat(secondComponents.closed).hasValue(0);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void factoryWithoutAComponentResolverRejectsComponentActions(ProcessRuntimeMode mode) {
        try (ProcessEngine engine = ProcessEngineFactory.create(ProcessEngineConfig
            .builder()
            .runtimeMode(mode)
            .classLoader(getClass().getClassLoader())
            .build())) {
            var result = engine.execute(definition(), Map.of());
            assertThat(result.isSuccess()).isFalse();
            assertThat(result.getError().getCode()).isEqualTo(ErrorCode.CF_CONFIG_003.getCode());
        }
    }

    private static ProcessDefinition definition() {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, "public.borrowed.components",
                """
                <bpm code="public.borrowed.components">
                  <var name="result" dataType="java.lang.String" inOutType="return"/>
                  <start id="start"><transition to="call"/></start>
                  <autoTask id="call">
                    <action type="bean" bean="business" class="%s" method="value">
                      <output dataType="java.lang.String" target="result"/>
                    </action>
                    <transition to="end"/>
                  </autoTask>
                  <end id="end"/>
                </bpm>
                """
                    .formatted(Component.class.getName()));
    }

    private static final class Components implements ProcessComponentResolver, AutoCloseable {
        private final Component component;
        private final AtomicInteger closed = new AtomicInteger();

        private Components(Component component) {
            this.component = component;
        }

        @Override
        public <T> T resolve(String name, Class<T> requiredType) {
            return "business".equals(name) && requiredType.isInstance(component)
                    ? requiredType.cast(component)
                    : ProcessComponentResolver.disabled().resolve(name, requiredType);
        }

        @Override
        public void close() {
            closed.incrementAndGet();
        }
    }

    /**
     * No no-argument constructor: execution must use the supplied instance.
     */
    public static final class Component implements AutoCloseable {
        private final String identity;
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicInteger closed = new AtomicInteger();

        public Component(String identity) {
            this.identity = identity;
        }

        public String value() {
            return identity + ":" + calls.incrementAndGet();
        }

        @Override
        public void close() {
            closed.incrementAndGet();
        }
    }
}
