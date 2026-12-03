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
package com.alibaba.compileflow.workbench.server.config;

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties.Environment;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties.Target;
import com.alibaba.compileflow.workbench.server.deployment.CanaryHealthService;
import com.alibaba.compileflow.workbench.server.deployment.DeploymentControlController;
import com.alibaba.compileflow.workbench.server.durable.DurablePreviewReaper;
import com.alibaba.compileflow.workbench.server.durable.DurableRunController;
import com.alibaba.compileflow.workbench.server.durable.WorkbenchDurableConfiguration;
import com.alibaba.compileflow.workbench.server.execution.async.AsyncInvocationTestComponents;
import com.alibaba.compileflow.workbench.server.execution.preview.PreviewExecutionController;
import com.alibaba.compileflow.workbench.server.execution.preview.PreviewExecutionService;
import com.alibaba.compileflow.workbench.server.execution.published.PublishedProcessExecutionService;
import com.alibaba.compileflow.workbench.server.monitoring.DeploymentRuntimeDiagnosticsController;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;

class WorkbenchExecutionSelectionTest {
    private static final String PREFIX = "compileflow.workbench.execution.";
    private static final Set<Class<?>> PROCESS_COMPONENTS = processComponents();
    private static final Set<Class<?>> DURABLE_COMPONENTS =
            Set.of(WorkbenchDurableConfiguration.class, DurableRunController.class);
    private static final Class<?> PREVIEW_REAPER = DurablePreviewReaper.class;

    private static Set<Class<?>> processComponents() {
        Set<Class<?>> components = new LinkedHashSet<>(AsyncInvocationTestComponents.types());
        components.addAll(Set.of(PreviewExecutionController.class, PublishedProcessExecutionService.class,
                PreviewExecutionService.class, DeploymentControlController.class, CanaryHealthService.class,
                DeploymentRuntimeDiagnosticsController.class));
        return Set.copyOf(components);
    }

    @ParameterizedTest
    @MethodSource("targets")
    void targetBindingAndActualComponentConditionsAgree(String raw, Target expected) {
        Map<String, Object> values = new HashMap<>();
        if (raw != null) {
            values.put(PREFIX + "target", raw);
        }
        assertSelection(values, expected, Environment.PRODUCTION);
    }

    static Stream<Arguments> targets() {
        return Stream.of(Arguments.of(null, Target.PROCESS), Arguments.of("PROCESS", Target.PROCESS),
                Arguments.of("process", Target.PROCESS), Arguments.of(" PROCESS ", Target.PROCESS),
                Arguments.of("pro-cess", Target.PROCESS), Arguments.of("pro_cess", Target.PROCESS),
                Arguments.of("DURABLE", Target.DURABLE), Arguments.of("durable", Target.DURABLE),
                Arguments.of(" DURABLE ", Target.DURABLE), Arguments.of("dur-able", Target.DURABLE),
                Arguments.of("dur_able", Target.DURABLE));
    }

    @ParameterizedTest
    @MethodSource("environments")
    void previewReaperUsesTheBoundEnvironment(String raw, Environment expected) {
        Map<String, Object> values = new HashMap<>();
        values.put(PREFIX + "target", "DURABLE");
        if (raw != null) {
            values.put(PREFIX + "environment", raw);
        }
        assertSelection(values, Target.DURABLE, expected);
    }

    static Stream<Arguments> environments() {
        return Stream.of(Arguments.of(null, Environment.PRODUCTION), Arguments.of("PRODUCTION", Environment.PRODUCTION),
                Arguments.of("production", Environment.PRODUCTION), Arguments.of(" PRODUCTION ", Environment.PRODUCTION),
                Arguments.of("pro-duction", Environment.PRODUCTION), Arguments.of("prod_uction", Environment.PRODUCTION),
                Arguments.of("PREVIEW", Environment.PREVIEW), Arguments.of("preview", Environment.PREVIEW),
                Arguments.of(" PREVIEW ", Environment.PREVIEW), Arguments.of("pre-view", Environment.PREVIEW),
                Arguments.of("pre_view", Environment.PREVIEW));
    }

    @ParameterizedTest
    @MethodSource("invalidSelectors")
    void blankAndUnknownSelectorsFailStartup(String property, String raw) {
        contextRunner(Map.of(PREFIX + property, raw), new LinkedHashSet<>()).run(context -> assertThat(context)
            .hasFailed());
    }

    static Stream<Arguments> invalidSelectors() {
        return Stream
            .of("target", "environment")
            .flatMap(property -> Stream
                .of("", "   ", "UNKNOWN")
                .map(raw -> Arguments.of(property, raw)));
    }

    private static void assertSelection(Map<String, Object> values, Target target, Environment environment) {
        Set<Class<?>> selected = new LinkedHashSet<>();
        contextRunner(values, selected).run(context -> {
            assertThat(context).hasNotFailed();
            WorkbenchExecutionProperties properties = context.getBean(WorkbenchExecutionProperties.class);
            assertThat(properties.target()).isEqualTo(target);
            assertThat(properties.environment()).isEqualTo(environment);
            Set<Class<?>> expected =
                    new LinkedHashSet<>(target == Target.PROCESS ? PROCESS_COMPONENTS : DURABLE_COMPONENTS);
            if (target == Target.DURABLE && environment == Environment.PREVIEW) {
                expected.add(PREVIEW_REAPER);
            }
            assertThat(selected).containsExactlyInAnyOrderElementsOf(expected);
        });
    }

    private static ApplicationContextRunner contextRunner(Map<String, Object> values, Set<Class<?>> selected) {
        return new ApplicationContextRunner()
            .withUserConfiguration(BindingConfiguration.class)
            .withInitializer(context -> {
                Map<String, Object> properties = new HashMap<>(values);
                properties.put("compileflow.workbench.server.preview-execution.enabled", "true");
                context.getEnvironment().getPropertySources().addFirst(
                        new MapPropertySource("exactExecutionSelectors", properties));
                BeanDefinitionRegistry registry = (BeanDefinitionRegistry) context.getBeanFactory();
                AnnotatedBeanDefinitionReader reader =
                        new AnnotatedBeanDefinitionReader(registry, context.getEnvironment());
                Set<Class<?>> components = new LinkedHashSet<>(PROCESS_COMPONENTS);
                components.addAll(DURABLE_COMPONENTS);
                components.add(PREVIEW_REAPER);
                for (Class<?> component : components) {
                    String beanName = component.getName();
                    reader.registerBean(component, beanName);
                    if (registry.containsBeanDefinition(beanName)) {
                        selected.add(component);
                        // Exercise the real conditions without starting workers, services, or a server.
                        registry.removeBeanDefinition(beanName);
                    }
                }
            });
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(WorkbenchExecutionProperties.class)
    static class BindingConfiguration {
    }
}
