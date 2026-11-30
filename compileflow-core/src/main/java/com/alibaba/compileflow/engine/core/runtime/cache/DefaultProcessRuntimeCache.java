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
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.RemovalNotification;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Default concurrent cache of engine-local process runtimes.
 *
 * @author yusu
 */
public class DefaultProcessRuntimeCache implements ProcessRuntimeCache {
    private final Object mutationLock = new Object();
    private final int maxResidentRuntimes;
    private final Cache<ProcessRuntimeIdentity, ProcessRuntimeEntry> runtimes;
    private final Map<String, ProcessRuntimeIdentity> activeBindings = new ConcurrentHashMap<>();
    private final Map<ProcessRuntimeIdentity, Set<String>> runtimeBindings = new HashMap<>();
    private final Map<Retention, ProcessRuntimeIdentity> retainedBindings = new HashMap<>();
    private final Map<String, Set<Retention>> bindingRetainers = new HashMap<>();
    private final Map<ProcessRuntimeIdentity, ProcessRuntimeEntry> retainedRuntimes = new ConcurrentHashMap<>();
    private final Map<ProcessRuntimeIdentity, Set<Retention>> runtimeRetainers = new HashMap<>();

    public DefaultProcessRuntimeCache(int maxResidentRuntimes) {
        if (maxResidentRuntimes <= 0) {
            throw new IllegalArgumentException("maxResidentRuntimes must be positive");
        }
        this.maxResidentRuntimes = maxResidentRuntimes;
        this.runtimes = CacheBuilder
            .newBuilder()
            .maximumSize(maxResidentRuntimes)
            .removalListener(this::onRuntimeRemoved)
            .build();
    }

    @Override
    public ProcessRuntimeEntry getIfPresent(String bindingKey) {
        Objects.requireNonNull(bindingKey, "bindingKey");
        ProcessRuntimeIdentity runtimeIdentity = activeBindings.get(bindingKey);
        if (runtimeIdentity == null) {
            return null;
        }
        ProcessRuntimeEntry runtime = getRuntime(runtimeIdentity);
        if (runtime == null) {
            synchronized (mutationLock) {
                if (getRuntime(runtimeIdentity) == null) {
                    removeRuntimeMappings(runtimeIdentity);
                }
            }
        }
        return runtime;
    }

    @Override
    public ProcessRuntimeEntry getIfPresent(ProcessRuntimeIdentity runtimeIdentity) {
        return getRuntime(Objects.requireNonNull(runtimeIdentity, "runtimeIdentity"));
    }

    @Override
    public ProcessRuntimeEntry cacheExact(ProcessRuntimeEntry runtime) {
        ProcessRuntimeEntry candidate = Objects.requireNonNull(runtime, "runtime");
        ProcessRuntimeIdentity candidateIdentity = candidate.getRuntimeIdentity();
        synchronized (mutationLock) {
            ProcessRuntimeEntry current = getRuntime(candidateIdentity);
            if (current != null) {
                return current;
            }
            ensureCapacityFor(Set.of(candidateIdentity));
            runtimes.put(candidateIdentity, candidate);
            return candidate;
        }
    }

    @Override
    public boolean conflictsWithImmutableBinding(String bindingKey, ProcessRuntimeIdentity runtimeIdentity) {
        Objects.requireNonNull(bindingKey, "bindingKey");
        Objects.requireNonNull(runtimeIdentity, "runtimeIdentity");
        synchronized (mutationLock) {
            ProcessRuntimeIdentity currentIdentity = activeRuntimeIdentity(bindingKey);
            return currentIdentity != null && !currentIdentity.equals(runtimeIdentity);
        }
    }

