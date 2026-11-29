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
package com.alibaba.compileflow.engine.core.concurrent;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RunnableFuture;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Bounds unfinished coordination work independently of the worker's queue handoff.
 *
 * <p>A Future can publish its result before its worker returns to the queue. That completed
 * operation no longer occupies admission, even while its worker finishes framework cleanup.
 * The internal queue only transports already admitted work; it does not grant extra pending slots.
 * Cancelled running work retains admission until its runner actually returns.</p>
 *
 * @author yusu
 */
class CoordinatorThreadPoolExecutor extends ThreadPoolExecutor {
    private final int concurrency;
    private final long capacity;
    private final Object admissionLock = new Object();
    private final Set<Admission> admitted = new HashSet<>();
    private final Set<Admission> running = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean stopping = new AtomicBoolean();

    CoordinatorThreadPoolExecutor(int concurrency, int pending, ThreadFactory factory) {
        this(concurrency, pending, factory, new LinkedBlockingQueue<>());
    }

    CoordinatorThreadPoolExecutor(int concurrency, int pending, ThreadFactory factory, BlockingQueue<Runnable> queue) {
        super(concurrency, concurrency, 0L, TimeUnit.MILLISECONDS, queue, factory, new AbortPolicy());
        this.concurrency = concurrency;
        this.capacity = (long) concurrency + pending;
    }

    @Override
    public void execute(Runnable command) {
        Objects.requireNonNull(command, "command");
        synchronized (admissionLock) {
            releaseCompleted();
            if (isShutdown() || admitted.size() >= capacity) {
                getRejectedExecutionHandler().rejectedExecution(command, this);
                return;
            }
            Admission admission = new Admission(command);
            admitted.add(admission);
            try {
                super.execute(admission);
            } catch (RuntimeException | Error failure) {
                super.remove(admission);
                admitted.remove(admission);
                throw failure;
            }
        }
    }

    long activeAdmissions() {
        synchronized (admissionLock) {
            releaseCompleted();
            return Math.min(concurrency, admitted.size());
        }
    }

    long pendingAdmissions() {
        synchronized (admissionLock) {
            releaseCompleted();
            return Math.max(0, admitted.size() - concurrency);
        }
    }

    /**
     * Must hold admissionLock. Never release a queued wrapper without removing it first.
     */
    private void releaseCompleted() {
        Iterator<Admission> iterator = admitted.iterator();
        while (iterator.hasNext()) {
            Admission admission = iterator.next();
            if (admission.command instanceof Future<?> future && future.isDone()
                    && (admission.started ? !future.isCancelled() : super.remove(admission))) {
                iterator.remove();
            }
        }
    }

    @Override
    public boolean remove(Runnable command) {
        synchronized (admissionLock) {
            Iterator<Admission> iterator = admitted.iterator();
            while (iterator.hasNext()) {
                Admission admission = iterator.next();
                if ((admission == command || admission.command == command) && super.remove(admission)) {
                    iterator.remove();
                    return true;
                }
            }
            return false;
        }
    }

    @Override
    protected void beforeExecute(Thread thread, Runnable task) {
        Admission admission = (Admission) task;
        synchronized (admissionLock) {
            admission.started = true;
            running.add(admission);
        }
        if (stopping.get()) {
            admission.cancel(true);
        }
        super.beforeExecute(thread, task);
    }

    @Override
    protected void afterExecute(Runnable task, Throwable failure) {
        try {
            super.afterExecute(task, failure);
        } finally {
            running.remove((Admission) task);
        }
    }

    @Override
    public List<Runnable> shutdownNow() {
        stopping.set(true);
        List<Runnable> pending = super.shutdownNow();
        List<Runnable> commands = new ArrayList<>(pending.size());
        for (Runnable task : pending) {
            Admission admission = (Admission) task;
            synchronized (admissionLock) {
                admitted.remove(admission);
            }
            admission.cancel(false);
            commands.add(admission.command);
        }
        for (Admission admission : running) {
            admission.cancel(true);
        }
        return commands;
    }

    @Override
    protected <T> RunnableFuture<T> newTaskFor(Callable<T> callable) {
        return new RemovingFutureTask<>(callable);
    }

    @Override
    protected <T> RunnableFuture<T> newTaskFor(Runnable runnable, T value) {
        return new RemovingFutureTask<>(Executors.callable(runnable, value));
    }

    private final class RemovingFutureTask<T> extends FutureTask<T> {
        private RemovingFutureTask(Callable<T> callable) {
            super(callable);
        }

        @Override
        public boolean cancel(boolean mayInterruptIfRunning) {
            boolean cancelled = super.cancel(mayInterruptIfRunning);
            if (cancelled) {
                remove(this);
            }
            return cancelled;
        }
    }

    private final class Admission implements Runnable {
        private final Runnable command;
        private boolean started;

        private Admission(Runnable command) {
            this.command = command;
        }

        @Override
        public void run() {
            try {
                command.run();
            } finally {
                synchronized (admissionLock) {
                    admitted.remove(this);
                }
            }
        }

        private void cancel(boolean interrupt) {
            if (command instanceof Future<?> future) {
                future.cancel(interrupt);
            }
        }
    }
}
