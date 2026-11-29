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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.durable.api.DurableOperatorService;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.DurableProcessTooling;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngine;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.durable.runtime.json.DurableJsonCommands;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class CompileFlowDurableJsonAutoConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(CompileFlowDurablePropertiesAutoConfiguration.class,
                CompileFlowDurableAutoConfiguration.class))
        .withPropertyValues("compileflow.durable.enabled=true", "compileflow.durable.worker.enabled=false")
        .withBean(DurableStore.class, () -> mock(DurableStore.class));

    @Test
    void composesJsonCommandsWithTheActualDefaultAuthority() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).hasSingleBean(DurableProcessEngine.class);
            assertThat(context).hasSingleBean(DurableJsonCommands.class);
            assertThat(context).doesNotHaveBean(DurableOperatorService.class);
            assertThat(context).doesNotHaveBean(DurableProcessTooling.class);
            var engine = context.getBean(DurableProcessEngine.class);
            assertThat(engine.operator()).isSameAs(engine.operator()).isNotSameAs(engine);
            assertThat(engine.tooling()).isSameAs(engine.tooling()).isNotSameAs(engine);
        });
    }

    @Test
    void customRootOwnsItsViewsWithoutDefaultJsonOrObservers() {
        DurableProcessEngine custom = mock(DurableProcessEngine.class);
        DurableOperatorService operator = mock(DurableOperatorService.class);
        DurableProcessTooling tooling = mock(DurableProcessTooling.class);
        when(custom.operator()).thenReturn(operator);
        when(custom.tooling()).thenReturn(tooling);
        runner
            .withConfiguration(AutoConfigurations.of(CompileFlowDurableObservabilityAutoConfiguration.class))
            .withBean(DurableProcessEngine.class, () -> custom)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DurableProcessEngine.class);
                assertThat(context).getBean(DurableProcessEngine.class).isSameAs(custom);
                assertThat(context.getBean(DurableProcessEngine.class).operator()).isSameAs(operator);
                assertThat(context.getBean(DurableProcessEngine.class).tooling()).isSameAs(tooling);
                assertThat(context).doesNotHaveBean(DefaultDurableProcessEngine.class);
                assertThat(context).doesNotHaveBean(DurableJsonCommands.class);
                assertThat(context).doesNotHaveBean(DurableOperatorService.class);
                assertThat(context).doesNotHaveBean(DurableProcessTooling.class);
                assertThat(context).doesNotHaveBean("compileFlowDurableMetricsBinder");
                assertThat(context).doesNotHaveBean("compileFlowDurableHealthIndicator");
            });
    }

    @Test
    void customRootCanProvideItsOwnJsonIntegration() {
        DurableProcessEngine custom = mock(DurableProcessEngine.class);
        DurableJsonCommands json = mock(DurableJsonCommands.class);
        runner
            .withBean(DurableProcessEngine.class, () -> custom)
            .withBean(DurableJsonCommands.class, () -> json)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DurableJsonCommands.class);
                assertThat(context).getBean(DurableJsonCommands.class).isSameAs(json);
            });
    }

    @Test
    void primaryCustomRootCannotBeBypassedThroughADefaultDelegate() {
        DurableProcessEngine custom = mock(DurableProcessEngine.class);
        DurableProcessEngineConfig config = DurableProcessEngineConfig.builder(mock(DurableStore.class)).build();
        runner
            .withBean("engineDelegate", DefaultDurableProcessEngine.class, () -> (DefaultDurableProcessEngine) DurableProcessEngineFactory.create(
                    config))
            .withBean("customRoot", DurableProcessEngine.class, () -> custom, bean -> bean.setPrimary(true))
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasRootCauseInstanceOf(IllegalArgumentException.class)
                    .hasStackTraceContaining("custom implementations cannot be bypassed");
            });
    }

    @Test
    void independentOperatorBeanCannotReplaceTheRootOwnedView() {
        DurableOperatorService unrelated = mock(DurableOperatorService.class);
        runner
            .withBean(DurableOperatorService.class, () -> unrelated)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(DurableProcessEngine.class).operator()).isNotSameAs(unrelated);
                assertThat(context).hasSingleBean(DurableJsonCommands.class);
            });
    }

    @Test
    void retainedOperatorViewClosesWithItsSpringOwnedRoot() {
        AtomicReference<DurableOperatorService> retained = new AtomicReference<>();
        runner.run(context -> retained.set(context.getBean(DurableProcessEngine.class).operator()));
        assertThatThrownBy(() -> retained.get().getRun(ProcessRunId.random()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("closed");
    }
}
