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
package com.alibaba.compileflow.engine.core.runtime.cache;

import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeEntry;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeIdentity;
import com.alibaba.compileflow.engine.core.semantic.rules.SemanticText;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Engine-local runtimes with lock-free lookups and serialized ownership changes.
 *
 * <p>Each resident identity is either unbound and eligible for eviction, or held by one or more
 * version bindings. Each binding has its own independent set of owners. Only the final binding
 * release removes a bound identity.</p>
 *
 * @author yusu
 */
public class DefaultProcessRuntimeCache implements ProcessRuntimeCache {
    private final Object mutationLock = new Object();
    private final int maxResidentRuntimes;
    private final Runnable beforeBindingRemoval;
    private final Map<ProcessRuntimeIdentity, ProcessRuntimeEntry> runtimes = new ConcurrentHashMap<>();
    private final Map<String, Binding> bindings = new ConcurrentHashMap<>();
    // Mutation-only indexes. Exact lookups never acquire the lock or reorder the eviction list.
    private final Set<ProcessRuntimeIdentity> evictable = new LinkedHashSet<>();
    private final Map<ProcessRuntimeIdentity, Integer> bindingCounts = new HashMap<>();

    public DefaultProcessRuntimeCache(int maxResidentRuntimes) {
        this(maxResidentRuntimes, () -> {});
    }

    public DefaultProcessRuntimeCache(int maxResidentRuntimes, Runnable beforeBindingRemoval) {
        if (maxResidentRuntimes <= 0) {
            throw new IllegalArgumentException("maxResidentRuntimes must be positive");
        }
        this.maxResidentRuntimes = maxResidentRuntimes;
        this.beforeBindingRemoval = Objects.requireNonNull(beforeBindingRemoval, "beforeBindingRemoval");
    }

    @Override
    public ProcessRuntimeEntry getIfPresent(String bindingKey) {
        Binding binding = bindings.get(Objects.requireNonNull(bindingKey, "bindingKey"));
        return binding == null ? null : binding.runtime;
    }

    @Override
    public ProcessRuntimeEntry getIfPresent(ProcessRuntimeIdentity runtimeIdentity) {
        return runtimes.get(Objects.requireNonNull(runtimeIdentity, "runtimeIdentity"));
    }

    @Override
    public ProcessRuntimeEntry cacheExact(ProcessRuntimeEntry runtime) {
        ProcessRuntimeIdentity identity = Objects.requireNonNull(runtime, "runtime").getRuntimeIdentity();
        synchronized (mutationLock) {
            ProcessRuntimeEntry current = runtimes.get(identity);
            if (current != null) {
                return current;
            }
            if (runtimes.size() == maxResidentRuntimes) {
                evict(1, Set.of());
            }
            runtimes.put(identity, runtime);
            evictable.add(identity);
            return runtime;
        }
    }

    @Override
    public boolean conflictsWithImmutableBinding(String bindingKey, ProcessRuntimeIdentity runtimeIdentity) {
        Objects.requireNonNull(runtimeIdentity, "runtimeIdentity");
        ProcessRuntimeEntry current = getIfPresent(bindingKey);
        return current != null && !current.getRuntimeIdentity().equals(runtimeIdentity);
    }

