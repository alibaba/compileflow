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
package com.alibaba.compileflow.engine.spring.boot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.ProcessRuntimeOperations;
import com.alibaba.compileflow.engine.ProcessTooling;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.spi.event.ProcessEventListener;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasRouteSource;
import com.alibaba.compileflow.engine.spi.script.ScriptExecutor;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.aopalliance.intercept.MethodInterceptor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

public class ProcessEventListenerAutoConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(CompileFlowEnginePropertiesAutoConfiguration.class,
                CompileFlowEngineAutoConfiguration.class))
        .withPropertyValues("compileflow.engine.enabled=true");

    @Test
    void extensionBeansAreNotSourcesForTheFramework() {
        AtomicInteger delivered = new AtomicInteger();
        runner
            .withBean(ProcessEventListener.class, () -> event -> delivered.incrementAndGet())
            .withBean("firstScript", ScriptExecutor.class, () -> TestScriptExecutors.of("custom", (source, context) -> source))
            .withBean("secondScript", ScriptExecutor.class, () -> TestScriptExecutors.of("custom", (source, context) -> source))
            .withPropertyValues("compileflow.engine.observability.events.async=false")
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context
                    .getBean(ProcessEngine.class)
                    .execute(emptyProcess("unindexed-beans"), Map.of())
                    .isSuccess())
                    .isTrue();
                assertThat(delivered).hasValue(0);
            });
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void invokesContainerManagedBusinessBeansWithoutAdditionalConfiguration(ProcessRuntimeMode runtimeMode) {
        AtomicReference<Component> managedComponent = new AtomicReference<>();
        runner
            .withUserConfiguration(BusinessComponentBeans.class)
            .withBean("secondComponent", Component.class, () -> new Component("second"))
            .withBean(ProcessComponentResolver.class, () -> new ProcessComponentResolver() {
                @Override
                public <T> T resolve(String name, Class<T> type) {
                    throw new AssertionError("A resolver Bean must not replace the fixed host lookup");
                }
            })
            .withPropertyValues("compileflow.engine.runtime-mode=" + runtimeMode)
            .run(context -> {
                assertThat(context).hasNotFailed();
                ProcessEngine engine = context.getBean(ProcessEngine.class);
                Component first = context.getBean("firstComponent", Component.class);
                Component second = context.getBean("secondComponent", Component.class);
                managedComponent.set(first);

                var firstResult = engine.execute(componentProcess("firstComponent"), Map.of());
                var secondResult = engine.execute(componentProcess("secondComponent"), Map.of());

                assertThat(firstResult.isSuccess()).isTrue();
                assertThat(firstResult.getOutput()).containsEntry("result", "advised:injected");
                assertThat(secondResult.isSuccess()).isTrue();
                assertThat(secondResult.getOutput()).containsEntry("result", "second");
                assertThat(first.getCallCount()).isEqualTo(1);
                assertThat(second.getCallCount()).isEqualTo(1);

                engine.close();
                assertThat(first.getCloseCount()).isZero();
                assertThat(second.getCloseCount()).isZero();
            });
        assertThat(managedComponent.get().getCloseCount()).isEqualTo(1);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void reportsMissingBusinessBeanAsConfigurationFailure(ProcessRuntimeMode runtimeMode) {
        runner
            .withBean("availableComponent", Component.class, () -> new Component("available"))
            .withPropertyValues("compileflow.engine.runtime-mode=" + runtimeMode)
            .run(context -> {
                assertThat(context).hasNotFailed();
                var result =
                        context.getBean(ProcessEngine.class).execute(componentProcess("missingComponent"), Map.of());

                assertThat(result.isSuccess()).isFalse();
                assertThat(result.getError().getCode()).isEqualTo(ErrorCode.CF_CONFIG_003.getCode());
                assertThat(context.getBean(Component.class).getCallCount()).isZero();
            });
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void reportsIncompatibleBusinessBeanAsConfigurationFailure(ProcessRuntimeMode runtimeMode) {
        runner
            .withBean("wrongType", String.class, () -> "not a component")
            .withBean("availableComponent", Component.class, () -> new Component("available"))
            .withPropertyValues("compileflow.engine.runtime-mode=" + runtimeMode)
            .run(context -> {
                assertThat(context).hasNotFailed();
                var result = context.getBean(ProcessEngine.class).execute(componentProcess("wrongType"), Map.of());

                assertThat(result.isSuccess()).isFalse();
                assertThat(result.getError().getCode()).isEqualTo(ErrorCode.CF_CONFIG_003.getCode());
                assertThat(context.getBean(Component.class).getCallCount()).isZero();
            });
    }

    @Test
    void rejectsAmbiguousRouteAuthority() {
        runner
            .withBean("firstAliasRouteSource", ProcessAliasRouteSource.class, () -> alias -> Optional.empty())
            .withBean("secondAliasRouteSource", ProcessAliasRouteSource.class, () -> alias -> Optional.empty())
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void assemblesSharedVersionStateBeforePublishingTheEngineBean() {
        runner
            .withUserConfiguration(VersionStateBeans.class)
            .run(context -> {
                LocalRoutingState localRoutingState = context.getBean(LocalRoutingState.class);
                ProcessEngine engine = context.getBean(ProcessEngine.class);
                ProcessRef.Version ref = ProcessRef.version("default", "autoconfigure.shared-state", "v1");

                engine
                    .runtime()
                    .load(ref,
                            ProcessDefinition.inline(ProcessModelType.TBBPM, ref.code(),
                                    """
                <bpm code="autoconfigure.shared-state">
                    <start id="start" name="Start" g="50,50,32,32">
                        <transition to="end"/>
                    </start>
                    <end id="end" name="End" g="180,50,32,32"/>
                </bpm>
                """));

                assertThat(localRoutingState
                    .getInstalledVersionState()
                    .contains(ref.namespace(), ref.code(), ref.version())).isTrue();
            });
    }

    @Test
    void autoConfiguredEngineIncludesBuiltInJavaScriptExecutor() {
        runner.run(context -> {
            ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "autoconfigure.java-script",
                    """
                <bpm code="autoconfigure.java-script">
                    <var name="left" dataType="java.lang.Integer" inOutType="param"/>
                    <var name="right" dataType="java.lang.Integer" inOutType="param"/>
                    <var name="result" dataType="java.lang.Integer" inOutType="return"/>
                    <start id="start" g="0,0,32,32"><transition to="sum"/></start>
                    <scriptTask id="sum" g="64,0,100,40">
                        <action type="script" language="java">
                                <input target="left" dataType="java.lang.Integer"
                                     source="left"/>
                                <input target="right" dataType="java.lang.Integer"
                                     source="right"/>
                                <output dataType="java.lang.Integer"
                                     target="result"/>
                                <code>return left + right;</code>

                        </action>
                        <transition to="end"/>
                    </scriptTask>
                    <end id="end" g="200,0,32,32"/>
                </bpm>
                """);

            ProcessResult<Map<String, Object>> result =
                    context.getBean(ProcessEngine.class).execute(definition, Map.of("left", 20, "right", 22));

            assertThat(result.isSuccess()).isTrue();
            assertThat(result.getOutput()).containsEntry("result", 42);
        });
    }

    @Test
    void backsOffWhenTheApplicationProvidesACompleteEngine() {
        runner
            .withUserConfiguration(CustomEngineBean.class)
            .run(context -> {
                ProcessEngine customEngine = context.getBean("customEngine", ProcessEngine.class);

                assertThat(context).hasSingleBean(ProcessEngine.class);
                assertThat(context.getBean(ProcessEngine.class)).isSameAs(customEngine);
            });
    }

    @Test
    void customEngineDoesNotAssembleUnusedDefaultConfiguration() {
        runner
            .withUserConfiguration(CustomEngineBean.class)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).hasSingleBean(ProcessEngine.class);
                assertThat(context.getBeanFactory().containsSingleton("processEngineConfig")).isFalse();
            });
    }

    private static ProcessDefinition emptyProcess(String code) {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, code,
                "<bpm code=\"" + code + "\"><start id=\"start\"><transition to=\"end\"/></start><end id=\"end\"/></bpm>");
    }

    private static ProcessDefinition componentProcess(String bean) {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, "component-" + bean,
                """
                <bpm code="component-%s">
                    <var name="result" dataType="java.lang.String" inOutType="return"/>
                    <start id="start"><transition to="call"/></start>
                    <autoTask id="call">
                        <action type="bean" bean="%s" class="%s" method="value">
                            <output dataType="java.lang.String" target="result"/>
                        </action>
                        <transition to="end"/>
                    </autoTask>
                    <end id="end"/>
                </bpm>
                """
                    .formatted(bean, bean, Component.class.getName()));
    }

    public static class Component implements AutoCloseable {
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicInteger closes = new AtomicInteger();
        private final String value;

        public Component() {
            this("unmanaged");
        }

        public Component(String value) {
            this.value = value;
        }

        public String value() {
            calls.incrementAndGet();
            return value;
        }

        public int getCallCount() {
            return calls.get();
        }

        public int getCloseCount() {
            return closes.get();
        }

        @Override
        public void close() {
            closes.incrementAndGet();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class BusinessComponentBeans {
        @Bean
        String componentValue() {
            return "injected";
        }

        @Bean(destroyMethod = "close")
        Component firstComponent(String componentValue) {
            ProxyFactory proxy = new ProxyFactory(new Component(componentValue));
            proxy.setProxyTargetClass(true);
            proxy.addAdvice((MethodInterceptor) invocation -> {
                Object value = invocation.proceed();
                return invocation.getMethod().getName().equals("value") ? "advised:" + value : value;
            });
            return (Component) proxy.getProxy();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class VersionStateBeans {
        @Bean
        LocalRoutingState localRoutingState() {
            return new LocalRoutingState();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CustomEngineBean {
        @Bean
        ProcessEngine customEngine() {
            ProcessEngine engine = mock(ProcessEngine.class);
            when(engine.runtime()).thenReturn(mock(ProcessRuntimeOperations.class));
            when(engine.tooling()).thenReturn(mock(ProcessTooling.class));
            return engine;
        }
    }
}
