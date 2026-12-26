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
package com.alibaba.compileflow.engine.preflight;

import com.alibaba.compileflow.engine.ProcessIdentifiers;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import java.util.List;
import java.util.Objects;

/**
 * Immutable description of the definitions and static call sites checked by one successful preflight.
 *
 * <p>Every declared call site appears once per distinct caller, including conditional calls and
 * multiple calls to the same target. A shared subtree appears once. Compare sites by caller and
 * node ID, independently of list order. The snapshot contains no source text, resource locations
 * or runtime handles. A later execution resolves its own dependencies.</p>
 *
 * @param root local definition submitted to preflight
 * @param calls resolved call sites, empty when the root declares no calls
 * @author yusu
 */
public record ProcessPreflightGraph(Definition root, List<Call> calls) {
    /**
     * Takes a snapshot of the call sites resolved for the root definition.
     *
     * @param root definition submitted to preflight
     * @param calls resolved call sites to copy
     */
    public ProcessPreflightGraph(Definition root, List<Call> calls) {
        this.root = Objects.requireNonNull(root, "root");
        this.calls = List.copyOf(calls);
    }

    /**
     * Identity of one checked definition. Classpath resources with identical code, format and
     * bytes share an identity. Exact Versions remain distinct even when their bytes match.
     *
     * @param code process code
     * @param modelType process format
     * @param sourceDigest lowercase SHA-256 of the exact UTF-8 source bytes alone, without
     *                     the format, code or call bindings
     * @param version exact installed Version, or {@code null} for the root and classpath targets
     */
    public record Definition(String code, ProcessModelType modelType, String sourceDigest, ProcessRef.Version version) {
        public Definition {
            code = ProcessIdentifiers.requireCode(code);
            Objects.requireNonNull(modelType, "modelType");
            sourceDigest = ProcessIdentifiers.requireSha256(sourceDigest, "sourceDigest");
            if (version != null && !code.equals(version.code())) {
                throw new IllegalArgumentException("version must identify the same process code");
            }
        }
    }

    /**
     * One call site in the static dependency graph.
     *
     * @param caller definition declaring the call
     * @param nodeId call node identifier within the caller
     * @param target definition resolved for this call
     */
    public record Call(Definition caller, String nodeId, Definition target) {
        public Call {
            Objects.requireNonNull(caller, "caller");
            nodeId = ProcessIdentifiers.requireNodeId(nodeId);
            Objects.requireNonNull(target, "target");
        }
    }
}
