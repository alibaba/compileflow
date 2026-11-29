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
package com.alibaba.compileflow.examples.standalone;

import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

/** Application-owned business actions used to observe real engine workers and generated loaders. */
public final class ResourceActions implements AutoCloseable {
    final CountDownLatch actionsEntered = new CountDownLatch(2);
    final CountDownLatch releaseActions = new CountDownLatch(1);
    final ConcurrentHashMap<Long, Thread> actionThreads = new ConcurrentHashMap<>();
    final AtomicInteger actions = new AtomicInteger();
    final ReferenceQueue<ClassLoader> reclaimedLoaders = new ReferenceQueue<>();
    private final List<WeakReference<ClassLoader>> generated = new ArrayList<>();
    private final ClassLoader borrowedLoader;
    private volatile boolean closed;

    ResourceActions(ClassLoader borrowedLoader) { this.borrowedLoader = borrowedLoader; }

    public Integer timed() { return action(7); }
    public Integer parallel() { return action(11); }

    private Integer action(int result) {
        requireOpen();
        actions.incrementAndGet();
        Thread thread = Thread.currentThread();
        actionThreads.put(thread.getId(), thread);
        // Observe actual generated caller loaders without importing or reflecting on core internals.
        StackWalker.getInstance(Set.of(StackWalker.Option.RETAIN_CLASS_REFERENCE,
                StackWalker.Option.SHOW_HIDDEN_FRAMES)).forEach(frame -> {
            ClassLoader loader = frame.getDeclaringClass().getClassLoader();
            if (loader != null && loader.getParent() == borrowedLoader) recordLoader(loader);
        });
        actionsEntered.countDown();
        ResourceProbe.await(releaseActions, "application action release");
        return result;
    }

    private synchronized void recordLoader(ClassLoader loader) {
        if (generated.stream().noneMatch(reference -> reference.get() == loader))
            generated.add(new WeakReference<>(loader, reclaimedLoaders));
    }

    synchronized List<WeakReference<ClassLoader>> generatedLoaders() { return List.copyOf(generated); }

    public int hostRead() { requireOpen(); return 42; }
    boolean isClosed() { return closed; }
    private void requireOpen() { if (closed) throw new IllegalStateException("Application resource is closed"); }
    @Override public void close() { closed = true; }

}
