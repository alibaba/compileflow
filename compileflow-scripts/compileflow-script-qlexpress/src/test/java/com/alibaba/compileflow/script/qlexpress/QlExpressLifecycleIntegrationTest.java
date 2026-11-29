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
package com.alibaba.compileflow.script.qlexpress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.core.assembly.EngineAssembly;
import com.alibaba.compileflow.engine.core.assembly.EngineDependencies;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.spi.script.ScriptExecutor;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class QlExpressLifecycleIntegrationTest {
    private static final ScriptProgramSpec PROGRAM = new ScriptProgramSpec("qlexpress", "value + 1", List.of(), null);

    @Test
    void moduleOnClasspathRegistersItsServiceDeclaredExecutor() {
        ProcessEngineConfig config = ProcessEngineConfig.builder().build();
        try (EngineDependencies dependencies = EngineAssembly.assemble(config)) {
            ScriptExecutorRegistry scripts = dependencies.scriptExecutors();
            assertThat(scripts.getLanguageNames()).containsExactlyInAnyOrder("java", "qlexpress");
            assertThat(scripts.evaluate(scripts.compile(PROGRAM), Map.of("value", 1))).isEqualTo(2);
        }
    }

    @Test
    void reusedConfigurationCreatesDiscoveredExecutorsPerEngine() {
        ProcessEngineConfig config = ProcessEngineConfig.builder().build();
        try (EngineDependencies firstDependencies = EngineAssembly.assemble(config);
                EngineDependencies secondDependencies = EngineAssembly.assemble(config)) {
            ScriptExecutorRegistry first = firstDependencies.scriptExecutors();
            ScriptExecutorRegistry second = secondDependencies.scriptExecutors();
            assertThat(first.getScriptExecutor("qlexpress")).isNotSameAs(second.getScriptExecutor("qlexpress"));
            assertThat(first.evaluate(first.compile(PROGRAM), Map.of("value", 1))).isEqualTo(2);
            assertThat(second.evaluate(second.compile(PROGRAM), Map.of("value", 2))).isEqualTo(3);
        }
    }

    @Test
    void closingAnEngineLeavesSelfContainedPreparedProgramsUsable() {
        ProcessEngineConfig config = ProcessEngineConfig.defaults();
        EngineDependencies dependencies = EngineAssembly.assemble(config);
        ScriptExecutor executor = dependencies.scriptExecutors().getScriptExecutor("qlexpress");
        ScriptProgram program;
        try (ProcessEngine engine = EngineAssembly.create(config, dependencies)) {
            engine.runtime().warmUp();
            program = dependencies.scriptExecutors().compile(PROGRAM);
            assertThat(dependencies.scriptExecutors().evaluate(program, Map.of("value", 1))).isEqualTo(2);
        }
        assertThat(executor.evaluate(program, Map.of("value", 2))).isEqualTo(3);
    }

    @Test
    void closingOneEngineDoesNotAffectAnotherDiscoveredExecutor() {
        ProcessEngineConfig config = ProcessEngineConfig.defaults();
        EngineDependencies firstDependencies = EngineAssembly.assemble(config);
        EngineDependencies secondDependencies = EngineAssembly.assemble(config);
        ProcessEngine first = EngineAssembly.create(config, firstDependencies);
        try (ProcessEngine second = EngineAssembly.create(config, secondDependencies)) {
            assertThat(firstDependencies.scriptExecutors().getScriptExecutor("qlexpress"))
                .isNotSameAs(secondDependencies.scriptExecutors().getScriptExecutor("qlexpress"));
            first.close();
            ScriptExecutorRegistry scripts = secondDependencies.scriptExecutors();
            assertThat(scripts.evaluate(scripts.compile(PROGRAM), Map.of("value", 4))).isEqualTo(5);
            second.runtime().warmUp();
        } finally {
            first.close();
        }
    }

    @Test
    void everyScriptOperationReusesTheSameEngineOwnedImplementation() {
        try (EngineDependencies dependencies = EngineAssembly.assemble(ProcessEngineConfig.defaults())) {
            ScriptExecutor executor = dependencies.scriptExecutors().getScriptExecutor("qlexpress");
            assertThat(dependencies
                .extensions()
                .getNamedExtensions(ScriptExecutor.EXT_VALIDATE_CODE, ScriptExecutor.class, ScriptExecutor::language)
                .get("qlexpress"))
                .isSameAs(executor);
            assertThat(dependencies
                .extensions()
                .getNamedExtensions(ScriptExecutor.EXT_EVALUATE_CODE, ScriptExecutor.class, ScriptExecutor::language)
                .get("qlexpress"))
                .isSameAs(executor);
            assertThat(dependencies
                .scriptExecutors()
                .evaluate(dependencies.scriptExecutors().compile(PROGRAM), Map.of("value", 6)))
                .isEqualTo(7);
        }
    }

    @Test
    void failedAssemblyDoesNotAffectAnExistingEngine(@TempDir Path root) throws Exception {
        Path descriptor = root.resolve(
                "META-INF/services/com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompilerProvider");
        Files.createDirectories(descriptor.getParent());
        Files.writeString(descriptor, "does.not.Exist\n");
        ProcessEngineConfig config = ProcessEngineConfig.defaults();
        EngineDependencies dependencies = EngineAssembly.assemble(config);
        try (ProcessEngine engine = EngineAssembly.create(config, dependencies);
                URLClassLoader loader =
                new URLClassLoader(new URL[] {root.toUri().toURL()}, getClass().getClassLoader())) {
            ProcessEngineConfig broken = ProcessEngineConfig.builder().classLoader(loader).build();
            assertThatThrownBy(() -> EngineAssembly.create(broken)).isInstanceOf(
                    CompileFlowException.ConfigurationException.class);
            engine.runtime().warmUp();
            assertThat(dependencies
                .scriptExecutors()
                .evaluate(dependencies.scriptExecutors().compile(PROGRAM), Map.of("value", 7)))
                .isEqualTo(8);
        }
    }
}
