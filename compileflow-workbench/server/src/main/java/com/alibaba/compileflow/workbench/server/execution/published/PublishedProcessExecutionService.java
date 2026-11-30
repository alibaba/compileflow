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
package com.alibaba.compileflow.workbench.server.execution.published;

import com.alibaba.compileflow.workbench.server.execution.ExecutionRoutingResponse;
import com.alibaba.compileflow.workbench.server.execution.ProcessExecutionResponse;
import com.alibaba.compileflow.common.diagnostics.BestEffortLogging;
import com.alibaba.compileflow.engine.ProcessAliasTarget;
import com.alibaba.compileflow.engine.AliasRoutingOptions;
import com.alibaba.compileflow.engine.ProcessExecution;
import com.alibaba.compileflow.engine.ProcessExecutionOptions;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.core.routing.AliasSelection;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.runtime.VersionRuntimeLease;
import com.alibaba.compileflow.deploy.api.runtime.ProcessVersionRuntime;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.core.DefaultProcessEngine;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogRecord;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogService;
import java.io.Serial;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.ObjectProvider;
import com.alibaba.compileflow.workbench.server.config.ConditionalOnWorkbenchExecution;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties.Target;
import org.springframework.stereotype.Service;

/**
 * Executes published Process versions and resolves authoritative Alias routes.
 * Each admitted invocation is delegated once. A runtime-unavailable result can follow
 * completed business actions and therefore does not authorize replay.
 *
 * <p>Operational logs sample the root calls submitted through this application boundary.
 * Engine-internal child invocations and calls made directly to another engine are outside this scope.
 *
 * @author yusu
 */
@Service
@ConditionalOnWorkbenchExecution(Target.PROCESS)
public class PublishedProcessExecutionService {
    private static final Logger LOGGER = LoggerFactory.getLogger(PublishedProcessExecutionService.class);
    private final DefaultProcessEngine engine;
    private final ProcessVersionRuntime versionRuntime;
    private final ExecutionLogService executionLogs;

    @Autowired
    public PublishedProcessExecutionService(ProcessEngine engine,
            ObjectProvider<ProcessVersionRuntime> versionRuntimeProvider, ExecutionLogService executionLogs) {
        Objects.requireNonNull(engine, "engine");
        if (!(engine instanceof DefaultProcessEngine defaultEngine)) {
            throw new IllegalArgumentException("Published execution requires DefaultProcessEngine");
        }
        this.engine = defaultEngine;
        this.versionRuntime = versionRuntimeProvider.getIfAvailable();
        this.executionLogs = Objects.requireNonNull(executionLogs, "executionLogs");
    }

    private static ProcessExecutionOptions engineOptions(ProcessRef selector, ProcessExecutionOptions options) {
        Objects.requireNonNull(selector, "selector");
        Objects.requireNonNull(options, "options");
        String invocationId =
                StringUtils.isNotBlank(options.getInvocationId())
                ? options.getInvocationId()
                : "inv-" + UUID.randomUUID();
        ProcessExecutionOptions.Builder builder = ProcessExecutionOptions.builder().invocationId(invocationId);
        if (selector instanceof ProcessRef.Alias) {
            AliasRoutingOptions routing = options.getAliasRouting();
            builder.aliasRouting(
                    routing.routingKey() == null ? new AliasRoutingOptions(invocationId, routing.attributes()) : routing);
        }
        return builder.build();
    }

    public ProcessExecutionResponse execute(ProcessRef selector, Map<String, Object> params,
            ProcessExecutionOptions options) {
        return execute(Objects.requireNonNull(selector, "selector"), null, null, params, options);
    }

    public ProcessExecutionResponse execute(AliasPin aliasPin, Map<String, Object> params,
            ProcessExecutionOptions options) {
        Objects.requireNonNull(aliasPin, "aliasPin");
        return execute(aliasPin.alias(), aliasPin, null, params, options);
    }

