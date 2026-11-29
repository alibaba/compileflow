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

import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Cooperative cancellation checkpoints shared by generated and interpreted process code.
 *
 * @author yusu
 */
public final class ExecutionCancellation {
    private static final ThreadLocal<State> CURRENT = new ThreadLocal<>();

    private ExecutionCancellation() {
    }

    /**
     * Stops engine-owned control flow after cancellation, including when an action cleared its
     * thread's interrupt status. This does not attempt to forcibly stop application code.
     */
    public static void checkpoint() {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Process execution was interrupted");
        }
        for (State state = CURRENT.get(); state != null; state = state.parent) {
            if (state.terminal.get() != null) {
                throw new CancellationException("Process execution was cancelled");
            }
        }
    }

    static State capture() {
        return CURRENT.get();
    }

    static Scope bind(State state) {
        State previous = CURRENT.get();
        replace(state);
        return () -> replace(previous);
    }

    static ParallelExecutor.CoordinationDomain coordinationFor(ExecutorService owner) {
        for (State state = CURRENT.get(); state != null; state = state.parent) {
            if (state.owner == owner) {
                return state.coordination;
            }
        }
        return null;
    }

    private static void replace(State state) {
        if (state == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(state);
        }
    }

    interface Scope extends AutoCloseable {
        @Override
        void close();
    }

    static final class State {
        private final State parent;
        private final ExecutorService owner;
        private final ParallelExecutor.CoordinationDomain coordination;
        private final long graceNanos;
        private final AtomicReference<Terminal> terminal = new AtomicReference<>();

        State(ExecutorService owner, Duration grace, ParallelExecutor.CoordinationDomain coordination) {
            this.parent = capture();
            this.owner = owner;
            this.coordination = coordination;
            this.graceNanos = toNanosSaturated(grace);
        }

        Throwable fail(Throwable failure) {
            return failAt(failure, System.nanoTime());
        }

        Throwable failAt(Throwable failure, long startedAtNanos) {
            Terminal proposed = new Terminal(failure, startedAtNanos);
            Terminal previous = terminal.compareAndExchange(null, proposed);
            return previous == null ? failure : previous.failure();
        }

        Throwable failure() {
            Terminal current = terminal.get();
            return current == null ? null : current.failure();
        }

        boolean descendsFrom(State ancestor) {
            for (State state = parent; state != null; state = state.parent) {
                if (state == ancestor) {
                    return true;
                }
            }
            return false;
        }

        long cancellationStartedAtNanos() {
            Terminal current = terminal.get();
            return current == null ? System.nanoTime() : current.startedAtNanos();
        }

        long remainingNanos() {
            long remaining = graceNanos;
            long now = System.nanoTime();
            for (State state = this; state != null; state = state.parent) {
                Terminal stopped = state.terminal.get();
                if (stopped != null) {
                    long elapsed = Math.max(0L, now - stopped.startedAtNanos());
                    remaining = Math.min(remaining, Math.max(0L, state.graceNanos - elapsed));
                }
            }
            return remaining;
        }

        private static long toNanosSaturated(Duration grace) {
            try {
                return grace.toNanos();
            } catch (ArithmeticException overflow) {
                return Long.MAX_VALUE;
            }
        }
    }

    private record Terminal(Throwable failure, long startedAtNanos) {}
}
