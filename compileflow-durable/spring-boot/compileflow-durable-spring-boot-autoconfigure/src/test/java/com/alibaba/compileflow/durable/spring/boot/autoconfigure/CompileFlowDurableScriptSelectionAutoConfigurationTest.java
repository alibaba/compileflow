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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.model.action.ActionExecution;
import com.alibaba.compileflow.engine.core.model.action.EffectiveInvocationPolicy;
import com.alibaba.compileflow.engine.core.runtime.failure.ProcessFailureClassifier;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionInvocation;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionPlan;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.spi.script.ScriptExecutor;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.springframework.beans.factory.BeanNotOfRequiredTypeException;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;

public class CompileFlowDurableScriptSelectionAutoConfigurationTest {
    private static final AtomicInteger SELECTED = new AtomicInteger();
    private static final AtomicInteger ALTERNATIVE = new AtomicInteger();
    private static final AtomicInteger EVALUATED = new AtomicInteger();
    private final DurableStore store = mock(DurableStore.class);
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(CompileFlowDurablePropertiesAutoConfiguration.class,
                CompileFlowDurableAutoConfiguration.class))
        .withPropertyValues("compileflow.durable.enabled=true", "compileflow.durable.worker.enabled=false",
                "compileflow.durable.runtime-mode=INTERPRETED")
        .withBean(DurableStore.class, () -> store);
    @TempDir
    Path directory;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void declarationsSelectTheCompilerWithDefaultOrCustomConfiguration(boolean customConfiguration) throws Exception {
        SELECTED.set(0);
        ALTERNATIVE.set(0);
        EVALUATED.set(0);
        ClassLoader previous = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader loader =
                TestExtensionServices.create(directory, AlternativeExecutor.class, PreferredExecutor.class)) {
            Thread.currentThread().setContextClassLoader(loader);
            DurableProcessEngineConfig config = DurableProcessEngineConfig
                .builder(store)
                .classLoader(loader)
                .runtimeMode(ProcessRuntimeMode.INTERPRETED)
                .build();
            ApplicationContextRunner configured = runner.withClassLoader(loader);
            if (customConfiguration) {
                configured = configured.withBean(DurableProcessEngineConfig.class, () -> config);
            }
            configured
                .withBean("primaryScriptBean", ScriptExecutor.class, PoisonExecutor::new, definition -> definition.setPrimary(
                        true))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context
                        .getBean(DurableProcessEngine.class)
                        .tooling()
                        .prepare(scriptDefinition())
                        .code())
                        .isEqualTo("extension.choice");
                    assertThat(SELECTED.get()).isPositive();
                    assertThat(ALTERNATIVE).hasValue(0);
                    assertThat(EVALUATED).hasValue(0);
                    verifyNoInteractions(store);
                });
        } finally {
            Thread.currentThread().setContextClassLoader(previous);
        }
    }

    @Test
    void extensionBeansDoNotParticipateInDiscovery() {
        ScriptExecutor unrelated = mock(ScriptExecutor.class);
        runner
            .withBean("unrelatedExecutor", ScriptExecutor.class, () -> unrelated)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThatThrownBy(() -> context
                    .getBean(DurableProcessEngine.class)
                    .tooling()
                    .prepare(scriptDefinition()))
                    .hasStackTraceContaining("choice");
                verifyNoInteractions(unrelated);
            });
    }

    @Test
    void customEngineDoesNotAssembleUnusedDefaultConfiguration() {
        runner
            .withBean(DurableProcessEngine.class, () -> mock(DurableProcessEngine.class))
            .withBean("firstScript", ScriptExecutor.class, PoisonExecutor::new)
            .withBean("secondScript", ScriptExecutor.class, PoisonExecutor::new)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(DurableProcessEngine.class);
                assertThat(context.getBeanFactory().containsSingleton("durableProcessEngineConfig")).isFalse();
            });
    }

    @Test
    void businessBeansRunWithoutExtraConfigurationAndDoNotAdoptResolverBeans() {
        BusinessService businessService = new BusinessService("0");
        runner
            .withBean("businessService", BusinessService.class, () -> businessService)
            .withBean(ProcessComponentResolver.class, () -> mock(ProcessComponentResolver.class))
            .run(context -> {
                assertThat(context).hasNotFailed();
                DurableActionInvoker actions = businessActions(context);
                try {
                    actions.invokeRaw(businessAction(), Map.of(), null);
                    actions.invokeRaw(businessAction(), Map.of(), null);
                    assertThat(businessService.invocations).hasValue(2);
                    verifyNoInteractions(context.getBean(ProcessComponentResolver.class));
                } finally {
                    actions.clearJavaBindings();
                }
            });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void missingOrWrongTypeBusinessBeansRemainConfigurationFailures(boolean wrongType) {
        ApplicationContextRunner testRunner =
                wrongType ? runner.withBean("businessService", String.class, () -> "0") : runner;
        testRunner.run(context -> {
            assertThat(context).hasNotFailed();
            if (wrongType) {
                // Spring's typed lookup can construct a different object from this registered String bean.
                assertThat(context.getBean("businessService", BusinessService.class)).isNotNull();
            }
            DurableActionInvoker actions = businessActions(context);
            try {
                assertThatThrownBy(() -> actions.invokeRaw(businessAction(), Map.of(), null))
                    .isInstanceOfSatisfying(CompileFlowException.ConfigurationException.class, failure -> {
                        assertThat(ProcessFailureClassifier.classify(failure).getErrorCode()).isEqualTo(
                                ErrorCode.CF_CONFIG_003);
                        assertThat(failure).hasMessageContaining("businessService");
                        assertThat(failure.getCause())
                            .isInstanceOf(
                                    wrongType ? BeanNotOfRequiredTypeException.class : NoSuchBeanDefinitionException.class);
                    });
            } finally {
                actions.clearJavaBindings();
            }
        });
    }

    private DurableActionInvoker businessActions(ApplicationContext context) throws Exception {
        DurableProcessEngineConfig config = context.getBean(DurableProcessEngineConfig.class);
        ArgumentCaptor<ProcessComponentResolver> components = ArgumentCaptor.forClass(ProcessComponentResolver.class);
        DurableProcessEngine engine = context.getBean(DurableProcessEngine.class);
        // Probe only lookup behavior without registering another shutdown owner on the real context.
        ConfigurableApplicationContext lookupContext = mock(ConfigurableApplicationContext.class);
        when(lookupContext.getBean(anyString()))
            .thenAnswer(invocation -> context.getBean(invocation.getArgument(0, String.class)));
        try (MockedStatic<DurableProcessEngineFactory> factory = mockStatic(DurableProcessEngineFactory.class)) {
            factory
                .when(() -> DurableProcessEngineFactory.create(eq(config), any(ProcessComponentResolver.class)))
                .thenReturn(engine);
            new CompileFlowDurableAutoConfiguration().durableProcessEngine(config, lookupContext).getObject();
            factory.verify(() -> DurableProcessEngineFactory.create(eq(config), components.capture()));
        }
        return new DurableActionInvoker(components.getValue(), ScriptExecutorRegistry.from(List.of()),
                getClass().getClassLoader());
    }

    private static ActionPlan businessAction() {
        return new ActionPlan(ActionExecution.REPLAYABLE,
                new ActionInvocation.Bean("businessService", BusinessService.class.getName(), "incrementAndGet"),
                List.of(), null, EffectiveInvocationPolicy.defaults(), null);
    }

    private static ProcessDefinition scriptDefinition() {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, "extension.choice",
                """
                <bpm code="extension.choice">
                    <var name="result" dataType="java.lang.String" inOutType="return"/>
                    <start id="start"><transition to="script"/></start>
                    <scriptTask id="script">
                        <action type="script" execution="replayable" language="choice">
                            <output dataType="java.lang.String" target="result"/>
                            <code>selected</code>
                        </action>
                        <transition to="end"/>
                    </scriptTask>
                    <end id="end"/>
                </bpm>
                """);
    }

    public static final class BusinessService {
        private final AtomicInteger invocations;

        public BusinessService(String initialValue) {
            invocations = new AtomicInteger(Integer.parseInt(initialValue));
        }

        public int incrementAndGet() {
            return invocations.incrementAndGet();
        }
    }

    @ExtensionRealization(priority = 900)
    public static final class PreferredExecutor extends ChoiceExecutor {
        @Override
        public ScriptProgram compile(ScriptProgramSpec spec) {
            SELECTED.incrementAndGet();
            return new ChoiceProgram("selected");
        }
    }

    @ExtensionRealization(priority = 100)
    public static final class AlternativeExecutor extends ChoiceExecutor {
        @Override
        public ScriptProgram compile(ScriptProgramSpec spec) {
            ALTERNATIVE.incrementAndGet();
            return new ChoiceProgram("alternative");
        }
    }

    @ExtensionRealization(priority = Integer.MAX_VALUE)
    public static final class PoisonExecutor extends ChoiceExecutor {
        @Override
        public ScriptProgram compile(ScriptProgramSpec spec) {
            throw new AssertionError("A Spring Bean must not become an extension");
        }
    }

    private record ChoiceProgram(String marker) implements ScriptProgram {
        @Override
        public String language() {
            return "choice";
        }
    }

    public abstract static class ChoiceExecutor implements ScriptExecutor {
        @Override
        public String language() {
            return "choice";
        }

        @Override
        public void validate(ScriptProgramSpec spec) {
            Objects.requireNonNull(spec, "spec");
        }

        @Override
        public Object evaluate(ScriptProgram script, Map<String, ?> context) {
            EVALUATED.incrementAndGet();
            return ((ChoiceProgram) script).marker();
        }
    }
}