    @Override
    public InstallResult installAndRetainBatch(List<Installation> installations, String ownerId) {
        List<Installation> requested = List.copyOf(Objects.requireNonNull(installations, "installations"));
        String owner = SemanticText.requireIdentity(ownerId, "ownerId");
        if (requested.isEmpty()) {
            return InstallResult.ALREADY_INSTALLED;
        }
        synchronized (mutationLock) {
            Set<String> bindingKeys = new HashSet<>();
            List<ValidatedInstallation> validated = new ArrayList<>(requested.size());
            boolean changed = false;
            for (Installation installation : requested) {
                if (!bindingKeys.add(installation.bindingKey())) {
                    throw new IllegalArgumentException("Duplicate batch bindingKey: " + installation.bindingKey());
                }
                ProcessRuntimeIdentity currentIdentity = activeRuntimeIdentity(installation.bindingKey());
                ProcessRuntimeIdentity candidateIdentity = installation.runtime().getRuntimeIdentity();
                if (currentIdentity != null && !currentIdentity.equals(candidateIdentity)) {
                    return InstallResult.VERSION_CONFLICT;
                }
                validated.add(new ValidatedInstallation(installation, currentIdentity));
                changed |= currentIdentity == null;
            }
            ensureRetainedBatchCapacity(validated);

            for (ValidatedInstallation item : validated) {
                Installation installation = item.installation();
                ProcessRuntimeEntry candidate = installation.runtime();
                ProcessRuntimeIdentity candidateIdentity = candidate.getRuntimeIdentity();
                ProcessRuntimeIdentity currentIdentity = item.currentIdentity();
                if (currentIdentity == null && activeBindings.containsKey(installation.bindingKey())) {
                    ProcessRuntimeIdentity staleIdentity = activeBindings.get(installation.bindingKey());
                    removeRuntimeMappings(staleIdentity);
                }
                ProcessRuntimeEntry canonical = getRuntime(candidateIdentity);
                if (canonical == null) {
                    canonical = candidate;
                    runtimes.put(candidateIdentity, canonical);
                }
                activeBindings.put(installation.bindingKey(), candidateIdentity);
                addRuntimeBinding(installation.bindingKey(), candidateIdentity);
                retain(installation.bindingKey(), owner);
            }
            return changed ? InstallResult.INSTALLED : InstallResult.ALREADY_INSTALLED;
        }
    }

    @Override
    public boolean retain(String bindingKey, String ownerId) {
        Retention retention = new Retention(bindingKey, ownerId);
        synchronized (mutationLock) {
            ProcessRuntimeIdentity runtimeIdentity = activeBindings.get(bindingKey);
            ProcessRuntimeEntry runtime = runtimeIdentity == null ? null : getRuntime(runtimeIdentity);
            if (runtime == null) {
                return false;
            }

            if (retainedBindings.putIfAbsent(retention, runtimeIdentity) != null) {
                return true;
            }
            retainedRuntimes.put(runtimeIdentity, runtime);
            bindingRetainers
                .computeIfAbsent(bindingKey, ignored -> new HashSet<>())
                .add(retention);
            runtimeRetainers
                .computeIfAbsent(runtimeIdentity, ignored -> new HashSet<>())
                .add(retention);
            return true;
        }
    }

    private ProcessRuntimeIdentity activeRuntimeIdentity(String bindingKey) {
        ProcessRuntimeIdentity runtimeIdentity = activeBindings.get(bindingKey);
        return runtimeIdentity != null && getRuntime(runtimeIdentity) != null ? runtimeIdentity : null;
    }

    private void ensureRetainedBatchCapacity(List<ValidatedInstallation> installations) {
        Set<ProcessRuntimeIdentity> candidates = installations
            .stream()
            .map(item -> item.installation().runtime().getRuntimeIdentity())
            .collect(Collectors.toSet());
        long newlyRetained = candidates
            .stream()
            .filter(candidate -> !retainedRuntimes.containsKey(candidate))
            .count();
        if (retainedRuntimes.size() + newlyRetained > maxResidentRuntimes) {
            throw capacityExceeded();
        }
        ensureCapacityFor(candidates);
    }

    private void ensureCapacityFor(Set<ProcessRuntimeIdentity> candidates) {
        long missing = candidates
            .stream()
            .filter(candidate -> getRuntime(candidate) == null)
            .count();
        long capacity = maxResidentRuntimes;
        while (residentRuntimeCount() + missing > capacity) {
            ProcessRuntimeIdentity evictable = runtimes
                .asMap()
                .keySet()
                .stream()
                .filter(runtime -> !retainedRuntimes.containsKey(runtime))
                .filter(runtime -> !candidates.contains(runtime))
                .findFirst()
                .orElseThrow(this::capacityExceeded);
            runtimes.invalidate(evictable);
            runtimes.cleanUp();
        }
    }

    private long residentRuntimeCount() {
        Set<ProcessRuntimeIdentity> identities = new HashSet<>(runtimes.asMap().keySet());
        identities.addAll(retainedRuntimes.keySet());
        return identities.size();
    }

    private CompileFlowException capacityExceeded() {
        return new CompileFlowException(ErrorCode.CF_RUNTIME_001, "Process runtime resident capacity is exhausted")
            .withContext("cause", "CAPACITY")
            .withContext("maxResidentRuntimes", maxResidentRuntimes)
            .withContext("residentRuntimes", residentRuntimeCount())
            .withContext("retainedRuntimes", retainedRuntimes.size());
    }

