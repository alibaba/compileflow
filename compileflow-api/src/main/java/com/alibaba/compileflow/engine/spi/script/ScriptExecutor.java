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
package com.alibaba.compileflow.engine.spi.script;

import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.common.extension.Extension;
import com.alibaba.compileflow.common.extension.ExtensionContext;
import com.alibaba.compileflow.common.extension.ExtensionPoint;
import java.util.Map;

/**
 * Executes explicit script-action source for one semantic language used by process definitions.
 * <p>
 * Executors are keyed by the exact canonical value returned by {@link #language()}. Executor classes,
 * libraries and compiled programs are runtime capabilities and never become process
 * identity. The current deployment is authoritative for resolving and interpreting
 * a language name.
 * <p>
 * Implementations must be thread-safe because one executor may serve concurrent Process
 * invocations and logical paths. If a compiled program is shared, the provider must make its
 * evaluation concurrency-safe or provide invocation isolation. Framework-created executors belong
 * to their engine and are closed on shutdown when they implement AutoCloseable. Script programs
 * are disposable runtime artifacts.
 *
 * @author yusu
 */
public interface ScriptExecutor extends Extension<ExtensionContext> {
    /**
     * Operation code for validation.
     */
    String EXT_VALIDATE_CODE = "com.alibaba.compileflow.engine.spi.script.ScriptExecutor.validate";
    /**
     * Operation code for evaluation.
     */
    String EXT_EVALUATE_CODE = "com.alibaba.compileflow.engine.spi.script.ScriptExecutor.evaluate";
    /**
     * Operation code for compilation.
     */
    String EXT_CODE = "com.alibaba.compileflow.engine.spi.script.ScriptExecutor.compile";

    /**
     * Validates a canonical script language key for registration and lookup.
     *
     * @param language lowercase kebab-case script language key, at most 256 characters
     * @return the unchanged language key
     * @throws CompileFlowException.ConfigurationException if the language key is invalid
     */
    static String requireCanonicalLanguage(String language) {
        if (language == null || language.isBlank()) {
            throw new CompileFlowException.ConfigurationException(ErrorCode.CF_CONFIG_001,
                    "Script language must not be blank");
        }
        if (!language.equals(language.trim())) {
            throw new CompileFlowException.ConfigurationException(ErrorCode.CF_CONFIG_001,
                    "Script language must not contain surrounding whitespace");
        }
        if (language.length() > 256) {
            throw new CompileFlowException.ConfigurationException(ErrorCode.CF_CONFIG_001,
                    "Script language must not exceed 256 characters");
        }
        if (language.chars().anyMatch(Character::isISOControl)) {
            throw new CompileFlowException.ConfigurationException(ErrorCode.CF_CONFIG_001,
                    "Script language must not contain control characters");
        }
        if (!language.matches("[a-z][a-z0-9]*(?:-[a-z0-9]+)*")) {
            throw new CompileFlowException.ConfigurationException(ErrorCode.CF_CONFIG_001,
                    "Script language must use lowercase kebab-case: " + language);
        }
        return language;
    }

    /**
     * Returns the stable lowercase kebab-case script language key.
     *
     * <p>This key identifies the language used by process definitions independently of the
     * executor implementation.
     *
     * @return canonical script language key
     */
    String language();

    /**
     * Validates one fully described script program without executing it.
     * Implementations must reject invalid syntax and violations of their compile-time language constraints.
     * Validation must not observe application or external state. Successful validation does not
     * guarantee successful evaluation.
     *
     * The specification language must equal {@link #language()}.
     *
     * @param spec definition-owned source and declared action signature
     * @throws ScriptException when the specification is invalid for this language provider
     */
    @ExtensionPoint(code = EXT_VALIDATE_CODE)
    void validate(ScriptProgramSpec spec);

    /**
     * Compiles one fully described script program for evaluation.
     * <p>
     * The returned value is runtime-local and disposable. It must not be persisted,
     * hashed into process identity, or required for recovery.
     *
     * The specification language must equal {@link #language()}.
     *
     * @param spec definition-owned source and declared action signature
     * @return executor-owned script program
     * @throws ScriptException when compilation fails
     */
    @ExtensionPoint(code = EXT_CODE)
    ScriptProgram compile(ScriptProgramSpec spec);

    /**
     * Evaluates a script program against borrowed, read-only variables.
     * <p>
     * Both provider code and script source must treat the supplied context and all reachable objects as read-only.
     * This usage contract does not guarantee immutable objects or automatic deep copying. State changes
     * must be returned through the Action's declared output mapping.
     * <p>
     * Implementations must enforce their documented runtime access restrictions. Whether observation is
     * allowed is decided by the owning Action's execution classification: replayable
     * actions require a replay-safe provider/source deployment contract, while effect
     * actions execute behind a Durable boundary.
     *
     * @param script  program returned by this executor
     * @param context variables visible to the script
     * @return evaluated result
     * @throws ScriptException when evaluation cannot produce a valid result
     */
    @ExtensionPoint(code = EXT_EVALUATE_CODE)
    Object evaluate(ScriptProgram script, Map<String, ?> context);
}
