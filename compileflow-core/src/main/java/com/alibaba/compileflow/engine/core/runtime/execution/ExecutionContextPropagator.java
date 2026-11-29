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
package com.alibaba.compileflow.engine.core.runtime.execution;

import com.alibaba.compileflow.engine.core.observability.LogContext;
import com.alibaba.compileflow.engine.core.runtime.context.EngineExecutionContext;
import com.alibaba.compileflow.engine.core.runtime.context.EngineExecutionContextHolder;
import com.alibaba.compileflow.engine.spi.execution.ActionExecutionContext;
import com.alibaba.compileflow.engine.spi.execution.ProcessContextPropagator;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.Callable;

/**
 * Propagates engine execution context across async boundaries.
 *
 * @author yusu
 */
public final class ExecutionContextPropagator {
    private ExecutionContextPropagator() {
    }

    public static ContextSnapshot capture() {
        EngineExecutionContext context = EngineExecutionContextHolder.current();
        return capture(context != null && context.isMdcPropagationEnabled());
    }

    public static ContextSnapshot capture(boolean includeMdc) {
        ClassLoader contextClassLoader = Thread.currentThread().getContextClassLoader();
        Map<String, String> mdcContext = includeMdc ? LogContext.capture().orElse(null) : null;
        EngineExecutionContext engineContext = EngineExecutionContextHolder.current();
        ActionExecutionContext actionContext = ActionExecutionContext.currentOptional().orElse(null);
        ProcessContextPropagator.Snapshot applicationContext = engineContext == null
                ? ProcessContextPropagator.none().capture()
                : engineContext.contextPropagator().capture();
        return new ContextSnapshot(contextClassLoader, mdcContext, engineContext, actionContext,
                ExecutionCancellation.capture(),
                Objects.requireNonNull(applicationContext, "ProcessContextPropagator returned null snapshot"));
    }

    static <T> Callable<T> wrap(Callable<T> callable, ContextSnapshot snapshot) {
        ContextSnapshot capturedContext = snapshot != null ? snapshot : capture();
        return () -> {
            BoundContext context = BoundContext.open(capturedContext);
            T result;
            try {
                result = callable.call();
            } catch (Throwable failure) {
                context.closeAfterFailure(failure);
                throw failure;
            }
            context.close();
            return result;
        };
    }

    public static Runnable wrap(Runnable runnable, ContextSnapshot snapshot) {
        ContextSnapshot capturedContext = snapshot != null ? snapshot : capture();
        return () -> {
            BoundContext context = BoundContext.open(capturedContext);
            try {
                runnable.run();
            } catch (Throwable failure) {
                context.closeAfterFailure(failure);
                throw failure;
            }
            context.close();
        };
    }

    private static ActionExecutionContext.Scope bindActionContext(ActionExecutionContext context) {
        return context == null ? ActionExecutionContext.suspend() : ActionExecutionContext.open(context);
    }

    private static void replaceEngineContext(EngineExecutionContext context) {
        if (context == null) {
            EngineExecutionContextHolder.clear();
        } else {
            EngineExecutionContextHolder.set(context);
        }
    }

    private static void replaceContextClassLoader(ClassLoader classLoader) {
        try {
            Thread.currentThread().setContextClassLoader(classLoader);
        } catch (SecurityException ignored) {
            // A restrictive security manager may reject optional TCCL propagation.
        }
    }

    private static final class BoundContext implements AutoCloseable {
        private final ClassLoader originalClassLoader;
        private final Optional<Map<String, String>> originalMdc;
        private final EngineExecutionContext originalEngineContext;
        private final ActionExecutionContext.Scope actionScope;
        private final ExecutionCancellation.Scope cancellationScope;
        private ProcessContextPropagator.Scope applicationScope = () -> {};

        private BoundContext(ClassLoader originalClassLoader, Optional<Map<String, String>> originalMdc,
                EngineExecutionContext originalEngineContext, ActionExecutionContext.Scope actionScope,
                ExecutionCancellation.Scope cancellationScope) {
            this.originalClassLoader = originalClassLoader;
            this.originalMdc = originalMdc;
            this.originalEngineContext = originalEngineContext;
            this.actionScope = actionScope;
            this.cancellationScope = cancellationScope;
        }

        private static BoundContext open(ContextSnapshot snapshot) {
            BoundContext context = new BoundContext(Thread.currentThread().getContextClassLoader(), LogContext.capture(),
                    EngineExecutionContextHolder.current(), bindActionContext(snapshot.actionContext),
                    ExecutionCancellation.bind(snapshot.cancellation));
            try {
                replaceContextClassLoader(snapshot.classLoader);
                if (context.originalMdc.isPresent()) {
                    LogContext.setContext(snapshot.mdcContext);
                }
                replaceEngineContext(snapshot.engineContext);
                context.applicationScope = Objects.requireNonNull(snapshot.applicationContext.open(),
                        "ProcessContextPropagator snapshot returned null scope");
                return context;
            } catch (RuntimeException | Error failure) {
                context.closeAfterFailure(failure);
                throw failure;
            }
        }

        private void closeAfterFailure(Throwable failure) {
            try {
                close();
            } catch (Throwable cleanupFailure) {
                if (cleanupFailure != failure) {
                    failure.addSuppressed(cleanupFailure);
                }
            }
        }

        @Override
        public void close() {
            ActionExecutionContext.Scope engineScope = actionScope;
            ProcessContextPropagator.Scope ambientScope = applicationScope;
            try (engineScope;
                    ambientScope) {
                // Resource declarations restore application context before engine context.
            } finally {
                try {
                    try {
                        originalMdc.ifPresent(LogContext::setContext);
                    } finally {
                        replaceEngineContext(originalEngineContext);
                        replaceContextClassLoader(originalClassLoader);
                    }
                } finally {
                    cancellationScope.close();
                }
            }
        }
    }

    public static final class ContextSnapshot {
        final ClassLoader classLoader;
        final Map<String, String> mdcContext;
        final EngineExecutionContext engineContext;
        final ActionExecutionContext actionContext;
        final ExecutionCancellation.State cancellation;
        final ProcessContextPropagator.Snapshot applicationContext;

        ContextSnapshot(ClassLoader classLoader, Map<String, String> mdcContext, EngineExecutionContext engineContext,
                ActionExecutionContext actionContext, ExecutionCancellation.State cancellation,
                ProcessContextPropagator.Snapshot applicationContext) {
            this.classLoader = classLoader;
            this.mdcContext = mdcContext;
            this.engineContext = engineContext;
            this.actionContext = actionContext;
            this.cancellation = cancellation;
            this.applicationContext = applicationContext;
        }
    }
}
