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

import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionRecord;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionStore;
import com.alibaba.compileflow.engine.ProcessRef;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Resolves the host's decision and retains the exact records it covered for projection.
 *
 * @author yusu
 */
final class ReleaseAdmission {
    private ReleaseAdmission() {
    }

    static List<ProcessVersionRecord> check(ProcessVersionStore store, ProcessVersionRecord root, ReleasePolicy policy) {
        Map<ProcessRef.Version, ProcessVersionRecord> records = new HashMap<>();
        records.put(root.getRef(), root);
        ReleaseGraph graph;
        try {
            graph = ReleaseGraph.resolve(root.toArtifact(), target -> {
                if (Thread.currentThread().isInterrupted()) {
                    throw DeploymentException.fromRef(DeploymentErrorCode.INTERNAL_ERROR,
                            "Release graph resolution interrupted", target);
                }
                ProcessVersionRecord dependency =
                        DeploymentStoreResults
                    .version(store, target)
                    .orElseThrow(() -> missingDependency(root, target));
                records.put(target, dependency);
                return dependency.toArtifact();
            });
        } catch (IllegalArgumentException failure) {
            throw DeploymentException.fromRef(DeploymentErrorCode.INVALID_ARGUMENT, "Invalid release graph",
                    root.getRef(), failure);
        }
        boolean allowed;
        try {
            allowed = policy.allows(graph);
        } catch (RuntimeException failure) {
            // A host failure cannot supply authoritative commit knowledge or source locations.
            throw DeploymentException.fromRef(DeploymentErrorCode.INTERNAL_ERROR, "Release policy evaluation failed",
                    root.getRef(), failure);
        }
        if (!allowed) {
            throw DeploymentException.fromRef(DeploymentErrorCode.INVALID_ARGUMENT,
                    "Release policy rejected the candidate", root.getRef());
        }
        return graph
            .artifacts()
            .stream()
            .map(artifact -> records.get(artifact.getRef()))
            .toList();
    }

    private static DeploymentException missingDependency(ProcessVersionRecord root, ProcessRef.Version target) {
        DeploymentException failure = DeploymentException.fromRef(DeploymentErrorCode.DEPENDENCY_NOT_FOUND,
                "Published called-Process version does not exist: " + target, root.getRef());
        // Only direct sites identify an element of the submitted definition.
        return root
            .getCallBindings()
            .stream()
            .filter(binding -> binding.target().equals(target))
            .findFirst()
            .map(binding -> failure.withCallSite(binding.callSiteId(), target))
            .orElse(failure);
    }
}
