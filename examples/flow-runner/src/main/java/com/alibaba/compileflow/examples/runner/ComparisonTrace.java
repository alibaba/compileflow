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
package com.alibaba.compileflow.examples.runner;

import com.alibaba.compileflow.common.extension.Extension;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import com.alibaba.compileflow.common.extension.ExtensionResources;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightGraph.Call;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightGraph.Definition;
import com.alibaba.compileflow.engine.spi.event.ProcessEvent;
import com.alibaba.compileflow.engine.spi.event.ProcessEvent.ExecutionCompleted;
import com.alibaba.compileflow.engine.spi.event.ProcessEvent.ExecutionStarted;
import com.alibaba.compileflow.engine.spi.event.ProcessEventListener;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

/**
 * Correlates synchronous invocation events with one side's preflight graph. The event API
 * identifies the two definitions, but has no call-site ID. A visited edge with two possible
 * sites makes the whole observation unknown. Missing evidence can never prove a skipped call.
 */
final class ComparisonTrace {
    // Bound per-case memory even for workflows that repeatedly invoke the same process.
    private static final int MAX_INVOCATIONS = 65_536;
    private final Map<String, ExecutionStarted> pending = new HashMap<>();
    private final Map<String, ExecutionCompleted> completed = new HashMap<>();
    private boolean recording;

    // Expose the runner's listener only to compare engines. Keep the classpath and supplied
    // resource roots in their original order, including any other service declarations.
    static URLClassLoader loader(URL[] roots) {
        return new URLClassLoader(roots, ComparisonTrace.class.getClassLoader()) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                var inherited = super.getResources(name);
                if (!name.equals("META-INF/services/" + Extension.class.getName())) {
                    return inherited;
                }
                var declarations = Collections.list(inherited);
                declarations.add(Objects.requireNonNull(ComparisonTrace.class.getResource("compare.extensions")));
                return Collections.enumeration(declarations);
            }
        };
    }

    @ExtensionRealization
    public static final class Listener implements ProcessEventListener {
        private ComparisonTrace trace;

        @Override
        public void initialize(ExtensionResources resources) {
            trace = resources.require(ComparisonTrace.class);
        }

        @Override
        public void onEvent(ProcessEvent event) {
            trace.record(event);
        }
    }

    record Edge(Definition caller, Definition target) {}

    record Index(Definition root, Map<Edge, Integer> sites) {
        Index {
            sites = Map.copyOf(sites);
        }

        static void add(Map<Edge, Integer> sites, Call call, int index) {
            if (call != null) {
                sites.merge(new Edge(call.caller(), call.target()), index, (first, second) -> -1);
            }
        }
    }

    synchronized void begin() {
        pending.clear();
        completed.clear();
        recording = true;
    }

    synchronized void record(ProcessEvent event) {
        if (!recording) {
            return;
        }
        if (event instanceof ExecutionStarted start) {
            recording = pending.size() + completed.size() < MAX_INVOCATIONS
                    && !completed.containsKey(start.invocationId())
                    && pending.putIfAbsent(start.invocationId(), start) == null;
        } else if (event instanceof ExecutionCompleted end) {
            var execution = end.execution();
            var start = pending.remove(execution.getInvocationId());
            recording = start != null && start.processCode().equals(execution.getProcessCode())
                    && start.namespace().equals(execution.getNamespace()) && execution.getReachedTrigger().isEmpty()
                    && end.attribution().modelType() != null && end.attribution().sourceDigest() != null;
            if (recording) {
                completed.put(execution.getInvocationId(), end);
            }
        } else {
            recording = false;
        }
    }

    synchronized List<Integer> finish(Index index, String rootInvocation) {
        try {
            if (!recording || rootInvocation == null || !pending.isEmpty()) {
                return null;
            }
            var root = completed.get(rootInvocation);
            if (root == null || root.attribution().callDepth() != 0 || !index.root().equals(identity(root))) {
                return null;
            }
            var visited = new TreeSet<Integer>();
            for (var child : completed.values()) {
                if (child == root) {
                    continue;
                }
                var parent = completed.get(child.attribution().parentInvocationId());
                if (parent == null || child.attribution().callDepth() != parent.attribution().callDepth() + 1
                        || !parent.execution().getNamespace().equals(child.execution().getNamespace())) {
                    return null;
                }
                var site = index.sites().get(new Edge(identity(parent), identity(child)));
                if (site == null || site < 0) {
                    return null;
                }
                visited.add(site);
            }
            return List.copyOf(visited);
        } finally {
            recording = false;
            pending.clear();
            completed.clear();
        }
    }

    private static Definition identity(ExecutionCompleted event) {
        var execution = event.execution();
        return new Definition(execution.getProcessCode(), event.attribution().modelType(),
                event.attribution().sourceDigest(), execution.getProcessVersion());
    }
}
