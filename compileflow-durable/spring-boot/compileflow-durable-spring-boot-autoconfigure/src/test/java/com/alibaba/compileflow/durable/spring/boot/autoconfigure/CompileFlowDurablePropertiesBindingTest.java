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
import com.alibaba.compileflow.durable.runtime.worker.DurableWorkerIdentity;
import com.alibaba.compileflow.durable.spring.boot.autoconfigure.properties.CompileFlowDurableProperties;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.bind.UnboundConfigurationPropertiesException;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.core.env.MapPropertySource;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class CompileFlowDurablePropertiesBindingTest {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsUnknownWorkerPropertiesRegardlessOfRuntimeEnablement(boolean enabled) {
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowDurablePropertiesAutoConfiguration.class))
            .withPropertyValues("compileflow.durable.enabled=" + enabled,
                    "compileflow.durable.worker.unknown-capacity=9",
                    "compileflow.durable.worker.effect-dispatch-concurrency=8",
                    "compileflow.durable.worker.effect-recovery-concurrency=1")
            .run(context -> {
                assertThat(context).hasFailed();
                assertThat(context.getStartupFailure())
                    .hasRootCauseInstanceOf(UnboundConfigurationPropertiesException.class)
                    .hasStackTraceContaining("compileflow.durable.worker.unknown-capacity");
            });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void acceptsWorkerIdentityAtTheUnicodeScalarLimitRegardlessOfRuntimeEnablement(boolean enabled) {
        String identity = Character.toString(0x1F642).repeat(96);
        workerIdentityRunner(enabled, identity).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(CompileFlowDurableProperties.class).getWorker().getId()).isEqualTo(identity);
            assertThat(new DurableWorkerIdentity(identity).value()).isEqualTo(identity);
        });
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsInvalidWorkerIdentitiesRegardlessOfRuntimeEnablement(boolean enabled) {
        Map<String, String> invalid = Map.of("97 Unicode scalars", Character.toString(0x1F642).repeat(97),
                "unpaired high surrogate", String.valueOf((char) 0xD800), "unpaired low surrogate",
                String.valueOf((char) 0xDC00), "leading whitespace", " worker", "trailing whitespace", "worker ");
        invalid.forEach((description, identity) -> workerIdentityRunner(enabled, identity).run(context -> {
            assertThat(context).as("%s, enabled=%s", description, enabled).hasFailed();
            assertThat(context.getStartupFailure())
                .hasRootCauseInstanceOf(BindValidationException.class)
                .hasStackTraceContaining("compileflow.durable.worker.id");
        }));
    }

    private static ApplicationContextRunner workerIdentityRunner(boolean enabled, String identity) {
        return new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowDurablePropertiesAutoConfiguration.class))
            .withPropertyValues("compileflow.durable.enabled=" + enabled)
            .withInitializer(context -> context
                .getEnvironment()
                .getPropertySources()
                .addFirst(
                        new MapPropertySource("exactWorkerIdentity", Map.of("compileflow.durable.worker.id", identity))));
    }

    @Test
    void validatesUnknownDurablePropertiesWhenRuntimeIsDisabled() {
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowDurablePropertiesAutoConfiguration.class))
            .withPropertyValues("compileflow.durable.enabled=false", "compileflow.durable.unknown=true")
            .run(context -> assertThat(context).hasFailed());
    }
}
