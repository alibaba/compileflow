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
package com.alibaba.compileflow.engine.core.routing;

import com.alibaba.compileflow.engine.ProcessIdentifiers;
import com.alibaba.compileflow.engine.ProcessRef;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Mutable node-local state of installed process runtimes.
 *
 * @author yusu
 */
public final class InstalledVersionState {
    /*
     * Immutable copy-on-write sets keep diagnostic reads lock-free and make returned values
     * stable snapshots. Admission captures its runtime inside getIfInstalled(), sharing the
     * same update boundary as installation and release.
     */
    private final ConcurrentHashMap<Key, Set<String>> installedVersions = new ConcurrentHashMap<>();

    public boolean isEmpty() {
        return installedVersions.isEmpty();
    }

    /**
     * Captures an installed runtime before its readiness can be withdrawn.
     *
     * <p>The lookup must only acquire an immutable runtime reference. Compilation, graph binding,
     * and execution must run after this method returns.
     *
     * @param namespace process namespace
     * @param code process code
     * @param version exact process version
     * @param runtimeLookup bounded runtime lookup
     * @param <T> immutable runtime reference type
     * @return the captured reference, or null when readiness or the runtime is absent
     */
    public <T> T getIfInstalled(String namespace, String code, String version, Supplier<T> runtimeLookup) {
        return getIfInstalled(ProcessRef.version(namespace, code, version), runtimeLookup);
    }

    /**
     * Captures an immutable runtime under the same readiness boundary for a validated reference.
     */
    public <T> T getIfInstalled(ProcessRef.Version version, Supplier<T> runtimeLookup) {
        ProcessRef.Version ref = Objects.requireNonNull(version, "version");
        Supplier<T> lookup = Objects.requireNonNull(runtimeLookup, "runtimeLookup");
        AtomicReference<T> captured = new AtomicReference<>();
        installedVersions.computeIfPresent(new Key(ref), (ignored, current) -> {
            if (current.contains(ref.version())) {
                captured.set(lookup.get());
            }
            return current;
        });
        return captured.get();
    }

    public boolean contains(String namespace, String code, String version) {
        ProcessRef.Version ref = ProcessRef.version(namespace, code, version);
        Set<String> set = installedVersions.get(new Key(ref));
        return set != null && set.contains(ref.version());
    }

    public Optional<Set<String>> list(String namespace, String code) {
        Set<String> set = installedVersions.get(
                new Key(ProcessIdentifiers.requireNamespace(namespace), ProcessIdentifiers.requireCode(code)));
        return Optional.ofNullable(set);
    }

    public List<InstalledProcess> snapshot() {
        return installedVersions
            .entrySet()
            .stream()
            .map(entry -> new InstalledProcess(entry.getKey().namespace(), entry.getKey().code(), entry.getValue()))
            .sorted((left, right) -> {
                int namespaceOrder = left.namespace().compareTo(right.namespace());
                return namespaceOrder != 0 ? namespaceOrder : left.code().compareTo(right.code());
            })
            .toList();
    }

    public void markInstalled(String namespace, String code, String version) {
        markInstalledIf(namespace, code, version, () -> true);
    }

    /**
     * Publishes readiness only while the supplied runtime condition holds.
     *
     * <p>The condition shares the same update boundary as conditional withdrawal and is checked
     * even when the version is already ready. It must be bounded and must not mutate this state.
     *
     * @param namespace process namespace
     * @param code process code
     * @param version exact process version
     * @param condition condition checked before publishing readiness
     */
    public void markInstalledIf(String namespace, String code, String version, BooleanSupplier condition) {
        ProcessRef.Version ref = ProcessRef.version(namespace, code, version);
        BooleanSupplier shouldInstall = Objects.requireNonNull(condition, "condition");
        Key key = new Key(ref);
        installedVersions.compute(key, (ignored, current) -> {
            if (!shouldInstall.getAsBoolean() || current != null && current.contains(ref.version())) {
                return current;
            }
            Set<String> updated = current == null ? new LinkedHashSet<>() : new LinkedHashSet<>(current);
            updated.add(ref.version());
            return Set.copyOf(updated);
        });
    }

    public boolean markUninstalled(String namespace, String code, String version) {
        return markUninstalledIf(namespace, code, version, () -> true);
    }

    /**
     * Withdraws readiness only while the supplied condition still holds.
     *
     * <p>The condition and removal share the same update boundary as {@link #markInstalled(String,
     * String, String)}. The condition runs even when readiness is absent, allowing a runtime release
     * to participate in that boundary. It must be bounded and must not mutate this installation state.
     *
     * @param namespace process namespace
     * @param code process code
     * @param version exact process version
     * @param condition runtime operation whose result determines whether to withdraw readiness
     * @return whether readiness was withdrawn
     */
    public boolean markUninstalledIf(String namespace, String code, String version, BooleanSupplier condition) {
        ProcessRef.Version ref = ProcessRef.version(namespace, code, version);
        BooleanSupplier shouldRemove = Objects.requireNonNull(condition, "condition");
        boolean[] removed = {false};
        installedVersions.compute(new Key(ref), (ignored, current) -> {
            if (!shouldRemove.getAsBoolean() || current == null || !current.contains(ref.version())) {
                return current;
            }
            removed[0] = true;
            if (current.size() == 1) {
                return null;
            }
            Set<String> updated = new LinkedHashSet<>(current);
            updated.remove(ref.version());
            return Set.copyOf(updated);
        });
        return removed[0];
    }

    private record Key(String namespace, String code) {
        private Key(ProcessRef.Version version) {
            this(version.namespace(), version.code());
        }
    }

    /**
     * Typed immutable diagnostic view of locally installed versions for one process.
     *
     * @param namespace process namespace
     * @param code      process code
     * @param versions  sorted immutable version set
     */
    public record InstalledProcess(String namespace, String code, Set<String> versions) {
        /**
         * Validates identity and freezes the version set.
         *
         * @param namespace process namespace
         * @param code      process code
         * @param versions  installed versions
         */
        public InstalledProcess {
            namespace = ProcessIdentifiers.requireNamespace(namespace);
            code = ProcessIdentifiers.requireCode(code);
            versions = Collections.unmodifiableSet(new TreeSet<>(Objects.requireNonNull(versions, "versions")));
        }
    }
}
