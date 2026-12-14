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
package com.alibaba.compileflow.engine.core.runtime.call;

import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeEntry;
import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallGraph.CallSite;
import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallGraph.ProcessNode;
import com.alibaba.compileflow.engine.core.runtime.failure.ProcessCallDepthException;
import com.alibaba.compileflow.engine.core.semantic.ProcessCallContract;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessCallPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessCallTarget;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightGraph;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightGraph.Call;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightGraph.Definition;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;

/**
 * Resolves static calls for execution, deployment and non-installing preflight. A traversal belongs
 * to one request. Only the engine owns the cache of graphs rooted at an installed Version.
 *
 * @author yusu
 */
public final class ProcessCallGraphResolver {
    private final ProcessCallGraphPreparer.Limits limits;
    private final Function<ProcessRef.Version, ProcessRuntimeEntry> installed;

    public ProcessCallGraphResolver(ProcessCallGraphPreparer.Limits limits,
            Function<ProcessRef.Version, ProcessRuntimeEntry> installed) {
        this.limits = Objects.requireNonNull(limits, "limits");
        this.installed = Objects.requireNonNull(installed, "installed");
    }

    public ProcessCallGraph resolve(String namespace, ProcessRef.Version version, ProcessRuntimeEntry entry,
            Function<ProcessDefinition.Classpath, ProcessRuntimeEntry> load) {
        ProcessNode root = processNode(namespace, version, entry);
        Traversal traversal = new Traversal(load, null);
        traversal.visit(root, true);
        return new ProcessCallGraph(root, traversal.calls);
    }

    /**
     * Checks the graph once and detaches the public snapshot from the prepared runtimes.
     *
     * @param entry prepared local root
     * @param prepare request-scoped classpath target preparation
     * @param checkRunning cancellation checkpoint
     * @return complete snapshot of the checked call sites
     */
    public ProcessPreflightGraph preflight(ProcessRuntimeEntry entry,
            Function<ProcessDefinition.Classpath, ProcessRuntimeEntry> prepare, Runnable checkRunning) {
        ProcessNode root = processNode(ProcessRef.DEFAULT_NAMESPACE, null, entry);
        Traversal traversal = new Traversal(prepare, Objects.requireNonNull(checkRunning, "checkRunning"));
        traversal.visit(root, true);
        // Sites enter the ordered map before descent, so each caller is already known here.
        // Project those same bindings without resolving a resource or consulting installed Versions again.
        Definition source = definition(root);
        Map<String, Definition> definitions = new HashMap<>();
        definitions.put(root.id(), source);
        List<Call> calls = new ArrayList<>(traversal.calls.size());
        traversal.calls.forEach((site, target) -> {
            checkRunning.run();
            Definition selected = definitions.computeIfAbsent(target.id(), ignored -> definition(target));
            var identity = target.runtimeEntry().getRuntimeIdentity();
            if (selected.modelType() != identity.getModelType()
                    || !selected.sourceDigest().equals(identity.getSourceDigest())) {
                throw new CompileFlowException(ErrorCode.CF_EXEC_014,
                        "Process call target changed during preflight: " + target.code());
            }
            calls.add(new Call(definitions.get(site.callerId()), site.callSiteId(), selected));
        });
        return new ProcessPreflightGraph(source, calls);
    }

    private static Definition definition(ProcessNode node) {
        var identity = node.runtimeEntry().getRuntimeIdentity();
        return new Definition(node.code(), identity.getModelType(), identity.getSourceDigest(), node.version());
    }

    private static ProcessNode processNode(String namespace, ProcessRef.Version version, ProcessRuntimeEntry entry) {
        String code = entry.getRuntimeIdentity().getCode();
        String id = version == null
                ? "source:" + code + '@' + entry.getRuntimeIdentity().getSourceDigest()
                : "version:" + version.namespace() + '/' + version.code() + '@' + version.version();
        return new ProcessNode(id, namespace, code, version, entry);
    }

    private final class Traversal {
        private final Function<ProcessDefinition.Classpath, ProcessRuntimeEntry> classpath;
        private final Runnable preflightCheckpoint;
        private final Map<CallSite, ProcessNode> calls = new LinkedHashMap<>();
        private final Map<String, String> visiting = new LinkedHashMap<>();
        private final Map<String, List<String>> longestPaths = new HashMap<>();

        private Traversal(Function<ProcessDefinition.Classpath, ProcessRuntimeEntry> classpath, Runnable checkpoint) {
            this.classpath = classpath;
            this.preflightCheckpoint = checkpoint;
        }

