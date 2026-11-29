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

import com.alibaba.compileflow.common.extension.ExtensionRealization;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptException;
import com.alibaba.compileflow.engine.spi.script.ScriptExecutor;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import com.alibaba.qlexpress4.ClassSupplier;
import com.alibaba.qlexpress4.Express4Runner;
import com.alibaba.qlexpress4.InitOptions;
import com.alibaba.qlexpress4.QLOptions;
import com.alibaba.qlexpress4.api.parsecache.LoadedParseCache;
import com.alibaba.qlexpress4.api.parsecache.SerializableParseCache;
import com.alibaba.qlexpress4.exception.QLErrorCodes;
import com.alibaba.qlexpress4.exception.QLException;
import com.alibaba.qlexpress4.exception.QLTimeoutException;
import com.alibaba.qlexpress4.runtime.context.MapExpressContext;
import com.alibaba.qlexpress4.security.QLSecurityStrategy;
import java.lang.reflect.Array;
import java.time.Duration;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.Function;

/**
 * Automatically discovered QLExpress executor with a fixed isolated language profile.
 *
 * <p>Each engine that selects this implementation owns its executor instance. The runner and
 * prepared programs are ordinary in-memory objects and require no explicit shutdown. Each evaluation
 * snapshots its explicitly mapped data inputs before starting the cooperative script timeout.
 *
 * @author yusu
 */
@ExtensionRealization(priority = Integer.MIN_VALUE)
public final class QlExpressScriptExecutor implements ScriptExecutor {
    private static final Duration TIMEOUT = Duration.ofSeconds(1);
    private static final int MAX_ARRAY_LENGTH = 10_000;
    private final ClassLoader classLoader;
    private Express4Runner runner;

    /**
     * Creates an executor using this implementation's class loader for provider-internal types.
     */
    public QlExpressScriptExecutor() {
        this(QlExpressScriptExecutor.class.getClassLoader());
    }

    /**
     * Creates an executor whose runner is initialized on the first script use.
     *
     * @param classLoader  class loader used only for provider-internal type resolution
     */
    public QlExpressScriptExecutor(ClassLoader classLoader) {
        this.classLoader = Objects.requireNonNull(classLoader, "classLoader");
    }

    private synchronized Express4Runner runner() {
        if (runner == null) {
            Express4Runner created = new Express4Runner(InitOptions
                .builder()
                .classSupplier(classSupplier(classLoader))
                .securityStrategy(QLSecurityStrategy.isolation())
                .build());
            registerSafeFunctions(created);
            runner = created;
        }
        return runner;
    }

    private static ClassSupplier classSupplier(ClassLoader classLoader) {
        return className -> {
            try {
                return Class.forName(className, false, classLoader);
            } catch (ClassNotFoundException | NoClassDefFoundError ignored) {
                return null;
            }
        };
    }

    private static void registerSafeFunctions(Express4Runner runner) {
        Function<Object, Integer> size = QlExpressScriptExecutor::sizeOf;
        if (!runner.addFunction("size", size)) {
            throw new IllegalStateException("Failed to register the built-in QL size function");
        }
    }

    private static int sizeOf(Object value) {
        if (value instanceof Collection<?> collection) {
            return collection.size();
        }
        if (value instanceof Map<?, ?> map) {
            return map.size();
        }
        if (value instanceof CharSequence chars) {
            return chars.length();
        }
        if (value != null && value.getClass().isArray()) {
            return Array.getLength(value);
        }
        throw new IllegalArgumentException("size() requires a collection, map, string, or array");
    }

    @Override
    public String language() {
        return "qlexpress";
    }

    @Override
    public void validate(ScriptProgramSpec spec) {
        compile(requireSource(spec, ScriptException.Kind.INVALID_SOURCE), ScriptException.Kind.INVALID_SOURCE);
    }

    @Override
    public ScriptProgram compile(ScriptProgramSpec spec) {
        return new QlScriptProgram(this,
                compile(requireSource(spec, ScriptException.Kind.COMPILATION_FAILED),
                        ScriptException.Kind.COMPILATION_FAILED));
    }

    private static String requireSource(ScriptProgramSpec spec, ScriptException.Kind failureKind) {
        ScriptProgramSpec exact = Objects.requireNonNull(spec, "spec");
        if (!"qlexpress".equals(exact.language())) {
            throw new ScriptException(failureKind,
                    "QL script executor only compiles language 'qlexpress', not '" + exact.language() + "'");
        }
        return exact.source();
    }

    private LoadedParseCache compile(String source, ScriptException.Kind failureKind) {
        Express4Runner active = runner();
        String exactSource = Objects.requireNonNull(source, "source");
        try {
            SerializableParseCache parsed = active.parseToSerializableCache(exactSource);
            QlTimeoutChecks.addAtLambdaEntries(parsed);
            return active.loadSerializableCache(parsed);
        } catch (RuntimeException failure) {
            throw new ScriptException(failureKind, "QL script compilation failed", failure);
        }
    }

    @Override
    public Object evaluate(ScriptProgram script, Map<String, ?> context) {
        if (!(script instanceof QlScriptProgram program) || program.owner() != this) {
            throw new ScriptException(ScriptException.Kind.EVALUATION_FAILED,
                    "Script program was not created by this QL executor");
        }
        checkInterrupted();
        Express4Runner active = runner();
        QLOptions options = QLOptions
            .builder()
            .timeoutMillis(TIMEOUT.toMillis())
            .maxArrLength(MAX_ARRAY_LENGTH)
            .build();
        try {
            Map<String, Object> variables = QlInputSnapshots.copy(context);
            checkInterrupted();
            long started = System.nanoTime();
            Object result = active.execute(program.compiled(), new MapExpressContext(variables), options).getResult();
            checkInterrupted();
            if (System.nanoTime() - started >= TIMEOUT.toNanos()) {
                throw new ScriptException(ScriptException.Kind.TIMED_OUT, "QL script evaluation timed out");
            }
            return result;
        } catch (CancellationException cancelled) {
            throw new ScriptException(ScriptException.Kind.CANCELLED, "QL script evaluation was cancelled", cancelled);
        } catch (RuntimeException failure) {
            if (Thread.currentThread().isInterrupted()) {
                throw new ScriptException(ScriptException.Kind.CANCELLED, "QL script evaluation was interrupted",
                        failure);
            }
            if (failure instanceof ScriptException scriptFailure) {
                throw scriptFailure;
            }
            if (failure instanceof QLTimeoutException) {
                throw new ScriptException(ScriptException.Kind.TIMED_OUT, "QL script evaluation timed out", failure);
            }
            if (failure instanceof QLException qlFailure
                    && QLErrorCodes.EXCEED_MAX_ARR_LENGTH.name().equals(qlFailure.getErrorCode())) {
                throw new ScriptException(ScriptException.Kind.LIMIT_EXCEEDED, "QL script array length limit exceeded",
                        failure);
            }
            throw new ScriptException(ScriptException.Kind.EVALUATION_FAILED, "QL script evaluation failed", failure);
        }
    }

    private static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) {
            throw new ScriptException(ScriptException.Kind.CANCELLED, "QL script evaluation was interrupted");
        }
    }

    private record QlScriptProgram(QlExpressScriptExecutor owner, LoadedParseCache compiled) implements ScriptProgram {
        private QlScriptProgram {
            Objects.requireNonNull(compiled, "compiled");
        }

        @Override
        public String language() {
            return "qlexpress";
        }
    }
}