    @Override
    public ReleaseResult release(String bindingKey, String ownerId) {
        Retention retention = new Retention(bindingKey, ownerId);
        synchronized (mutationLock) {
            ProcessRuntimeIdentity retained = retainedBindings.remove(retention);
            if (retained == null) {
                return ReleaseResult.NOT_RETAINED;
            }
            removeRetainer(retention, retained);
            if (bindingRetainers.containsKey(bindingKey)) {
                return ReleaseResult.RETAINED;
            }
            invalidateBinding(bindingKey);
            return ReleaseResult.INVALIDATED;
        }
    }

    @Override
    public void invalidateAll() {
        synchronized (mutationLock) {
            activeBindings.clear();
            runtimeBindings.clear();
            retainedBindings.clear();
            bindingRetainers.clear();
            retainedRuntimes.clear();
            runtimeRetainers.clear();
            runtimes.invalidateAll();
        }
    }

    @Override
    public long size() {
        synchronized (mutationLock) {
            return residentRuntimeCount();
        }
    }

    private void addRuntimeBinding(String bindingKey, ProcessRuntimeIdentity runtimeIdentity) {
        runtimeBindings
            .computeIfAbsent(runtimeIdentity, ignored -> new HashSet<>())
            .add(bindingKey);
    }

    private void onRuntimeRemoved(RemovalNotification<ProcessRuntimeIdentity, ProcessRuntimeEntry> notification) {
        ProcessRuntimeIdentity runtimeIdentity = notification.getKey();
        if (runtimeIdentity == null) {
            return;
        }
        synchronized (mutationLock) {
            if (retainedRuntimes.containsKey(runtimeIdentity)) {
                return;
            }
            removeRuntimeMappings(runtimeIdentity);
        }
    }

    private ProcessRuntimeEntry getRuntime(ProcessRuntimeIdentity runtimeIdentity) {
        ProcessRuntimeEntry retained = retainedRuntimes.get(runtimeIdentity);
        return retained == null ? runtimes.getIfPresent(runtimeIdentity) : retained;
    }

    private void invalidateBinding(String bindingKey) {
        ProcessRuntimeIdentity runtimeIdentity = activeBindings.remove(bindingKey);
        if (runtimeIdentity == null) {
            return;
        }
        Set<String> owners = runtimeBindings.get(runtimeIdentity);
        if (owners == null) {
            return;
        }
        owners.remove(bindingKey);
        if (owners.isEmpty()) {
            runtimeBindings.remove(runtimeIdentity);
            runtimes.invalidate(runtimeIdentity);
        }
    }

    private void removeRetainer(Retention retention, ProcessRuntimeIdentity runtimeIdentity) {
        Set<Retention> bindingOwners = bindingRetainers.get(retention.bindingKey());
        if (bindingOwners != null) {
            bindingOwners.remove(retention);
            if (bindingOwners.isEmpty()) {
                bindingRetainers.remove(retention.bindingKey());
            }
        }
        Set<Retention> retainers = runtimeRetainers.get(runtimeIdentity);
        if (retainers == null) {
            return;
        }
        retainers.remove(retention);
        if (!retainers.isEmpty()) {
            return;
        }
        runtimeRetainers.remove(runtimeIdentity);
        retainedRuntimes.remove(runtimeIdentity);
        if (runtimes.getIfPresent(runtimeIdentity) == null) {
            removeRuntimeMappings(runtimeIdentity);
        }
    }

    private void removeRuntimeMappings(ProcessRuntimeIdentity runtimeIdentity) {
        Set<String> bindings = runtimeBindings.remove(runtimeIdentity);
        if (bindings == null) {
            return;
        }
        for (String bindingKey : bindings) {
            activeBindings.computeIfPresent(bindingKey, (key, activeIdentity) -> activeIdentity.equals(runtimeIdentity)
                    ? null
                    : activeIdentity);
        }
    }

    int bindingCount() {
        synchronized (mutationLock) {
            return activeBindings.size();
        }
    }

    private record Retention(String bindingKey, String ownerId) {
        private Retention {
            bindingKey = SemanticText.requireIdentity(bindingKey, "bindingKey");
            ownerId = SemanticText.requireIdentity(ownerId, "ownerId");
        }
    }

    private record ValidatedInstallation(Installation installation, ProcessRuntimeIdentity currentIdentity) {}
}
