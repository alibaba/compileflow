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
package com.alibaba.compileflow.engine.core.runtime.script;

import com.alibaba.compileflow.common.extension.ExtensionManager;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptException;
import com.alibaba.compileflow.engine.spi.script.ScriptExecutor;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.Function;

/**
 * Immutable engine-scoped lookup table for script execution.
 *
 * @author yusu
 */
public final class ScriptExecutorRegistry {
    private final Map<String, ScriptExecutor> scriptExecutorMap;

    private ScriptExecutorRegistry(Map<String, ScriptExecutor> scriptExecutors) {
        this.scriptExecutorMap = Collections.unmodifiableMap(new LinkedHashMap<>(scriptExecutors));
    }

    /**
     * Discovers and selects engine-owned executors once by their canonical language.
     * The selected language bindings are retained without querying provider names again.
     */
    public static ScriptExecutorRegistry discover(ExtensionManager extensions) {
        Objects.requireNonNull(extensions, "extensions");
        Function<ScriptExecutor, String> canonicalLanguage =
                executor -> ScriptExecutor.requireCanonicalLanguage(executor.language());
        Map<String, ScriptExecutor> selected =
                extensions.getNamedExtensions(ScriptExecutor.EXT_CODE, ScriptExecutor.class, canonicalLanguage);
        return new ScriptExecutorRegistry(selected);
    }

    /**
     * Creates a language registry from the supplied executors only.
     *
     * @param executors script executors in startup registration order
     * @return script executor registry
     */
    public static ScriptExecutorRegistry from(Collection<? extends ScriptExecutor> executors) {
        return new ScriptExecutorRegistry(index(executors));
    }

    private static Map<String, ScriptExecutor> index(Collection<? extends ScriptExecutor> executors) {
        Map<String, ScriptExecutor> resolved = new LinkedHashMap<>();
        for (ScriptExecutor executor : Objects.requireNonNull(executors, "script executors must not be null")) {
            Objects.requireNonNull(executor, "script executor must not be null");
            String language = ScriptExecutor.requireCanonicalLanguage(executor.language());
            ScriptExecutor existing = resolved.putIfAbsent(language, executor);
            if (existing != null) {
                throw duplicateExecutor(language, existing, executor);
            }
        }
        return resolved;
    }

    private static CompileFlowException.ConfigurationException duplicateExecutor(String language,
            ScriptExecutor existing, ScriptExecutor duplicate) {
        return new CompileFlowException.ConfigurationException(ErrorCode.CF_CONFIG_001,
                "Duplicate script executors for language '" + language + "': " + existing.getClass().getName() + " and "
                + duplicate.getClass().getName());
    }

    /**
     * Looks up a registered script executor by language name.
     *
     * @param name canonical script language key
     * @return registered executor
     */
    public ScriptExecutor getScriptExecutor(String name) {
        // All keys are canonical at registration. An exact hit needs no second grammar check.
        ScriptExecutor executor = scriptExecutorMap.get(name);
        if (executor == null) {
            String language = ScriptExecutor.requireCanonicalLanguage(name);
            throw new CompileFlowException.ConfigurationException(ErrorCode.CF_CONFIG_003,
                    "No script executor is registered for language '" + language + "'. Available languages: "
                    + scriptExecutorMap.keySet());
        }
        return executor;
    }

    /**
     * Returns the canonical language names available to process compilation.
     *
     * @return immutable language-name set
     */
    public Set<String> getLanguageNames() {
        return scriptExecutorMap.keySet();
    }

    /**
     * Validates one complete script program specification with its registered provider.
     */
    public void validate(ScriptProgramSpec spec) {
        Objects.requireNonNull(spec, "spec");
        ScriptExecutor executor = getScriptExecutor(spec.language());
        validate(spec, executor);
    }

    private static void validate(ScriptProgramSpec spec, ScriptExecutor executor) {
        try {
            executor.validate(spec);
        } catch (ScriptException classified) {
            throw classified;
        } catch (RuntimeException providerFailure) {
            throw new ScriptException(ScriptException.Kind.INVALID_SOURCE,
                    "Script source validation failed for language '" + spec.language() + "'", providerFailure);
        }
    }

    /**
     * Compiles a complete definition-owned script program for the requesting runtime.
     *
     * @param spec source and explicit declared signature
     * @return provider-owned disposable program
     */
    public ScriptProgram compile(ScriptProgramSpec spec) {
        Objects.requireNonNull(spec, "spec");
        ScriptExecutor executor = getScriptExecutor(spec.language());
        return compile(spec, executor);
    }

    /**
     * Evaluates one program owned by the active runtime.
     */
    public Object evaluate(ScriptProgram program, Map<String, ?> context) {
        ScriptProgram artifact = Objects.requireNonNull(program, "program");
        try {
            return getScriptExecutor(artifact.language())
                .evaluate(artifact, Objects.requireNonNull(context, "context"));
        } catch (ScriptException classified) {
            throw classified;
        } catch (CancellationException cancelled) {
            throw new ScriptException(ScriptException.Kind.CANCELLED,
                    "Script evaluation was cancelled for language '" + artifact.language() + "'", cancelled);
        } catch (RuntimeException providerFailure) {
            throw new ScriptException(ScriptException.Kind.EVALUATION_FAILED,
                    "Script evaluation failed for language '" + artifact.language() + "'", providerFailure);
        }
    }

    private ScriptProgram compile(ScriptProgramSpec spec, ScriptExecutor executor) {
        try {
            ScriptProgram program = Objects.requireNonNull(executor.compile(spec), "scriptProgram");
            String programLanguage = ScriptExecutor.requireCanonicalLanguage(program.language());
            if (!spec.language().equals(programLanguage)) {
                throw new ScriptException(ScriptException.Kind.COMPILATION_FAILED,
                        "ScriptExecutor for language '" + spec.language() + "' returned a program for language '" + programLanguage + "'");
            }
            return program;
        } catch (ScriptException classified) {
            throw classified;
        } catch (RuntimeException providerFailure) {
            throw new ScriptException(ScriptException.Kind.COMPILATION_FAILED,
                    "Script compilation failed for language '" + spec.language() + "'", providerFailure);
        }
    }
}
