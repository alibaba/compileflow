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
package com.alibaba.compileflow.deploy.controlplane;

import com.alibaba.compileflow.common.codec.CanonicalEncoding;
import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.engine.ProcessRef;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * Snapshot of a release candidate and every exact Version reachable through its call bindings.
 * The publishing authority supplies the source-derived bindings. This check verifies their
 * transitive integrity without parsing XML, installing runtimes or executing actions.
 *
 * @author yusu
 */
public final class ReleaseGraph {
    private static final int MAX_VERSIONS = 1_024;
    private static final int MAX_CALL_SITES = 4_096;
    private static final int MAX_SOURCE_BYTES = 32 * 1_024 * 1_024;
    private static final Comparator<ProcessRef.Version> COORDINATES = Comparator
        .comparing(ProcessRef.Version::namespace)
        .thenComparing(ProcessRef.Version::code)
        .thenComparing(ProcessRef.Version::version);
    private final ProcessRef.Version root;
    private final String digest;
    private final List<ProcessArtifact> artifacts;

    private ReleaseGraph(ProcessRef.Version root, Map<ProcessRef.Version, ProcessArtifact> ordered) {
        this.root = root;
        this.artifacts = List.copyOf(ordered.values());
        MessageDigest hash = Sha256.newDigest();
        update(hash, "compileflow-release-graph-v1");
        update(hash, root);
        ordered
            .entrySet()
            .stream()
            .sorted(Map.Entry.comparingByKey(COORDINATES))
            .forEach(entry -> {
                update(hash, entry.getKey());
                update(hash, entry.getValue().getArtifactDigest());
            });
        this.digest = HexFormat.of().formatHex(hash.digest());
    }

    /**
     * Resolves up to 1,024 distinct Versions, 4,096 call sites and 32 MiB of UTF-8 source in total.
     * Each Version counts once, including the supplied root. Each call site counts separately.
     *
     * @param root the exact candidate, which need not have been published yet
     * @param resolver looks up each reachable dependency at most once by its exact coordinates
     * @return dependency-ordered release snapshot
     * @throws IllegalArgumentException for missing or mismatched artifacts, cycles or exceeded limits
     */
    public static ReleaseGraph resolve(ProcessArtifact root, Function<ProcessRef.Version, ProcessArtifact> resolver) {
        Objects.requireNonNull(root, "root");
        Objects.requireNonNull(resolver, "resolver");
        Map<ProcessRef.Version, ProcessArtifact> ordered = new LinkedHashMap<>();
        Set<ProcessRef.Version> active = new HashSet<>();
        Deque<Frame> stack = new ArrayDeque<>();
        Budget budget = new Budget();
        active.add(root.getRef());
        stack.push(budget.verify(root));
        while (!stack.isEmpty()) {
            Frame frame = stack.peek();
            if (!frame.dependencies().hasNext()) {
                ProcessArtifact completed = stack.pop().artifact();
                active.remove(completed.getRef());
                ordered.put(completed.getRef(), completed);
                continue;
            }
            ProcessRef.Version target = frame.dependencies().next();
            if (ordered.containsKey(target)) {
                continue;
            }
            if (!active.add(target)) {
                throw new IllegalArgumentException("Release graph contains a dependency cycle");
            }
            if (active.size() + ordered.size() > MAX_VERSIONS) {
                throw new IllegalArgumentException("Release graph exceeds the Version limit");
            }
            ProcessArtifact dependency = resolver.apply(target);
            if (dependency == null || !target.equals(dependency.getRef())) {
                throw new IllegalArgumentException("Missing or mismatched release dependency");
            }
            stack.push(budget.verify(dependency));
        }
        return new ReleaseGraph(root.getRef(), ordered);
    }

    /**
     * @return exact coordinates of the release candidate
     */
    public ProcessRef.Version root() {
        return root;
    }

    /**
     * SHA-256 of length-prefixed UTF-8 fields. The domain is {@code compileflow-release-graph-v1},
     * followed by the root namespace, code and version. Each reachable Version, including the root,
     * contributes its namespace, code, version and artifact digest in ascending coordinate order.
     *
     * @return lowercase hexadecimal release digest
     */
    public String digest() {
        return digest;
    }

    /**
     * @return immutable list with each dependency before all its callers and the root last
     */
    public List<ProcessArtifact> artifacts() {
        return artifacts;
    }

    private static void update(MessageDigest hash, ProcessRef.Version ref) {
        update(hash, ref.namespace());
        update(hash, ref.code());
        update(hash, ref.version());
    }

    private static void update(MessageDigest hash, String value) {
        CanonicalEncoding.updateLengthPrefixedBytes(hash, value.getBytes(StandardCharsets.UTF_8));
    }

    private record Frame(ProcessArtifact artifact, Iterator<ProcessRef.Version> dependencies) {}

    private static final class Budget {
        private int remainingSites = MAX_CALL_SITES;
        private int remainingBytes = MAX_SOURCE_BYTES;

        private Frame verify(ProcessArtifact artifact) {
            var bindings = artifact.getCallBindings();
            if (bindings.size() > remainingSites) {
                throw new IllegalArgumentException("Release graph exceeds the call site limit");
            }
            remainingSites -= bindings.size();
            String source = artifact.getDefinition().content();
            // Each UTF-16 code unit takes at least one UTF-8 byte. Reject oversized text before encoding it.
            if (source.length() > remainingBytes) {
                throw new IllegalArgumentException("Release graph exceeds the source byte limit");
            }
            remainingBytes -= source.getBytes(StandardCharsets.UTF_8).length;
            if (remainingBytes < 0) {
                throw new IllegalArgumentException("Release graph exceeds the source byte limit");
            }
            Map<String, ProcessRef.Version> targets = new HashMap<>();
            bindings.forEach((site, binding) -> targets.put(site, binding.target()));
            if (!ProcessArtifactDigest.compute(artifact.getDefinition(), targets).equals(artifact.getArtifactDigest())) {
                throw new IllegalArgumentException("Release artifact digest mismatch");
            }
            return new Frame(artifact, targets.values().stream().distinct().sorted(COORDINATES).iterator());
        }
    }
}
