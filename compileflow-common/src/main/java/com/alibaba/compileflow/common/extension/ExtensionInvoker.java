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
package com.alibaba.compileflow.common.extension;

import com.alibaba.compileflow.common.diagnostics.SafeFailureDiagnostics;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/**
 * Invokes the extension protocol against one manager.
 *
 * <p>The operation code identifies a candidate set and its declaring interface. The typed callback
 * performs the Java invocation; the code is not an invocation permission or a reflective dispatch.
 * Each invocation selects candidates of its explicit extension type. Context-aware calls
 * bind the context type to that interface and evaluate {@link Extension#support(ExtensionContext)}
 * for each call. A null context skips this predicate. First initializes candidates only as needed,
 * invokes only the first match, and
 * propagates failure; it never retries another implementation. All is best-effort observer
 * broadcast: predicate and callback exceptions are logged and later observers still run, while
 * Errors propagate. Correctness-bearing operations should consume the manager's candidates
 * and keep their own domain failure contract.
 */
public final class ExtensionInvoker {
    private static final System.Logger LOGGER = System.getLogger(ExtensionInvoker.class.getName());
    private final ExtensionManager manager;

    /**
     * Creates an invoker using the supplied manager's discovered extension order.
     *
     * @param manager the owning component's extension manager
     */
    public ExtensionInvoker(ExtensionManager manager) {
        this.manager = Objects.requireNonNull(manager, "manager");
    }

    /**
     * Invokes the first extension of the requested type without evaluating its support predicate.
     *
     * @param code declared extension operation code
     * @param type extension interface used to select candidates
     * @param callback operation to invoke once
     * @param <T> result type
     * @param <E> extension type
     * @return the callback result, which may be {@code null}
     * @throws ExtensionException if no extension matches the operation and type
     * @throws IllegalStateException if the callback throws a checked exception
     */
    public <T, E extends Extension<?>> T invokeFirst(String code, Class<E> type,
            ExtensionCallback<? super E, ? extends T> callback) {
        return invokeFirst(code, type, candidate -> true, callback);
    }

    /**
     * Invokes the first typed extension supporting the context, initializing candidates only until a match.
     * A construction, initialization, predicate or invocation failure never selects a later candidate.
     * Runtime exceptions and errors propagate; checked callback failures are wrapped, and an
     * interrupted callback restores the current thread's interrupt status.
     *
     * @param context context tested by each support predicate, or {@code null} to skip predicates
     * @param code declared extension operation code
     * @param type extension interface accepting the supplied context type
     * @param callback operation to invoke once on the first match
     * @param <T> result type
     * @param <C> context type
     * @param <E> extension type
     * @return the callback result, which may be {@code null}
     * @throws ExtensionException if no extension matches the operation, type and context
     * @throws IllegalStateException if the callback throws a checked exception
     */
    public <T, C extends ExtensionContext, E extends Extension<? super C>> T invokeFirst(C context, String code,
            Class<E> type, ExtensionCallback<? super E, ? extends T> callback) {
        return context == null
                ? invokeFirst(code, type, callback)
                : invokeFirst(code, type, extension -> extension.support(context), callback);
    }

    /**
     * Broadcasts to typed extensions without evaluating support predicates.
     *
     * @param code declared extension operation code
     * @param type extension interface used to select candidates
     * @param callback observer operation to invoke on each extension
     * @param <T> result type
     * @param <E> extension type
     * @return immutable non-null results in extension order, excluding failed callbacks
     */
    public <T, E extends Extension<?>> List<T> invokeAll(String code, Class<E> type,
            ExtensionCallback<? super E, ? extends T> callback) {
        return invokeAll(code, type, extension -> true, callback);
    }

    /**
     * Broadcasts to typed extensions supporting the context using best-effort observer semantics.
     * Predicate and callback exceptions are logged and later extensions still run; errors propagate.
     * An interrupted callback restores the current thread's interrupt status before broadcasting continues.
     *
     * @param context context tested by each support predicate, or {@code null} to skip predicates
     * @param code declared extension operation code
     * @param type extension interface accepting the supplied context type
     * @param callback observer operation to invoke on each matching extension
     * @param <T> result type
     * @param <C> context type
     * @param <E> extension type
     * @return immutable non-null results in extension order, excluding failed callbacks
     */
    public <T, C extends ExtensionContext, E extends Extension<? super C>> List<T> invokeAll(C context, String code,
            Class<E> type, ExtensionCallback<? super E, ? extends T> callback) {
        return invokeAll(code, type, extension -> context == null || extension.support(context), callback);
    }

    private <T, E extends Extension<?>> T invokeFirst(String code, Class<E> type, Predicate<E> supported,
            ExtensionCallback<? super E, ? extends T> callback) {
        Objects.requireNonNull(callback, "callback");
        E selected = manager.findFirst(code, type, supported);
        if (selected == null) {
            throw noMatch(code, type);
        }
        return invokeSelected(code, selected, callback);
    }

    private static ExtensionException noMatch(String code, Class<?> type) {
        return new ExtensionException("No matching extension for operation " + code + " and type " + type.getName());
    }

    private static <T, E extends Extension<?>> T invokeSelected(String code, E extension,
            ExtensionCallback<? super E, ? extends T> callback) {
        try {
            return callback.execute(extension);
        } catch (RuntimeException failure) {
            throw failure;
        } catch (Exception failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("Extension operation failed: " + code, failure);
        }
    }

    private <T, E extends Extension<?>> List<T> invokeAll(String code, Class<E> type, Predicate<E> supported,
            ExtensionCallback<? super E, ? extends T> callback) {
        Objects.requireNonNull(callback, "callback");
        List<T> results = new ArrayList<>();
        for (E extension : manager.getExtensions(code, type)) {
            try {
                if (!supported.test(extension)) {
                    continue;
                }
                T result = callback.execute(extension);
                if (result != null) {
                    results.add(result);
                }
            } catch (Exception failure) {
                if (failure instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                logObserverFailure(code, failure);
            }
        }
        return List.copyOf(results);
    }

    private static void logObserverFailure(String code, Exception failure) {
        try {
            if (LOGGER.isLoggable(System.Logger.Level.WARNING)) {
                LOGGER.log(System.Logger.Level.WARNING,
                        "Extension observer failed: " + code + ", diagnostic=" + SafeFailureDiagnostics.summarize(
                                failure));
            }
        } catch (RuntimeException unavailable) {
            // Best-effort diagnostics must not prevent notification of later observers.
        }
    }
}
