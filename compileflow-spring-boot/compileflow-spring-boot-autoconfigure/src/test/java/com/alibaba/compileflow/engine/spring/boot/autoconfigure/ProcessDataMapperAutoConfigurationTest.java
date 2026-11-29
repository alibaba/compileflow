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
import com.alibaba.compileflow.engine.ProcessDataMapper;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.core.mapping.JacksonProcessDataMapper;
import com.alibaba.compileflow.common.extension.Extension;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

class ProcessDataMapperAutoConfigurationTest {
    private static final AtomicInteger SELECTED = new AtomicInteger();
    private static final AtomicInteger ALTERNATIVE = new AtomicInteger();
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(CompileFlowEnginePropertiesAutoConfiguration.class,
                CompileFlowEngineAutoConfiguration.class));
    @TempDir
    Path directory;

    @Test
    void declaredMapperPriorityIsIndependentOfPrimaryBeans() throws Exception {
        SELECTED.set(0);
        ALTERNATIVE.set(0);
        Path service = directory.resolve("META-INF/services/" + Extension.class.getName());
        Files.createDirectories(service.getParent());
        Files.writeString(service, LowerPriorityMapper.class.getName() + "\n" + IndexedMapper.class.getName() + "\n");
        try (URLClassLoader loader =
                new URLClassLoader(new URL[] {directory.toUri().toURL()}, getClass().getClassLoader())) {
            ProcessEngineConfig config = ProcessEngineConfig.builder().classLoader(loader).build();
            runner
                .withBean(ProcessEngineConfig.class, () -> config)
                .withBean("primaryMapper", ProcessDataMapper.class, PoisonMapper::new, definition -> definition.setPrimary(
                        true))
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context
                        .getBean(ProcessEngine.class)
                        .execute(process(), new Input("created"), Map.class)
                        .isSuccess())
                        .isTrue();
                    assertThat(SELECTED.get()).isPositive();
                    assertThat(ALTERNATIVE).hasValue(0);
                });
        }
    }

    @Test
    void springObjectMapperAndExtensionBeansDoNotReplaceTheDeclaredDefault() {
        runner
            .withBean(ObjectMapper.class, () -> JsonMapper
                .builder()
                .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
                .build())
            .withBean(ProcessDataMapper.class, PoisonMapper::new)
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context).doesNotHaveBean(JacksonProcessDataMapper.class);
                assertThat(context
                    .getBean(ProcessEngine.class)
                    .execute(process(), new Input("created"), Map.class)
                    .isSuccess())
                    .isTrue();
            });
    }

    @Test
    void declaredDefaultWorksWithoutAnyMapperBean() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context).doesNotHaveBean(ProcessDataMapper.class);
            assertThat(context
                .getBean(ProcessEngine.class)
                .execute(process(), new Input("created"), Map.class)
                .isSuccess())
                .isTrue();
        });
    }

    private static ProcessDefinition process() {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, "mapper-selection",
                """
                <bpm code="mapper-selection">
                    <var name="orderStatus" dataType="java.lang.String" inOutType="param"/>
                    <start id="start"><transition to="end"/></start><end id="end"/>
                </bpm>
                """);
    }

    private record Input(String orderStatus) {}

    @ExtensionRealization(priority = 900)
    public static final class IndexedMapper implements ProcessDataMapper {
        private final JacksonProcessDataMapper delegate = new JacksonProcessDataMapper();

        @Override
        public Map<String, Object> toVariables(Object value) {
            SELECTED.incrementAndGet();
            return delegate.toVariables(value);
        }

        @Override
        public <T> T fromVariables(Map<String, ?> variables, Class<T> targetType) {
            return delegate.fromVariables(variables, targetType);
        }
    }

    @ExtensionRealization(priority = 100)
    public static final class LowerPriorityMapper implements ProcessDataMapper {
        private final JacksonProcessDataMapper delegate = new JacksonProcessDataMapper();

        @Override
        public Map<String, Object> toVariables(Object value) {
            ALTERNATIVE.incrementAndGet();
            return delegate.toVariables(value);
        }

        @Override
        public <T> T fromVariables(Map<String, ?> variables, Class<T> targetType) {
            return delegate.fromVariables(variables, targetType);
        }
    }

    @ExtensionRealization(priority = Integer.MAX_VALUE)
    public static final class PoisonMapper implements ProcessDataMapper {
        @Override
        public Map<String, Object> toVariables(Object value) {
            throw new AssertionError("A Spring Bean must not become an extension");
        }

        @Override
        public <T> T fromVariables(Map<String, ?> variables, Class<T> targetType) {
            throw new AssertionError("A Spring Bean must not become an extension");
        }
    }
}
