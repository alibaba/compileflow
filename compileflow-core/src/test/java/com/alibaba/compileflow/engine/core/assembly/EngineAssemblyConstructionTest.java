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
package com.alibaba.compileflow.engine.core.assembly;

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.engine.core.EngineDependencies;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.source.ProcessDefinitionSnapshot;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EngineAssemblyConstructionTest {
    @Test
    void engineAssemblyLoadsClasspathFlowsFromTheConfiguredClassLoader(@TempDir Path root) throws Exception {
        Path configuredRoot = Files.createDirectories(root.resolve("configured"));
        Path contextRoot = Files.createDirectories(root.resolve("context"));
        Files.createDirectories(configuredRoot.resolve("flows"));
        Files.createDirectories(contextRoot.resolve("flows"));
        Files.writeString(configuredRoot.resolve("flows/test.bpm"), "configured-definition", StandardCharsets.UTF_8);
        Files.writeString(contextRoot.resolve("flows/test.bpm"), "wrong-definition", StandardCharsets.UTF_8);

        try (URLClassLoader configuredLoader =
                new URLClassLoader(new URL[] {configuredRoot.toUri().toURL()}, getClass().getClassLoader());
                URLClassLoader contextLoader = new URLClassLoader(new URL[] {contextRoot.toUri().toURL()}, null)) {
            Thread thread = Thread.currentThread();
            ClassLoader original = thread.getContextClassLoader();
            thread.setContextClassLoader(contextLoader);
            try {
                ProcessEngineConfig config = ProcessEngineConfig.builder().classLoader(configuredLoader).build();
                try (EngineDependencies dependencies = EngineAssembly.assemble(config)) {
                    ScriptExecutorRegistry scripts = dependencies.scriptExecutors();
                    assertThat(scripts.getLanguageNames()).containsExactly("java");
                    ProcessDefinitionSnapshot source = dependencies
                        .definitionLoader()
                        .load(ProcessDefinition.classpath(ProcessModelType.TBBPM, "test.flow", "flows/test.bpm"),
                                config.getClassLoader());
                    assertThat(source.getContent()).isEqualTo("configured-definition");
                }
            } finally {
                thread.setContextClassLoader(original);
            }
        }
    }
}
