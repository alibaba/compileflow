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
package com.alibaba.compileflow.engine.core.runtime.resolution;

import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeEntry;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeRequest;
import com.alibaba.compileflow.engine.core.runtime.cache.ProcessRuntimeCache;
import com.alibaba.compileflow.engine.core.runtime.cache.RuntimeCacheKeys;
import com.alibaba.compileflow.engine.core.runtime.loading.ProcessRuntimeLoader;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.routing.AliasAdmission;
import com.alibaba.compileflow.engine.core.routing.AliasSelection;
import java.util.Objects;
import java.util.function.Function;

/**
 * Resolves one internal request to an exact engine-local runtime.
 *
 * @author yusu
 */
public final class ProcessRuntimeResolver {
    private static final int ALIAS_RESOLUTION_RETRIES = 1;
    private final ProcessRuntimeCache cache;
    private final ProcessRuntimeLoader runtimeLoader;
    private final LocalRoutingState localRoutingState;
    private final AliasAdmission aliasAdmission;

    public ProcessRuntimeResolver(ProcessRuntimeCache cache, ProcessRuntimeLoader runtimeLoader) {
        this(cache, runtimeLoader, new LocalRoutingState());
    }

    public ProcessRuntimeResolver(ProcessRuntimeCache cache, ProcessRuntimeLoader runtimeLoader,
            LocalRoutingState localRoutingState) {
        this(cache, runtimeLoader, localRoutingState,
                AliasAdmission.forLocalState(Objects
                    .requireNonNull(localRoutingState, "localRoutingState")
                    .getAliasRouteState()));
    }

    public ProcessRuntimeResolver(ProcessRuntimeCache cache, ProcessRuntimeLoader runtimeLoader,
            LocalRoutingState localRoutingState, AliasAdmission aliasAdmission) {
        this.cache = Objects.requireNonNull(cache, "cache");
        this.runtimeLoader = Objects.requireNonNull(runtimeLoader, "runtimeLoader");
        this.localRoutingState = Objects.requireNonNull(localRoutingState, "localRoutingState");
        this.aliasAdmission = Objects.requireNonNull(aliasAdmission, "aliasAdmission");
    }

    private static CompileFlowException runtimeNotReady(ProcessRef.Version version) {
        return new CompileFlowException(ErrorCode.CF_EXEC_012,
                "Requested process version is not ready on this node: ns=" + version.namespace() + " code="
                + version.code() + " version=" + version.version());
    }

    /**
     * Resolves the runtime together with the exact routing decision admitted for execution.
     */
    public ProcessRuntimeResolution resolve(ClassLoader classLoader, ProcessRuntimeRequest request) {
        return resolve(classLoader, request, Function.identity());
    }

    /**
     * Resolves and binds the complete execution target before admitting business execution.
     * The binder must only acquire immutable runtime references: a confirmed route handoff may
     * invoke it again, sharing the same retry budget as root runtime acquisition.
     */
    public <T> T resolve(ClassLoader classLoader, ProcessRuntimeRequest request,
            Function<ProcessRuntimeResolution, T> admissionBinder) {
        ProcessRuntimeRequest requested = Objects.requireNonNull(request, "request");
        Objects.requireNonNull(admissionBinder, "admissionBinder");
        int routeHandoffRetriesRemaining = ALIAS_RESOLUTION_RETRIES;
        while (true) {
            AliasSelection selection = resolveAlias(requested);
            ProcessRef.Version version = selection == null ? requested.getVersionRef() : selection.version();
            try {
                ProcessRuntimeEntry entry;
                if (requested.hasDefinition()) {
                    // Explicit definitions are resolved from one immutable byte snapshot.
                    entry = runtimeLoader.loadExactSync(requested, classLoader);
                } else {
                    Objects.requireNonNull(version, "version");
                    String bindingKey = RuntimeCacheKeys.forProcess(version);
                    entry = localRoutingState
                        .getInstalledVersionState()
                        .getIfInstalled(version, () -> cache.getIfPresent(bindingKey));
                    if (entry == null) {
                        throw runtimeNotReady(version);
                    }
                }
                return admissionBinder.apply(
                        new ProcessRuntimeResolution(entry, version == null ? null : version.version(), selection));
            } catch (CompileFlowException failure) {
                if (failure.getErrorCode() != ErrorCode.CF_EXEC_012 || routeHandoffRetriesRemaining == 0
                        || !routeChangedSinceResolution(requested, selection)) {
                    throw failure;
                }
                routeHandoffRetriesRemaining--;
            }
        }
    }

    private AliasSelection resolveAlias(ProcessRuntimeRequest request) {
        if (request.getAliasRef() == null || request.getAliasSelection() != null) {
            return request.getAliasSelection();
        }
        return aliasAdmission.admit(request.getAliasRef(), request.getAliasRouting());
    }

    private boolean routeChangedSinceResolution(ProcessRuntimeRequest request, AliasSelection selection) {
        if (request.getAliasSelection() != null || selection == null) {
            return false;
        }
        return aliasAdmission.routeChangedSince(request.getAliasRef(), selection);
    }
}
