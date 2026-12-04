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
package com.alibaba.compileflow.workbench.server.execution.preview;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import org.junit.jupiter.api.Test;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.MapPropertySource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

class PreviewExecutionAvailabilityTest {
    private final ApplicationContextRunner contextRunner =
            new ApplicationContextRunner().withUserConfiguration(PreviewExecutionTestConfiguration.class);

    @Test
    void doesNotExposePreviewExecutionByDefault() {
        contextRunner.run(context -> assertThat(context).doesNotHaveBean(PreviewExecutionController.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"true", "TRUE", " true ", "on", "yes", "1"})
    void exposesPreviewExecutionOnlyWhenExplicitlyEnabled(String raw) {
        String property = "compileflow.workbench.server.preview-execution.enabled";
        contextRunner
            .withInitializer(context -> context
                .getEnvironment()
                .getPropertySources()
                .addFirst(new MapPropertySource("exactPreviewEnabled", Map.of(property, raw))))
            .run(context -> {
                assertThat(Binder.get(context.getEnvironment()).bind(property, Boolean.class).get()).isTrue();
                assertThat(context).hasSingleBean(PreviewExecutionController.class);
            });
    }

    @ParameterizedTest
    @ValueSource(strings = {"false", "FALSE", " false ", "off", "no", "0"})
    void doesNotExposePreviewWhenBoundFlagIsFalse(String raw) {
        contextRunner
            .withInitializer(context -> context
                .getEnvironment()
                .getPropertySources()
                .addFirst(
                        new MapPropertySource("exactPreviewDisabled",
                                Map.of("compileflow.workbench.server.preview-execution.enabled", raw))))
            .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(PreviewExecutionController.class));
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "UNKNOWN"})
    void rejectsExplicitInvalidPreviewFlag(String raw) {
        contextRunner
            .withInitializer(context -> context
                .getEnvironment()
                .getPropertySources()
                .addFirst(
                        new MapPropertySource("invalidPreviewFlag",
                                Map.of("compileflow.workbench.server.preview-execution.enabled", raw))))
            .run(context -> assertThat(context).hasFailed());
    }

    @Configuration(proxyBeanMethods = false)
    @Import(PreviewExecutionController.class)
    static class PreviewExecutionTestConfiguration {
        @Bean
        PreviewExecutionService previewExecutionService() {
            return mock(PreviewExecutionService.class);
        }
    }
}
