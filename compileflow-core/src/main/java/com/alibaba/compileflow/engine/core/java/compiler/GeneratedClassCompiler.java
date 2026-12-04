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
package com.alibaba.compileflow.engine.core.java.compiler;

import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.core.java.JavaNames;
import com.alibaba.compileflow.engine.core.classloader.ProcessClassLoaderResolver;
import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Compiles generated Java source, exports optional diagnostics, and loads the result.
 *
 * @author yusu
 */
public final class GeneratedClassCompiler {
    private static final Logger LOGGER = LoggerFactory.getLogger(GeneratedClassCompiler.class);
    private final JavaDiagnosticsConfig compilationConfig;
    private final CompilationDebugExporter debugExporter;
    private final JavaSourceCompiler javaCompiler;

    public GeneratedClassCompiler() {
        this(JavaDiagnosticsConfig.defaults());
    }

    public GeneratedClassCompiler(JavaDiagnosticsConfig compilationConfig) {
        this(compilationConfig, new JdkJavaCompiler());
    }

    public GeneratedClassCompiler(JavaDiagnosticsConfig compilationConfig, JavaSourceCompiler javaCompiler) {
        this.compilationConfig = Objects.requireNonNull(compilationConfig, "compilationConfig");
        this.debugExporter = new CompilationDebugExporter(compilationConfig);
        this.javaCompiler = Objects.requireNonNull(javaCompiler, "javaCompiler");
    }

    private static String failureType(Throwable failure) {
        return failure.getClass().getName();
    }

    public Class<?> compile(String fullClassName, String sourceCode, ClassLoader classLoader) {
        return compile(fullClassName, sourceCode, classLoader, Map.of());
    }

    /**
     * Compiles one generated source and loads all emitted classes in the same loader.
     *
     * @param fullClassName primary generated class name
     * @param sourceCode generated source
     * @param classLoader parent application class loader
     * @param debugMetadata source diagnostic metadata
     * @return loaded primary class
     */
    public Class<?> compile(String fullClassName, String sourceCode, ClassLoader classLoader,
            Map<String, String> debugMetadata) {
        String validatedClassName = JavaNames.requireValidClassName(fullClassName);
        Objects.requireNonNull(sourceCode, "sourceCode must not be null");
        Objects.requireNonNull(debugMetadata, "debugMetadata must not be null");
        try {
            long startedAtNanos = System.nanoTime();
            BestEffortLogging.run(() -> LOGGER.debug("Starting generated-source compilation"));

            JavaSource javaSource = JavaSource.of(sourceCode, validatedClassName, debugMetadata);

            ClassLoader parentClassLoader =
                    ProcessClassLoaderResolver.resolveEffectiveClassLoader(classLoader, GeneratedClassCompiler.class);

            JavaCompileOptions compileOptions =
                    new JavaCompileOptions(compilationConfig.getDebugSymbols(), parentClassLoader);

            CompilationDebugExporter.DebugArtifacts debugArtifacts = debugExporter.open(javaSource, compileOptions);

            CompiledClasses compiledClasses =
                    Objects.requireNonNull(javaCompiler.compile(javaSource, compileOptions), "compiledClasses");
            compiledClasses.requirePrimaryClass(validatedClassName);
            debugArtifacts.exportBytecode(compiledClasses);
            if (debugArtifacts.getArtifactId() != null) {
                BestEffortLogging.run(() -> LOGGER.info("Compilation debug artifacts exported: compilationId={}",
                        debugArtifacts.getArtifactId()));
            }
            ClassLoader finalClassLoader = new CompiledClassLoader(parentClassLoader, compiledClasses);

            Class<?> compiledClass = finalClassLoader.loadClass(validatedClassName);
            long duration = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAtNanos);
            BestEffortLogging.run(() -> LOGGER.info("Compilation successful: durationMs={}", duration));
            return compiledClass;
        } catch (CompileFlowException failure) {
            BestEffortLogging.run(() -> LOGGER.error("Compilation failed: errorCode={}, failureType={}",
                    failure.getErrorCode().getCode(), failureType(failure)));
            throw failure;
        } catch (Exception failure) {
            try {
                BestEffortLogging.run(() -> LOGGER.error("Compilation failed: errorCode={}, failureType={}",
                        ErrorCode.CF_COMPILE_002.getCode(), failureType(failure)));
                throw new CompileFlowException(ErrorCode.CF_COMPILE_002,
                        "Failed to compile java code for class: " + validatedClassName, failure);
            } finally {
                if (failure instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
