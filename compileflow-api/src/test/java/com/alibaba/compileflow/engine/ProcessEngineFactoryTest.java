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
package com.alibaba.compileflow.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.bootstrap.ProcessEngineProvider;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceConfigurationError;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProcessEngineFactoryTest {
    private static ProcessEngineProvider provider() {
        return (config, components) -> {
            throw new UnsupportedOperationException("selection test only");
        };
    }

    @Test
    void selectsTheSingleBootstrapProvider() {
        ProcessEngineProvider provider = provider();
        assertThat(ProcessEngineFactory.selectProvider(List.of(provider))).isSameAs(provider);
    }

    @Test
    void rejectsMissingAndAmbiguousProviders() {
        assertThatThrownBy(() -> ProcessEngineFactory.selectProvider(List.of()))
            .isInstanceOf(CompileFlowException.ConfigurationException.class)
            .hasMessageContaining("No ProcessEngineProvider found");

        assertThatThrownBy(() -> ProcessEngineFactory.selectProvider(List.of(provider(), provider())))
            .isInstanceOf(CompileFlowException.ConfigurationException.class)
            .hasMessageContaining("Multiple ProcessEngineProvider implementations");
    }

    @Test
    void rejectsMalformedProviderContractsAtTheFactoryBoundary() {
        ProcessEngineConfig config = ProcessEngineConfig.builder().build();

        ProcessEngineProvider nullEngineProvider = (ignored, components) -> null;
        assertThatThrownBy(() -> ProcessEngineFactory.createEngine(config, ProcessComponentResolver.disabled(),
                nullEngineProvider))
            .isInstanceOf(CompileFlowException.ConfigurationException.class)
            .hasMessageContaining("returned null");
    }

    @Test
    void preservesTheOriginalHostLookupAcrossTheVersionCoupledBootstrap() {
        ProcessEngineConfig config = ProcessEngineConfig.defaults();
        ProcessComponentResolver components = ProcessComponentResolver.disabled();
        RuntimeException failure = new IllegalStateException("provider failure");
        ProcessEngineProvider provider =
                (actualConfig, actualComponents) -> {
            assertThat(actualConfig).isSameAs(config);
            assertThat(actualComponents).isSameAs(components);
            throw failure;
        };

        assertThatThrownBy(() -> ProcessEngineFactory.createEngine(config, components, provider)).isSameAs(failure);
    }

    @Test
    void rejectsMissingPublicArgumentsBeforeDiscoveringAnImplementation() {
        assertThatThrownBy(() -> ProcessEngineFactory.create(null, ProcessComponentResolver.disabled()))
            .isInstanceOf(NullPointerException.class)
            .hasMessage("config");
        assertThatThrownBy(() -> ProcessEngineFactory.create(ProcessEngineConfig.defaults(), null))
            .isInstanceOf(NullPointerException.class)
            .hasMessage("componentResolver");
    }

    @Test
    void translatesMalformedServiceMetadataIntoAConfigurationFailure(@TempDir Path tempDir) throws IOException {
        String serviceResource = "META-INF/services/com.alibaba.compileflow.engine.bootstrap.ProcessEngineProvider";
        Path descriptor = tempDir.resolve(serviceResource);
        Files.createDirectories(descriptor.getParent());
        Files.writeString(descriptor, "com.example.DoesNotExist\n");

        try (URLClassLoader classLoader =
                new URLClassLoader(new URL[] {tempDir.toUri().toURL()}, getClass().getClassLoader())) {
            ProcessEngineConfig config = ProcessEngineConfig.builder().classLoader(classLoader).build();

            assertThatThrownBy(() -> ProcessEngineFactory.create(config))
                .isInstanceOf(CompileFlowException.ConfigurationException.class)
                .hasMessageContaining("Failed to discover ProcessEngineProvider implementations")
                .hasCauseInstanceOf(ServiceConfigurationError.class);
        }
    }
}