    /**
     * Executes an exact version with an installation already retained by the caller.
     * The installation must match the selector; ownership and release remain with the caller.
     */
    public ProcessExecutionResponse executeInstalled(ProcessRef.Version selector, VersionRuntimeLease installation,
            Map<String, Object> params, ProcessExecutionOptions options) {
        return execute(Objects.requireNonNull(selector, "selector"), null,
                Objects.requireNonNull(installation, "installation"), params, options);
    }

    private ProcessExecutionResponse execute(ProcessRef selector, AliasPin aliasPin, VersionRuntimeLease installation,
            Map<String, Object> params, ProcessExecutionOptions options) {
        long startedAtNanos = System.nanoTime();
        ProcessExecutionOptions engineOptions = engineOptions(selector, options);
        Map<String, Object> context = new HashMap<>(Objects.requireNonNull(params, "params"));
        EngineExecution engineExecution = executeEngine(selector, aliasPin, installation, context, engineOptions);
        ProcessResult<Map<String, Object>> result = engineExecution.result();
        long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAtNanos);
        recordRootExecution(selector, engineExecution, durationMs);

        if (!result.isSuccess()) {
            ProcessExecution execution = result.getExecution();
            BestEffortLogging.run(() -> LOGGER.warn("Process execution failed: code={}, errorCode={}, invocationId={}",
                    selector.code(), result.getError().getCode(), execution.getInvocationId()));
        }
        return ProcessExecutionResponse
            .from(result, durationMs)
            .withRouting(routingResponse(selector, result.getExecution(), engineExecution.aliasSelection()));
    }

    private void recordRootExecution(ProcessRef selector, EngineExecution engineExecution, long durationMs) {
        ProcessResult<Map<String, Object>> result = engineExecution.result();
        ProcessExecution execution = result.getExecution();
        ProcessRef.Version effectiveVersion = execution.getProcessVersion();
        AliasSelection selection = engineExecution.aliasSelection();
        ProcessRef.Alias alias = selection != null && selector instanceof ProcessRef.Alias value ? value : null;
        ExecutionLogRecord record = new ExecutionLogRecord(execution.getProcessCode(),
                result.isSuccess() ? "success" : "failed", durationMs,
                result.isSuccess() ? null : result.getError().getCode(),
                result.isSuccess() ? null : result.getError().getMessage(), System.currentTimeMillis(),
                execution.getInvocationId(), execution.getTraceId(), execution.getNamespace(),
                selector instanceof ProcessRef.Version requested ? requested.version() : null,
                effectiveVersion == null ? null : effectiveVersion.version(), alias == null ? "version" : "alias",
                alias == null ? null : alias.alias(), selection == null ? null : selection.aliasRevision());
        try {
            executionLogs.persist(record);
        } catch (RuntimeException failure) {
            BestEffortLogging.run(() -> LOGGER.warn("Process execution log persistence failed: invocationId={}, "
                    + "failureType={}", execution.getInvocationId(), failure.getClass().getName()));
        }
    }

    private EngineExecution executeEngine(ProcessRef selector, AliasPin aliasPin, VersionRuntimeLease installation,
            Map<String, Object> context, ProcessExecutionOptions options) {
        if (aliasPin == null) {
            if (selector instanceof ProcessRef.Alias alias) {
                AliasSelection selection = engine.admitAlias(alias, options.getAliasRouting());
                return new EngineExecution(engine.execute(alias, selection, context, options), selection);
            }
            return new EngineExecution(installation == null
                    ? executeExact(selector, context, options)
                    : executeInstalledExact((ProcessRef.Version) selector, installation, context, options), null);
        }
        ProcessRef.Alias alias = aliasPin.alias();
        AliasSelection selection = new AliasSelection(ProcessRef.version(alias.namespace(), alias.code(),
                        aliasPin.version()), aliasPin.target(), aliasPin.routeRevision());
        return new EngineExecution(engine.execute(alias, selection, context, options), selection);
    }

    private ProcessResult<Map<String, Object>> executeExact(ProcessRef selector, Map<String, Object> context,
            ProcessExecutionOptions options) {
        if (!(selector instanceof ProcessRef.Version version) || versionRuntime == null) {
            return engine.execute(selector, context, options);
        }
        VersionRuntimeLease lease;
        try {
            lease = versionRuntime.acquireInstallation(version).join();
        } catch (CompletionException failure) {
            if (failure.getCause() instanceof DeploymentException deploymentFailure) {
                throw deploymentFailure;
            }
            throw failure;
        }
        try {
            return executeInstalledExact(version, lease, context, options);
        } finally {
            lease.close();
        }
    }

    private ProcessResult<Map<String, Object>> executeInstalledExact(ProcessRef.Version version,
            VersionRuntimeLease installation, Map<String, Object> context, ProcessExecutionOptions options) {
        Objects.requireNonNull(installation, "installation");
        if (!version.equals(installation.version())) {
            throw new IllegalArgumentException("Runtime installation does not retain the requested version");
        }
        return engine.execute(version, context, options);
    }

    private static ExecutionRoutingResponse routingResponse(ProcessRef selector, ProcessExecution execution,
            AliasSelection aliasSelection) {
        ProcessRef.Version processVersion = execution.getProcessVersion();
        String requestedVersion = selector instanceof ProcessRef.Version version ? version.version() : null;
        String requestedAlias = selector instanceof ProcessRef.Alias alias ? alias.alias() : null;
        String namespace =
                selector instanceof ProcessRef.Version version
                ? version.namespace()
                : ((ProcessRef.Alias) selector).namespace();
        return new ExecutionRoutingResponse(namespace, requestedVersion, requestedAlias,
                processVersion == null ? null : processVersion.version(), requestedAlias,
                aliasSelection == null ? null : Long.toString(aliasSelection.aliasRevision()),
                aliasSelection == null ? null : aliasSelection.target());
    }

    private record EngineExecution(ProcessResult<Map<String, Object>> result, AliasSelection aliasSelection) {
        private EngineExecution {
            result = Objects.requireNonNull(result, "result");
        }
    }

    public AliasPin resolveAliasPin(String code, String namespace, String alias, AliasRoutingOptions routing) {
        ProcessRef.Alias ref;
        try {
            ref = ProcessRef.alias(StringUtils.defaultIfBlank(namespace, ProcessRef.DEFAULT_NAMESPACE), code, alias);
        } catch (IllegalArgumentException exception) {
            throw new InvalidExecutionRequestException(exception.getMessage(), exception);
        }
        AliasSelection selection = engine.admitAlias(ref, Objects.requireNonNull(routing, "routing"));
        return new AliasPin(ref, selection.version().version(), selection.aliasRevision(), selection.target());
    }

    /**
     * Exact Alias selection persisted by the whole-invocation async queue.
     *
     * @param alias         originally requested published Alias
     * @param version       immutable version selected for every attempt
     * @param routeRevision authoritative Alias revision observed during selection
     * @param target        selected stable or candidate target
     */
    public record AliasPin(ProcessRef.Alias alias, String version, long routeRevision, ProcessAliasTarget target) {
        public AliasPin {
            alias = Objects.requireNonNull(alias, "alias");
            version = ProcessRef.version(alias.namespace(), alias.code(), version).version();
            if (routeRevision <= 0L) {
                throw new IllegalArgumentException("routeRevision must be greater than 0");
            }
            target = Objects.requireNonNull(target, "target");
        }
    }

    public static final class InvalidExecutionRequestException extends IllegalArgumentException {
        @Serial
        private static final long serialVersionUID = 1L;

        public InvalidExecutionRequestException(String message, IllegalArgumentException cause) {
            super(message, cause);
        }
    }
}
