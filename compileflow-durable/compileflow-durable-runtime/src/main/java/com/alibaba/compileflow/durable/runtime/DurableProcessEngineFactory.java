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
package com.alibaba.compileflow.durable.runtime;

import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.json.DurableJsonCommands;
import com.alibaba.compileflow.durable.runtime.machine.DurableProcessCompiler;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManager;
import com.alibaba.compileflow.durable.runtime.program.DurableInterpretedProgramCompiler;
import com.alibaba.compileflow.durable.runtime.program.DurableJavaProgramCompiler;
import com.alibaba.compileflow.durable.runtime.program.DurableProgramCompiler;
import com.alibaba.compileflow.durable.runtime.process.InMemoryDurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.runtime.worker.DurableWorkerIdentity;
import com.alibaba.compileflow.durable.runtime.worker.DurableEffectWorker;
import com.alibaba.compileflow.durable.runtime.worker.DurableEffectWorkerOptions;
import com.alibaba.compileflow.durable.runtime.worker.DurableLeaseRenewer;
import com.alibaba.compileflow.durable.runtime.worker.DurableOutboxPublisher;
import com.alibaba.compileflow.durable.runtime.worker.DurableOutboxPublisherOptions;
import com.alibaba.compileflow.durable.runtime.worker.DurableRetentionWorker;
import com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorker;
import com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerOptions;
import com.alibaba.compileflow.durable.runtime.worker.DurableWorkerCoordinator;
import com.alibaba.compileflow.durable.runtime.worker.SecureWaitTokenIssuer;
import com.alibaba.compileflow.durable.spi.emission.DurableTurnEmissionSource;
import com.alibaba.compileflow.durable.spi.outbox.DurableOutboxSink;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionContext;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.durable.spi.store.ClaimSelector;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.common.extension.ExtensionException;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.common.extension.ExtensionManager;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasTargetingPolicy;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Canonical assembly of a node-local Durable engine, independent of application frameworks.
 *
 * <p>The returned engine accepts application operations immediately. Call
 * {@link DurableProcessEngine#startWorkers()} to start configured workers; frameworks may choose their own startup timing.
 *
 * @author yusu
 */
public final class DurableProcessEngineFactory {
    private static final Duration NOT_READY_BACKOFF = Duration.ofSeconds(1);

    private DurableProcessEngineFactory() {
    }

    /**
     * Composes the fixed JSON transport with the actual engine and its owned operator view.
     * Custom implementations or operator decorators must not be silently bypassed.
     */
    public static DurableJsonCommands createJsonCommands(DurableProcessEngine engine) {
        if (!(engine instanceof DefaultDurableProcessEngine defaultEngine)) {
            throw new IllegalArgumentException(
                    "Durable JSON integration requires the default engine; custom implementations cannot be bypassed");
        }
        return new DurableJsonCommands(defaultEngine);
    }

    public static DurableProcessEngine create(DurableProcessEngineConfig configuration) {
        return create(configuration, ProcessComponentResolver.disabled());
    }

    /**
     * Creates an engine with its host's fixed business-component lookup.
     * This dependency only resolves component actions; extension discovery and construction remain
     * entirely within the engine's ExtensionManager.
     *
     * @param configuration engine settings and authority sources
     * @param componentResolver business-component lookup owned by the host
     * @return the assembled engine
     */
    public static DurableProcessEngine create(DurableProcessEngineConfig configuration,
            ProcessComponentResolver componentResolver) {
        DurableProcessEngineConfig config = Objects.requireNonNull(configuration, "configuration");
        ProcessComponentResolver resolver = Objects.requireNonNull(componentResolver, "componentResolver");
        DurableStore store = config.getStore();
        if (config.getWorker().claimSelector().mode() == ClaimSelector.Mode.REGISTERED
                && !config.getWorker().claimSelector().isNone() && !store.supportsExecutionRequirements()) {
            throw new IllegalArgumentException("Store does not support exact execution requirement claims");
        }
        InMemoryDurableProcessRuntimeCache cache = new InMemoryDurableProcessRuntimeCache(config.getCacheMaxSize());
        ExtensionManager extensions = null;
        DurableLeaseRenewer leases = null;
        DurableActionInvoker actions = null;
        try {
            extensions = new ExtensionManager(config.getClassLoader(), config.getExtensionResources());
            ScriptExecutorRegistry scripts = ScriptExecutorRegistry.discover(extensions);
            DurableWaitDescriptionProvider waits = waitDescriptions(extensions.getExtensions(DurableWaitDescriptionProvider.EXT_CODE,
                    DurableWaitDescriptionProvider.class));
            DurableOutboxSink sink =
                    outboxSink(extensions.getExtensions(DurableOutboxSink.EXT_CODE, DurableOutboxSink.class));
            DurableTurnEmissionSource emissions =
                    extensions.getExtension(DurableTurnEmissionSource.EXT_CODE, DurableTurnEmissionSource.class);
            var policies = extensions.getNamedExtensions(ProcessAliasTargetingPolicy.EXT_CODE, ProcessAliasTargetingPolicy.class, policy -> {
                return ProcessAliasTargetingPolicy.requireCanonicalName(policy.name());
            });
            DurableRuntimeMetrics metrics = new DurableRuntimeMetrics();
            DurableProgramCompiler compiler = config.getRuntimeMode() == ProcessRuntimeMode.INTERPRETED
                    ? new DurableInterpretedProgramCompiler(config.getJavaDiagnostics())
                    : new DurableJavaProgramCompiler(config.getJavaDiagnostics());
            DurableProcessRuntimeManager processes = new DurableProcessRuntimeManager(store, cache,
                    new DurableProcessCompiler(scripts), compiler, config.getDefinitionConfig(), config.getClassLoader(),
                    config.getMaxCallDepth(), config.getVersionDefinitionSource(), metrics, config.getJavaDiagnostics(),
                    config.getCacheMaxSize());
            AliasAdmission aliases =
                    config.getAliasStateSource() == null
                    ? null
                    : new AliasAdmission(config.getAliasStateSource(), policies);
            DurableWorkerCoordinator workers = null;
            if (config.getWorker().enabled()) {
                DurableProcessEngineConfig.Worker worker = config.getWorker();
                DurableProcessEngineConfig.Outbox outbox = config.getOutbox();
                DurableProcessEngineConfig.Maintenance maintenance = config.getMaintenance();
                DurableProcessEngineConfig.Retention retention = config.getRetention();
                DurableWorkerIdentity identity = DurableWorkerIdentity.create(worker.id());
                actions = new DurableActionInvoker(resolver, scripts, config.getClassLoader());
                leases = new DurableLeaseRenewer(store, worker.leaseDuration(), metrics);
                DurableTurnWorker turns = new DurableTurnWorker(store, processes, actions, waits,
                        new SecureWaitTokenIssuer(),
                        new DurableTurnWorkerOptions(identity.worker("turn"), worker.turnFaultBackoff(),
                                worker.turnMaxSteps(), worker.maxActiveIterations(), worker.claimSelector()), leases,
                        metrics, emissions);
                DurableEffectWorker effects = new DurableEffectWorker(store, processes, actions,
                        new DurableEffectWorkerOptions(identity.worker("effect"), NOT_READY_BACKOFF,
                                worker.claimSelector()), leases, metrics);
                DurableOutboxPublisher publisher = sink == null
                        ? null
                        : new DurableOutboxPublisher(store, sink,
                                new DurableOutboxPublisherOptions(identity.worker("outbox"), outbox.initialDelay(),
                                        outbox.maxDelay(), outbox.maxAttempts(), worker.claimSelector()), leases,
                                metrics);
                DurableRetentionWorker retentionWorker = !retention.enabled()
                        ? null
                        : new DurableRetentionWorker(store, retention.terminalRun(), retention.unusedProcess(),
                                retention.consumedOccurrence(), metrics);
                workers = new DurableWorkerCoordinator(store, turns, effects, Optional.ofNullable(publisher),
                        Optional.ofNullable(retentionWorker), worker.idlePollDelay(), maintenance.interval(),
                        retention.interval(), maintenance.batchSize(), worker.turnConcurrency(),
                        worker.effectDispatchConcurrency(), worker.effectRecoveryConcurrency(), outbox.concurrency(),
                        metrics, config.getShutdownTimeout());
            }
            return new DefaultDurableProcessEngine(store, processes, aliases, cache, actions, leases, workers, metrics,
                    sink != null, extensions, config.getStopPolicy());
        } catch (RuntimeException | Error failure) {
            if (actions != null) {
                try {
                    actions.clearJavaBindings();
                } catch (RuntimeException | Error cleanup) {
                    suppressCleanupFailure(failure, cleanup);
                }
            }
            if (leases != null) {
                try {
                    leases.close();
                } catch (RuntimeException | Error cleanup) {
                    suppressCleanupFailure(failure, cleanup);
                }
            }
            try {
                cache.clear();
            } catch (RuntimeException | Error cleanup) {
                suppressCleanupFailure(failure, cleanup);
            }
            if (extensions != null) {
                try {
                    extensions.close();
                } catch (RuntimeException | Error cleanup) {
                    suppressCleanupFailure(failure, cleanup);
                }
            }
            if (failure instanceof ExtensionException) {
                throw new CompileFlowException.ConfigurationException(ErrorCode.CF_CONFIG_001, failure.getMessage(),
                        failure);
            }
            throw failure;
        }
    }

    static DurableWaitDescriptionProvider waitDescriptions(List<DurableWaitDescriptionProvider> providers) {
        if (providers.isEmpty()) {
            return DurableWaitDescriptionProvider.defaults();
        }
        return new DurableWaitDescriptionProvider() {
            @Override
            public Map<String, Object> describeWait(DurableWaitDescriptionContext context) throws Exception {
                Objects.requireNonNull(context, "context");
                for (DurableWaitDescriptionProvider provider : providers) {
                    if (provider.support(context)) {
                        return provider.describeWait(context);
                    }
                }
                return Map.of();
            }
        };
    }

    static DurableOutboxSink outboxSink(List<DurableOutboxSink> sinks) {
        if (sinks.isEmpty()) {
            return null;
        }
        return event -> {
            Objects.requireNonNull(event, "event");
            for (DurableOutboxSink sink : sinks) {
                if (sink.support(event)) {
                    sink.deliver(event);
                    return;
                }
            }
            throw new IllegalStateException(
                    "No DurableOutboxSink supports event type " + event.eventType() + " for process " + event.processCode());
        };
    }

    private static void suppressCleanupFailure(Throwable failure, Throwable cleanup) {
        if (failure != cleanup) {
            failure.addSuppressed(cleanup);
        }
    }
}
