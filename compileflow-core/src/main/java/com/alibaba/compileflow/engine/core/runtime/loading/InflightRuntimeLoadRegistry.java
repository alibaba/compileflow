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
package com.alibaba.compileflow.engine.core.runtime.loading;

import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeEntry;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeIdentity;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Shares one compilation until its callers finish consuming the result.
 *
 * <p>Successful preparation is not itself cache publication: preflight must not install a runtime
 * and a batch must retain all bindings atomically. The slot therefore remains discoverable until
 * compilation finishes and every registered caller releases it.</p>
 *
 * @author yusu
 */
final class InflightRuntimeLoadRegistry implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger(InflightRuntimeLoadRegistry.class);
    private final Map<ProcessRuntimeIdentity, Slot> inflight = new HashMap<>();
    private boolean closed;

    synchronized Registration register(ProcessRuntimeIdentity identity) {
        if (closed) {
            throw new IllegalStateException("Runtime loader is closed");
        }
        Slot proposed = new Slot();
        Slot existing = inflight.putIfAbsent(identity, proposed);
        Slot slot = existing == null ? proposed : existing;
        slot.callers++;
        return new Registration(identity, slot, existing == null);
    }

    // A timed-out warm-up may leave work which no other caller has joined.
    private synchronized boolean tryStartWarmUp(Registration registration) {
        if (registration.slot.callers != 0 && !closed) {
            return true;
        }
        inflight.remove(registration.identity, registration.slot);
        return false;
    }

    private synchronized void finish(Registration registration, boolean successful) {
        Slot slot = registration.slot;
        slot.finished = true;
        if (!successful || slot.callers == 0) {
            inflight.remove(registration.identity, slot);
        }
    }

    private synchronized void release(Registration registration) {
        if (registration.released) {
            return;
        }
        registration.released = true;
        Slot slot = registration.slot;
        slot.callers--;
        if (slot.finished && slot.callers == 0) {
            inflight.remove(registration.identity, slot);
        }
    }

    synchronized int size() {
        return inflight.size();
    }

    @Override
    public void close() {
        List<Slot> pending;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            pending = List.copyOf(inflight.values());
            inflight.clear();
        }

        long cancelled = pending
            .stream()
            .filter(slot -> slot.future.cancel(true))
            .count();
        BestEffortLogging.run(() -> LOGGER.info("Inflight runtime-load registry closed: pending={}, cancelled={}",
                pending.size(), cancelled));
    }

    static final class Slot {
        private final CompletableFuture<ProcessRuntimeEntry> future = new CompletableFuture<>();
        private int callers;
        private boolean finished;
    }

    final class Registration implements AutoCloseable {
        private final ProcessRuntimeIdentity identity;
        private final Slot slot;
        private final boolean owner;
        private boolean released;

        private Registration(ProcessRuntimeIdentity identity, Slot slot, boolean owner) {
            this.identity = identity;
            this.slot = slot;
            this.owner = owner;
        }

        CompletableFuture<ProcessRuntimeEntry> future() {
            return slot.future;
        }

        boolean owner() {
            return owner;
        }

        boolean tryStartWarmUp() {
            return InflightRuntimeLoadRegistry.this.tryStartWarmUp(this);
        }

        void finish(boolean successful) {
            InflightRuntimeLoadRegistry.this.finish(this, successful);
        }

        @Override
        public void close() {
            release(this);
        }
    }
}
