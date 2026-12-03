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
package com.alibaba.compileflow.engine.core.runtime.compiled;

import com.alibaba.compileflow.engine.core.runtime.executable.ExecutableProcess;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntime;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeEligibilityChecker;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeFactory;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.core.java.codegen.JavaProcessCodeGenerator;
import com.alibaba.compileflow.engine.core.java.compiler.GeneratedClassCompiler;
import com.alibaba.compileflow.engine.core.java.compiler.JavaSourceCompiler;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptProgramCatalog;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompiler.ProcessSemanticCompilation;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.util.Map;
import java.util.Objects;

/**
 * Realizes shared process semantics as compiled Java execution.
 *
 * @author yusu
 */
public final class CompiledProcessRuntimeFactory implements ProcessRuntimeFactory {
    private final ScriptExecutorRegistry scripts;
    private final JavaSourceCompiler javaCompiler;
    private final JavaDiagnosticsConfig compilationConfig;

    public CompiledProcessRuntimeFactory(ScriptExecutorRegistry scripts, JavaSourceCompiler javaCompiler,
            JavaDiagnosticsConfig compilationConfig) {
        this.scripts = Objects.requireNonNull(scripts, "scripts");
        this.javaCompiler = Objects.requireNonNull(javaCompiler, "javaCompiler");
        this.compilationConfig = Objects.requireNonNull(compilationConfig, "compilationConfig");
    }

    @Override
    public ProcessRuntime createRuntime(ProcessSemanticCompilation compilation, ClassLoader classLoader) {
        Objects.requireNonNull(compilation, "compilation");
        Objects.requireNonNull(classLoader, "classLoader");
        ProcessRuntimeEligibilityChecker.validate(compilation.semanticPlan(), compilation.structuredPlan());

        Map<ScriptProgramSpec, ScriptProgram> scriptPrograms =
                ScriptProgramCatalog.compile(compilation.semanticPlan(), scripts);
        JavaProcessCodeGenerator generator = new JavaProcessCodeGenerator(compilation.semanticPlan(),
                compilation.structuredPlan(), compilation.nodeNames(), classLoader);
        GeneratedClassCompiler compiler = new GeneratedClassCompiler(compilationConfig, javaCompiler);
        Map<String, String> metadata = Map.of("generator-version", JavaProcessCodeGenerator.GENERATOR_VERSION,
                "process-code", compilation.semanticPlan().getProcessCode(), "semantic-digest",
                compilation.semanticPlan().getDigest());
        Class<? extends ExecutableProcess> executableClass = compiler
            .compile(generator.getQualifiedClassName(), generator.generateCode(), classLoader, metadata)
            .asSubclass(ExecutableProcess.class);
        return new CompiledProcessRuntime(compilation.semanticPlan(), executableClass, scriptPrograms);
    }
}