    @Override
    public InstallResult installAndRetainBatch(List<Installation> installations, String ownerId) {
        List<Installation> requested = List.copyOf(Objects.requireNonNull(installations, "installations"));
        String owner = SemanticText.requireIdentity(ownerId, "ownerId");
        synchronized (mutationLock) {
            Set<String> keys = new HashSet<>();
            Set<ProcessRuntimeIdentity> candidates = new HashSet<>();
            int newlyRetainedIdentities = 0;
            int missing = 0;
            for (Installation item : requested) {
                if (!keys.add(item.bindingKey())) {
                    throw new IllegalArgumentException("Duplicate batch bindingKey: " + item.bindingKey());
                }
                ProcessRuntimeIdentity identity = item.runtime().getRuntimeIdentity();
                if (conflictsWithImmutableBinding(item.bindingKey(), identity)) {
                    return InstallResult.VERSION_CONFLICT;
                }
                if (candidates.add(identity) && !bindingCounts.containsKey(identity)) {
                    newlyRetainedIdentities++;
                    if (!runtimes.containsKey(identity)) {
                        missing++;
                    }
                }
            }
            // Validate the complete request before evicting anything, including already cached candidates.
            if (newlyRetainedIdentities > maxResidentRuntimes - bindingCounts.size()) {
                throw capacityExceeded();
            }
            evict(missing - (maxResidentRuntimes - runtimes.size()), candidates);

            boolean changed = false;
            for (Installation item : requested) {
                Binding binding = bindings.get(item.bindingKey());
                if (binding != null) {
                    binding.owners.add(owner);
                    continue;
                }
                ProcessRuntimeIdentity identity = item.runtime().getRuntimeIdentity();
                ProcessRuntimeEntry canonical = runtimes.computeIfAbsent(identity, ignored -> item.runtime());
                evictable.remove(identity);
                bindingCounts.merge(identity, 1, Integer::sum);
                bindings.put(item.bindingKey(), new Binding(canonical, owner));
                changed = true;
            }
            return changed ? InstallResult.INSTALLED : InstallResult.ALREADY_INSTALLED;
        }
    }

    private void evict(int count, Set<ProcessRuntimeIdentity> protectedIdentities) {
        if (count <= 0) {
            return;
        }
        Iterator<ProcessRuntimeIdentity> entries = evictable.iterator();
        while (count > 0 && entries.hasNext()) {
            ProcessRuntimeIdentity identity = entries.next();
            if (!protectedIdentities.contains(identity)) {
                entries.remove();
                runtimes.remove(identity);
                count--;
            }
        }
        if (count > 0) {
            throw capacityExceeded();
        }
    }

    private CompileFlowException capacityExceeded() {
        return new CompileFlowException(ErrorCode.CF_RUNTIME_001, "Process runtime resident capacity is exhausted")
            .withContext("cause", "CAPACITY")
            .withContext("maxResidentRuntimes", maxResidentRuntimes)
            .withContext("residentRuntimes", (long) runtimes.size())
            .withContext("retainedRuntimes", bindingCounts.size());
    }

    @Override
    public boolean retain(String bindingKey, String ownerId) {
        String key = SemanticText.requireIdentity(bindingKey, "bindingKey");
        String owner = SemanticText.requireIdentity(ownerId, "ownerId");
        synchronized (mutationLock) {
            Binding binding = bindings.get(key);
            if (binding == null) {
                return false;
            }
            binding.owners.add(owner);
            return true;
        }
    }

    @Override
    public ReleaseResult release(String bindingKey, String ownerId) {
        String key = SemanticText.requireIdentity(bindingKey, "bindingKey");
        String owner = SemanticText.requireIdentity(ownerId, "ownerId");
        synchronized (mutationLock) {
            Binding binding = bindings.get(key);
            if (binding == null || !binding.owners.contains(owner)) {
                return ReleaseResult.NOT_RETAINED;
            }
            if (binding.owners.size() > 1) {
                binding.owners.remove(owner);
                return ReleaseResult.RETAINED;
            }
            // Retire graphs before this key can be rebound to a different definition.
            beforeBindingRemoval.run();
            bindings.remove(key);
            ProcessRuntimeIdentity identity = binding.runtime.getRuntimeIdentity();
            int count = bindingCounts.get(identity);
            if (count == 1) {
                bindingCounts.remove(identity);
                runtimes.remove(identity);
            } else {
                bindingCounts.put(identity, count - 1);
            }
            return ReleaseResult.INVALIDATED;
        }
    }

    @Override
    public void invalidateAll() {
        synchronized (mutationLock) {
            bindings.clear();
            bindingCounts.clear();
            evictable.clear();
            runtimes.clear();
        }
    }

    @Override
    public long size() {
        return runtimes.size();
    }

    int bindingCount() {
        return bindings.size();
    }

    private static final class Binding {
        private final ProcessRuntimeEntry runtime;
        private final Set<String> owners = new HashSet<>();

        private Binding(ProcessRuntimeEntry runtime, String owner) {
            this.runtime = runtime;
            owners.add(owner);
        }
    }
}
