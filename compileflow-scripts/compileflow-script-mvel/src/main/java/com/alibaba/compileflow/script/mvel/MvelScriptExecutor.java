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
package com.alibaba.compileflow.script.mvel;

import com.alibaba.compileflow.common.extension.ExtensionRealization;
import com.alibaba.compileflow.engine.spi.script.ScriptException;
import com.alibaba.compileflow.engine.spi.script.ScriptExecutor;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.io.Serializable;
import java.lang.reflect.InvocationTargetException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;
import org.mvel2.MVEL;
import org.mvel2.ParserConfiguration;
import org.mvel2.ParserContext;

/**
 * Evaluates trusted MVEL expressions over explicitly mapped action inputs.
 * Evaluation borrows input values by reference. Getters and methods invoked by source must
 * respect the read-only contract for their receiver and all other reachable objects.
 *
 * @author yusu
 */
@ExtensionRealization(priority = Integer.MIN_VALUE)
public final class MvelScriptExecutor implements ScriptExecutor {
    @Override
    public String language() {
        return "mvel";
    }

    @Override
    public void validate(ScriptProgramSpec spec) {
        MvelExpression.prepare(spec, ScriptException.Kind.INVALID_SOURCE);
    }

    @Override
    public ScriptProgram compile(ScriptProgramSpec spec) {
        return new Program(this, MvelExpression.prepare(spec, ScriptException.Kind.COMPILATION_FAILED));
    }

    @Override
    public Object evaluate(ScriptProgram script, Map<String, ?> context) {
        if (!(script instanceof Program program) || program.owner != this) {
            throw new ScriptException(ScriptException.Kind.EVALUATION_FAILED,
                    "MVEL requires a program prepared by this executor");
        }
        checkInterrupted();
        if (context == null) {
            throw new ScriptException(ScriptException.Kind.EVALUATION_FAILED, "MVEL input context is missing");
        }
        Map<String, Object> variables = new HashMap<>();
        for (var entry : program.expression.bindings().entrySet()) {
            if (!context.containsKey(entry.getKey())) {
                throw new ScriptException(ScriptException.Kind.EVALUATION_FAILED, "A declared MVEL input is missing");
            }
            variables.put(entry.getValue(), context.get(entry.getKey()));
        }
        Object result = program.evaluate(variables);
        checkInterrupted();
        return result;
    }

    private static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) {
            throw new ScriptException(ScriptException.Kind.CANCELLED, "MVEL evaluation was interrupted");
        }
    }

    private static void preserveInvocationFailure(Throwable failure) {
        // MVEL wraps the synchronous mapped call in reflection and vendor exceptions.
        // Stop at that invocation boundary; a business failure may have an unrelated older cause.
        for (int depth = 0; failure != null && depth < 32; depth++) {
            if (failure instanceof InvocationTargetException invocation) {
                Throwable target = invocation.getTargetException();
                if (target instanceof Error fatal) {
                    throw fatal;
                }
                if (target instanceof CancellationException) {
                    throw new ScriptException(ScriptException.Kind.CANCELLED, "MVEL evaluation was cancelled");
                }
                if (target instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                return;
            }
            failure = failure.getCause();
        }
    }

    private static final class Program implements ScriptProgram {
        private final MvelScriptExecutor owner;
        private final MvelExpression.Prepared expression;
        private final AtomicReference<Serializable> idle = new AtomicReference<>();

        private Program(MvelScriptExecutor owner, MvelExpression.Prepared expression) {
            this.owner = owner;
            this.expression = expression;
        }

        @Override
        public String language() {
            return "mvel";
        }

        // MVEL may initialize host classes while compiling, so vendor compilation belongs to evaluation.
        private Serializable compileExpression() {
            try {
                ParserConfiguration configuration = new ParserConfiguration();
                configuration.setClassLoader(MvelScriptExecutor.class.getClassLoader());
                ParserContext parser = new ParserContext(configuration);
                for (String name : expression.bindings().values()) {
                    parser.addInput(name, Object.class);
                }
                return MVEL.compileExpression(expression.source(), parser);
            } catch (RuntimeException failure) {
                checkInterrupted();
                throw new ScriptException(ScriptException.Kind.COMPILATION_FAILED, "MVEL expression compilation failed");
            }
        }

        private Object evaluate(Map<String, Object> variables) {
            // MVEL specializes accessors during evaluation. Give each in-flight call an exclusive expression.
            Serializable compiled = idle.getAndSet(null);
            if (compiled == null) {
                compiled = compileExpression();
            }
            try {
                checkInterrupted();
                Object result = MVEL.executeExpression(compiled, variables);
                idle.compareAndSet(null, compiled);
                return result;
            } catch (CancellationException cancelled) {
                throw new ScriptException(ScriptException.Kind.CANCELLED, "MVEL evaluation was cancelled");
            } catch (RuntimeException failure) {
                preserveInvocationFailure(failure);
                checkInterrupted();
                // MVEL diagnostics can contain the full source and the receiver's string representation.
                throw new ScriptException(ScriptException.Kind.EVALUATION_FAILED, "MVEL expression evaluation failed");
            }
        }
    }
}