        // A shared subtree may be reached later through a longer prefix. Recheck its longest
        // suffix against that prefix, without expanding its calls a second time.
        private List<String> visit(ProcessNode caller, boolean root) {
            List<String> known = longestPaths.get(caller.id());
            if (known != null) {
                checkDepth(known);
                return known;
            }
            if (visiting.containsKey(caller.id())) {
                throw new CompileFlowException(ErrorCode.CF_EXEC_014,
                        "Process call graph contains a cycle at " + caller.id());
            }
            checkDepth(List.of(caller.code()));
            visiting.put(caller.id(), caller.code());
            List<String> longest = List.of();
            for (ProcessSemanticPlan.NodePlan node : caller
                .runtimeEntry()
                .getRuntime()
                .getSemanticPlan()
                .getNodes()
                .values()) {
                if (!(node.operation() instanceof ProcessCallPlan call)) {
                    continue;
                }
                if (preflightCheckpoint != null) {
                    preflightCheckpoint.run();
                }
                try {
                    List<String> suffix = visitTarget(caller, node.id(), call);
                    if (suffix.size() > longest.size()) {
                        longest = suffix;
                    }
                } catch (CompileFlowException failure) {
                    if (!root || preflightCheckpoint == null) {
                        throw failure;
                    }
                    // Capture the active path once. Only the first call belongs to the submitted
                    // definition. Do not mutate an exception shared with concurrent loads.
                    String path = String.join(" -> ", visiting.values());
                    var diagnostic = new CompileFlowException(failure.getErrorCode(),
                            "Process call " + node.id() + " to " + call.code() + " (path " + path + "): " + failure.getMessage(),
                            failure)
                        .withContext("nodeId", node.id());
                    if (visiting.size() == 1 && failure.getErrorCode() == ErrorCode.CF_EXEC_014
                            && failure.getCause() instanceof ProcessSemanticPlan.InvalidBinding binding) {
                        diagnostic.withContext("fieldPath", binding.fieldPath());
                    }
                    throw diagnostic;
                }
            }
            visiting.remove(caller.id());
            List<String> path = new ArrayList<>(longest.size() + 1);
            path.add(caller.code());
            path.addAll(longest);
            longestPaths.put(caller.id(), path);
            return path;
        }

        private void checkDepth(List<String> suffix) {
            if (visiting.size() + suffix.size() > limits.maxCallDepth()) {
                List<String> path = new ArrayList<>(visiting.values());
                path.addAll(suffix.subList(0, limits.maxCallDepth() + 1 - path.size()));
                throw new ProcessCallDepthException(path, limits.maxCallDepth());
            }
        }

        private List<String> visitTarget(ProcessNode caller, String nodeId, ProcessCallPlan call) {
            if (calls.size() >= limits.maxCallSites()) {
                throw new CompileFlowException(ErrorCode.CF_EXEC_014,
                        "Process call graph exceeds the maximum of " + limits.maxCallSites() + " call sites");
            }
            ProcessNode target = resolveTarget(caller, nodeId, call);
            validateResolvedCall(caller, call, nodeId, target.runtimeEntry());
            CallSite site = new CallSite(caller.id(), nodeId);
            if (calls.putIfAbsent(site, target) != null) {
                throw new IllegalStateException("Duplicate Process call site: " + site);
            }
            // Execution checks this in the runtime graph constructor. Preflight only builds a detached snapshot.
            if (preflightCheckpoint != null && !longestPaths.containsKey(target.id())) {
                ProcessCallGraph.validateSynchronousTarget(site, target);
            }
            return visit(target, false);
        }

        private ProcessNode resolveTarget(ProcessNode caller, String nodeId, ProcessCallPlan call) {
            if (call.target() instanceof ProcessCallTarget.Classpath resource) {
                if (caller.version() != null) {
                    throw new CompileFlowException(ErrorCode.CF_EXEC_014,
                            "An exact Process Version may contain only versioned Process calls: caller=" + caller.code()
                            + ", target=" + call.code());
                }
                var definition = ProcessDefinition.classpath(caller
                            .runtimeEntry()
                            .getRuntimeIdentity()
                            .getModelType(), call.code(), resource.resourcePath());
                return processNode(caller.namespace(), null, classpath.apply(definition));
            }
            if (call.target() instanceof ProcessCallTarget.Version version) {
                ProcessRef.Version target = ProcessRef.version(caller.namespace(), call.code(), version.version());
                ProcessRuntimeEntry entry = installed.apply(target);
                if (entry == null) {
                    throw new CompileFlowException(ErrorCode.CF_EXEC_012,
                            "Versioned Process call target is not ready: caller=" + caller.id() + ", callSiteId="
                            + nodeId + ", target=" + target.namespace() + '/' + target.code() + '@' + target.version());
                }
                return processNode(target.namespace(), target, entry);
            }
            throw new IllegalStateException("Unsupported Process call target: " + call.target().getClass().getName());
        }
    }

    private static void validateResolvedCall(ProcessNode caller, ProcessCallPlan call, String callSiteId,
            ProcessRuntimeEntry entry) {
        try {
            ProcessCallContract.validate(callSiteId, call, entry.getRuntime().getSemanticPlan(),
                    entry.getRuntimeIdentity().getClassLoader());
            ProcessCallContract.validateInputs(callSiteId, call,
                    caller.runtimeEntry().getCallInputTypes().at(callSiteId), entry.getRuntime().getSemanticPlan(),
                    entry.getRuntimeIdentity().getClassLoader());
        } catch (IllegalArgumentException failure) {
            throw new CompileFlowException(ErrorCode.CF_EXEC_014, failure.getMessage(), failure);
        }
    }
}
