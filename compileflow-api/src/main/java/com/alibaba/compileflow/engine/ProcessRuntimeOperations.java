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
package com.alibaba.compileflow.engine;

/**
 * Borrowed management view for runtime preparation and exact-version bindings in one engine.
 *
 * <p>Loading is a node-local runtime acquisition and cache operation. It is not a control-plane publish,
 * rollout, or alias-routing operation.
 *
 * <p>Obtain this view from {@link ProcessEngine#runtime()}. The engine owns its resources and
 * rejects new operations through the view once shutdown begins. The view has no independent lifecycle.
 *
 * @author yusu
 * @see ProcessEngine
 */
public interface ProcessRuntimeOperations {
    /**
     * Warms exact runtimes without creating a code or version binding.
     *
     * <p>Warmed runtimes remain subject to cache capacity and eviction; successful return does not
     * guarantee that every supplied definition remains resident. This operation does not acquire
     * ownership or invoke process actions.
     *
     * @param definitions explicit process definitions
     */
    void warmUp(ProcessDefinition... definitions);

    /**
     * Loads exact definition content under its immutable version and retains this view's local binding.
     *
     * <p>Repeated calls for the same reference and content are idempotent for this view's ownership;
     * they do not create per-call leases requiring matching unload calls. This loads the supplied
     * definition, without installing or validating its complete transitive Process-call graph.
     * Referenced child versions must be made available separately.
     *
     * <p>The caller must preserve the immutable identity required by {@link ProcessRef.Version},
     * including after unloading or restarting the engine. Conflicting resident bindings are rejected;
     * the engine does not maintain a permanent version registry.
     *
     * @param ref        exact version reference
     * @param definition exact process definition
     */
    void load(ProcessRef.Version ref, ProcessDefinition definition);

    /**
     * Releases this view's ownership of exact-version bindings and removes bindings with no remaining owners.
     *
     * <p>Other owners may retain a binding, and other bindings may share its runtime. Unloading does
     * not request cancellation of in-flight executions or guarantee immediate JVM class unloading.
     *
     * <p>The array and every member are validated before any ownership is released. An empty array
     * is a no-op on an open engine; a closing or closed engine rejects the call.
     *
     * <p>Unloading does not change the caller's or publishing authority's obligation to keep each
     * Version bound to the same model type and exact definition content. After the last owner releases
     * a binding, the engine does not guarantee retaining records that would detect a later load of
     * that Version with different content.
     *
     * @param refs exact version references
     * @throws NullPointerException if the array or any member is null
     * @throws IllegalStateException if the engine is closing or closed
     */
    void unload(ProcessRef.Version... refs);
}
