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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.CompileFlowDeploymentProperties;
import com.alibaba.compileflow.durable.spring.boot.autoconfigure.properties.CompileFlowDurableProperties;
import com.alibaba.compileflow.engine.spring.boot.autoconfigure.properties.ProcessEngineProperties;
import com.alibaba.compileflow.workbench.server.execution.preview.PreviewExecutionController;
import java.lang.reflect.Constructor;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.mock.env.MockEnvironment;

/**
 * Checks the product's component conditions against its actual configuration binding.
 */
class BooleanPropertyConditionContractTest {
    private static final String DEPLOY = "com.alibaba.compileflow.deploy.spring.boot.autoconfigure.";
    private static final String DURABLE = "com.alibaba.compileflow.durable.spring.boot.autoconfigure.";
    private final ApplicationContextRunner properties = new ApplicationContextRunner()
        .withInitializer(context -> {
            var sources = context.getEnvironment().getPropertySources();
            sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
            sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        })
        .withUserConfiguration(PropertiesConfiguration.class)
        .withPropertyValues("compileflow.deploy.topology=DISTRIBUTED",
                "compileflow.workbench.server.authentication.mode=DISABLED",
                "compileflow.workbench.server.authentication.service-principal=condition-test");

    static Stream<Flag> flags() {
        return Stream.of(new Flag("compileflow.engine.enabled", "com.alibaba.compileflow.engine.spring.boot.autoconfigure."
                + "CompileFlowEngineAutoConfiguration$EngineEnabledCondition", true, c -> c
                    .getBean(ProcessEngineProperties.class)
                    .isEnabled()),
                new Flag("compileflow.deploy.enabled", DEPLOY + "DeployEnabledCondition", false, c -> c
                    .getBean(CompileFlowDeploymentProperties.class)
                    .isEnabled()),
                new Flag("compileflow.deploy.control-plane-enabled", DEPLOY + "DeployControlPlaneEnabledCondition", true, c -> c
                    .getBean(CompileFlowDeploymentProperties.class)
                    .isControlPlaneEnabled()),
                new Flag("compileflow.deploy.runtime-worker-enabled", DEPLOY
                + "CompileFlowDeployRuntimeAutoConfiguration$RuntimeWorkerEnabledCondition", false, c -> c
                    .getBean(CompileFlowDeploymentProperties.class)
                    .isRuntimeWorkerEnabled()),
                new Flag("compileflow.durable.enabled", DURABLE + "DurableEnabledCondition", false, c -> c
                    .getBean(CompileFlowDurableProperties.class)
                    .isEnabled()),
                new Flag("compileflow.durable.worker.enabled", DURABLE
                + "CompileFlowDurableAutoConfiguration$WorkerAutoStartCondition", true, c -> c
                    .getBean(CompileFlowDurableProperties.class)
                    .getWorker()
                    .isEnabled()),
                new Flag("compileflow.workbench.server.preview-execution.enabled", previewConditionClass(), false, c -> c
                    .getBean(CompileFlowWorkbenchServerProperties.class)
                    .getPreviewExecution()
                    .isEnabled()));
    }

    private static String previewConditionClass() {
        Class<? extends Condition>[] conditions =
                PreviewExecutionController.class.getAnnotation(Conditional.class).value();
        assertThat(conditions).hasSize(1);
        return conditions[0].getName();
    }

    static Stream<Arguments> explicitValues() {
        return flags()
            .flatMap(flag -> Stream
                .of(KeyForm.values())
                .flatMap(form -> Stream
                    .of("", " ", "UNKNOWN", "true", "false")
                    .map(raw -> Arguments.of(flag, form, raw))));
    }

    @ParameterizedTest
    @MethodSource("flags")
    void missingFlagsKeepTheDeclaredDefaults(Flag flag) throws Exception {
        assertThat(matches(flag, new MockEnvironment())).isEqualTo(flag.defaultValue());
        properties.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(flag.boundValue().apply(context)).isEqualTo(flag.defaultValue());
        });
    }

    @ParameterizedTest
    @MethodSource("explicitValues")
    void everyKeyFormUsesTheSameBindingAndPresenceRules(Flag flag, KeyForm form, String raw) throws Exception {
        PropertySource<?> source = form.source(flag.property(), raw);
        MockEnvironment environment = new MockEnvironment();
        environment.getPropertySources().addFirst(source);
        boolean valid = raw.equals("true") || raw.equals("false");
        if (valid) {
            boolean expected = Boolean.parseBoolean(raw);
            assertThat(matches(flag, environment)).isEqualTo(expected);
            ApplicationContextRunner validProperties = properties;
            if (expected && flag.property().equals("compileflow.deploy.runtime-worker-enabled")) {
                validProperties = validProperties.withPropertyValues("compileflow.deploy.enabled=true",
                        "compileflow.deploy.routing.codes=condition.test");
            }
            validProperties
                .withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(source))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(flag.boundValue().apply(context)).isEqualTo(expected);
                });
        } else {
            assertThatThrownBy(() -> matches(flag, environment))
                .isInstanceOf(raw.isBlank() ? IllegalArgumentException.class : BindException.class);
            properties
                .withInitializer(context -> context.getEnvironment().getPropertySources().addFirst(source))
                .run(context -> assertThat(context).hasFailed());
        }
    }

    private static boolean matches(Flag flag, MockEnvironment environment) throws Exception {
        Constructor<?> constructor = Class.forName(flag.conditionClass()).getDeclaredConstructor();
        constructor.setAccessible(true);
        Condition condition = (Condition) constructor.newInstance();
        ConditionContext context = mock(ConditionContext.class);
        when(context.getEnvironment()).thenReturn(environment);
        return condition.matches(context, null);
    }

    private record Flag(String property, String conditionClass, boolean defaultValue,
            Function<AssertableApplicationContext, Boolean> boundValue) {
        @Override
        public String toString() {
            return property;
        }
    }

    private enum KeyForm {
        CANONICAL,
        CAMEL_CASE,
        SYSTEM_ENVIRONMENT;
        PropertySource<?> source(String property, String value) {
            String key = switch (this) {
                case CANONICAL -> property;
                case CAMEL_CASE -> Pattern
                    .compile("-([a-z])")
                    .matcher(property)
                    .replaceAll(match -> match.group(1).toUpperCase(Locale.ROOT));
                case SYSTEM_ENVIRONMENT -> property.replace("-", "").replace('.', '_').toUpperCase(Locale.ROOT);
            };
            Map<String, Object> values = Map.of(key, value);
            return this == SYSTEM_ENVIRONMENT
                    ? new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                            values)
                    : new MapPropertySource("exactFlag", values);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties({ProcessEngineProperties.class, CompileFlowDeploymentProperties.class,
            CompileFlowDurableProperties.class, CompileFlowWorkbenchServerProperties.class})
    static class PropertiesConfiguration {
    }
}
