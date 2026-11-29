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
package com.alibaba.compileflow.durable.api;

import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessIdentifiers;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import java.util.Objects;

/**
 * Read-only preparation against the current application's Durable runtime capabilities.
 *
 * <p>Preparation loads and compiles the complete static dependency graph using the same rules as
 * Run admission. It neither registers definitions nor creates Runs, invokes actions, or warms the
 * recovery cache. Success describes this definition and this application's classpath at this time;
 * it does not reserve capacity, prove action replayability, or guarantee remote worker readiness.
 * Version sources and script compilers must themselves be bounded and free of business effects.</p>
 *
 * <p>A {@link Preparation} summarizes a successful check of the complete dependency graph.
 * Failures are reported by exception; no partial success summary is returned.</p>
 *
 * <p>Obtain this stable, borrowed view from {@link DurableProcessEngine#tooling()}. Its operations
 * share the owning engine's admission and close boundary.</p>
 *
 * @author yusu
 */
public interface DurableProcessTooling {
    /**
     * Prepares an explicit source and all of its exact or classpath dependencies.
     *
     * @param definition the root definition
     * @return successful preparation summary for the complete dependency graph
     */
    Preparation prepare(ProcessDefinition definition);

    /**
     * Prepares an immutable published version and all of its exact dependencies.
     *
     * @param version the exact root version
     * @return successful preparation summary for the complete dependency graph
     */
    Preparation prepare(ProcessRef.Version version);

    /**
     * Successful preparation summary for a root definition and its complete static dependency graph.
     *
     * @param code root process code
     * @param modelType root source format
     * @param definitionDigest canonical root definition digest
     * @param definitionCount number of distinct definitions, including the root
     */
    record Preparation(String code, ProcessModelType modelType, String definitionDigest, int definitionCount) {
        public Preparation {
            code = ProcessIdentifiers.requireCode(code);
            modelType = Objects.requireNonNull(modelType, "modelType");
            definitionDigest = ProcessIdentifiers.requireSha256(definitionDigest, "definitionDigest");
            if (definitionCount < 1) {
                throw new IllegalArgumentException("definitionCount must be positive");
            }
        }
    }
}
