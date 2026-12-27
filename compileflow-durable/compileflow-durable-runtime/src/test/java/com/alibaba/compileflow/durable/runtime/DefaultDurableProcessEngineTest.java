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

import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.common.extension.ExtensionManager;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.validation.DurablePayload;
import com.alibaba.compileflow.durable.api.run.ActiveWorkSummary;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.durable.api.run.ProcessRunControl;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunResult;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessStopPolicy;
import com.alibaba.compileflow.durable.api.wait.WaitToken;
import com.alibaba.compileflow.durable.runtime.codec.DurableKernelJsonCodec;
import com.alibaba.compileflow.durable.runtime.codec.RunContinuationCodec;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.worker.DurableWorkerCoordinator;
import com.alibaba.compileflow.durable.runtime.program.DurableJavaProgramCompiler;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessIdentity;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManager;
import com.alibaba.compileflow.durable.runtime.process.InMemoryDurableProcessRuntimeCache;
import com.alibaba.compileflow.durable.spi.admission.DurableAliasState;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.durable.spi.store.DurableDigests;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessAliasTarget;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.AliasRoutingOptions;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import com.alibaba.compileflow.engine.core.routing.DeterministicAliasSelector;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasRoute;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.mockito.Mockito;

public class DefaultDurableProcessEngineTest {
    private static final Instant NOW = Instant.parse("2026-08-13T00:00:00Z");
    private static final ProcessRef.Version VERSION = ProcessRef.version("sales", "approval", "v1");
    private static final ProcessRef.Alias ALIAS = ProcessRef.alias("sales", "approval", "prod");
    private static final ProcessRunId RUN_ID = new ProcessRunId("3ef19fe9-65b7-443f-818f-8a61e1b70cd7");
    private static final ProcessRunId OTHER_RUN_ID = new ProcessRunId("4ef19fe9-65b7-443f-818f-8a61e1b70cd7");
    private static final byte[] DEFINITION = """
        <bpm code="approval">
          <var name="approved" dataType="java.lang.Boolean" inOutType="param"/>
          <var name="result" dataType="java.lang.String" inOutType="return"/>
          <var name="cursor" dataType="java.lang.Integer" inOutType="inner"/>
          <start id="start" g="0,0,32,32"><transition to="approval"/></start>
          <waitTask id="approval"><output source="approved" target="approved"/><transition to="end"/></waitTask>
          <end id="end" g="80,0,32,32"/>
        </bpm>
        """
        .getBytes(StandardCharsets.UTF_8);
    private static final UUID PROCESS_ID = DurableProcessIdentity.fromDefinitionDigest(ProcessDefinitionDigest.compute(ProcessModelType.TBBPM,
            VERSION.code(), DEFINITION));
    private static final DurableStore.RunProcess PROCESS =
            new DurableStore.RunProcess(PROCESS_ID, VERSION.namespace(), VERSION.code(), VERSION);
    private static final byte[] BPMN_DEFINITION = """
        <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                     targetNamespace="urn:compileflow:test">
          <process id="approval" isExecutable="true">
            <startEvent id="start"/>
            <endEvent id="end"/>
            <sequenceFlow id="to_end" sourceRef="start" targetRef="end"/>
          </process>
        </definitions>
        """
        .getBytes(StandardCharsets.UTF_8);

    @Test
    void exactVersionStartBypassesAliasAdmission() {
        CapturingStore store = new CapturingStore();
        AliasAdmission aliases = new AliasAdmission(alias -> {
            throw new AssertionError("Exact Version Start must not resolve an Alias");
        });
        DefaultDurableProcessEngine engine = engine(store, aliases);

        ProcessRun run = engine.start(RUN_ID, VERSION, Map.of());

        assertThat(run.runId()).isEqualTo(RUN_ID);
        assertThat(run.processVersion()).isEqualTo(VERSION);
        assertThat(store.started.get().rootProcess()).isEqualTo(PROCESS);
        assertThat(store.started.get().recoveryProcessIds()).containsExactly(PROCESS.processId());
        assertThat(store.started.get().continuation().bytes()).isNotEmpty();
        assertThat(new DurableKernelJsonCodec().decode(store.started.get().admissionFact().payload())).containsKey(
                "creation");
    }

    @Test
    void callerAllocatedRunIdIsPersistedAsTheOccurrenceIdentity() {
        CapturingStore store = new CapturingStore();
        DefaultDurableProcessEngine engine = engine(store, null);

        ProcessRun run = engine.start(OTHER_RUN_ID, VERSION, Map.of());

        assertThat(run.runId()).isEqualTo(OTHER_RUN_ID);
        assertThat(store.started.get().runId()).isEqualTo(OTHER_RUN_ID);
    }

    @Test
    void explicitStartUsesTheBoundLocalModelType() {
        CapturingStore store = new CapturingStore(false);
        ProcessDefinition.Inline requested =
                ProcessDefinition.inline(ProcessModelType.TBBPM, "approval",
                        new String(DEFINITION, StandardCharsets.UTF_8));
        DefaultDurableProcessEngine engine = engine(store, null, DurableVersionDefinitionSource.empty());

        ProcessRun run = engine.start(OTHER_RUN_ID, requested, Map.of("approved", true));

        assertThat(run.runId()).isEqualTo(OTHER_RUN_ID);
        assertThat(run.processVersion()).isNull();
        assertThat(store.process.get().modelType()).isEqualTo(ProcessModelType.TBBPM);
        assertThat(store.process.get().definitionBytes()).isEqualTo(DEFINITION);
        assertThat(store.started.get().rootProcess().processVersion()).isNull();
    }

    @Test
    void startRejectsReturnInnerAndUndeclaredVariablesBeforeStoreMutation() {
        CapturingStore store = new CapturingStore();
        DefaultDurableProcessEngine engine = engine(store, null);

        assertThatThrownBy(() -> engine.start(RUN_ID, VERSION, Map.of("result", "forged")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("not a Start input");
        assertThat(store.started.get()).isNull();

        assertThatThrownBy(() -> engine.start(RUN_ID, VERSION, Map.of("cursor", 7)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("not a Start input");
        assertThat(store.started.get()).isNull();

        assertThatThrownBy(() -> engine.start(RUN_ID, VERSION, Map.of("unknown", true)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Undeclared");
        assertThat(store.started.get()).isNull();
    }

    @Test
    void rejectsAmbiguousTopLevelInputBeforeAdmissionOrRetry() {
        CapturingStore store = new CapturingStore();
        Map<String, Object> ambiguous = new IdentityHashMap<>();
        ambiguous.put(new String("approved"), null);
        ambiguous.put(new String("approved"), true);
        assertThat(ambiguous).hasSize(2);
        try (DefaultDurableProcessEngine engine = engine(store, null)) {
            assertThatThrownBy(() -> engine.start(RUN_ID, VERSION, ambiguous))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("input contains duplicate key: approved");
            assertThat(store.started.get()).isNull();
            assertThat(store.starts).hasValue(0);

            engine.start(RUN_ID, VERSION, Map.of("approved", true));
            assertThatThrownBy(() -> engine.start(RUN_ID, VERSION, ambiguous))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("input contains duplicate key: approved");
            assertThat(store.starts).hasValue(1);
            assertThat(engine.start(RUN_ID, VERSION, Map.of("approved", true)).runId()).isEqualTo(RUN_ID);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsInputThatGrowsDuringSnapshot(boolean prepareOnly) throws Exception {
        int limit = DurablePayload.MAX_INPUT_ENTRIES;
        StringBuilder definitionXml = new StringBuilder("<bpm code=\"approval\">");
        Map<String, Object> boundary = new LinkedHashMap<>();
        for (int index = 0; index <= limit; index++) {
            definitionXml
                .append("<var name=\"field")
                .append(index)
                .append("\" dataType=\"java.lang.Integer\" inOutType=\"param\"/>");
            if (index < limit) {
                boundary.put("field" + index, index);
            }
        }
        definitionXml.append("<start id=\"start\"><transition to=\"end\"/></start><end id=\"end\"/></bpm>");
        ProcessDefinition definition =
                ProcessDefinition.inline(ProcessModelType.TBBPM, "approval", definitionXml.toString());
        CapturingStore boundaryStore = new CapturingStore(false);
        try (DefaultDurableProcessEngine engine = engine(boundaryStore, null, DurableVersionDefinitionSource.empty())) {
            if (prepareOnly) {
                assertThat(engine.prepareStart(OTHER_RUN_ID, definition, boundary).runId()).isEqualTo(OTHER_RUN_ID);
            } else {
                assertThat(engine.start(OTHER_RUN_ID, definition, boundary).runId()).isEqualTo(OTHER_RUN_ID);
            }
            assertThat(boundaryStore.starts).hasValue(prepareOnly ? 0 : 1);
        }

        GrowingInput input = new GrowingInput();
        input.putAll(boundary);
        CapturingStore store = new CapturingStore(false);
        try (DefaultDurableProcessEngine engine = engine(store, null, DurableVersionDefinitionSource.empty())) {
            FutureTask<Void> addition = new FutureTask<>(() -> {
                if (!input.copyStarted.await(10, TimeUnit.SECONDS)) {
                    throw new AssertionError("Input traversal did not start");
                }
                try {
                    input.put("field" + limit, limit);
                } finally {
                    input.writerFinished.countDown();
                }
                return null;
            });
            Thread writer = new Thread(addition, "durable-input-growth");
            writer.start();
            try {
                assertThatThrownBy(() -> {
                    if (prepareOnly) {
                        engine.prepareStart(OTHER_RUN_ID, definition, input);
                    } else {
                        engine.start(OTHER_RUN_ID, definition, input);
                    }
                })
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("input must not contain more than " + limit + " entries");
            } finally {
                input.copyStarted.countDown();
                try {
                    addition.get(10, TimeUnit.SECONDS);
                } finally {
                    writer.interrupt();
                    writer.join(10_000);
                }
            }
            assertThat(input.mappingCount()).isEqualTo(limit + 1L);
            assertThat(store.starts).hasValue(0);
            assertThat(store.started.get()).isNull();
        }
    }

    @Test
    void duplicateCallerRunIdIsRejectedBeforeMutableAliasResolution() {
        CapturingStore store = new CapturingStore();
        DefaultDurableProcessEngine engine = engine(store, null);
        engine.start(RUN_ID, VERSION, Map.of());
        AtomicInteger resolutions = new AtomicInteger();
        AliasAdmission aliases = new AliasAdmission(alias -> {
            resolutions.incrementAndGet();
            return Optional.of(new DurableAliasState(alias, VERSION, null, 0, 7));
        });
        DefaultDurableProcessEngine aliasService = engine(store, aliases);

        assertThatThrownBy(() -> aliasService.start(RUN_ID, ALIAS, Map.of()))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.RUN_ALREADY_EXISTS));
        assertThat(resolutions).hasValue(0);
    }

    @Test
    void startRejectsMismatchedStoreIdentity() {
        CapturingStore store = new CapturingStore();
        store.startResult.set(store.view(OTHER_RUN_ID, PROCESS));
        DefaultDurableProcessEngine engine = engine(store, null);

        assertThatThrownBy(() -> engine.start(RUN_ID, VERSION, Map.of()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("different Run");
    }

    @Test
    void aliasStartResolvesOnceAndPersistsOnlyTheSelectedVersion() {
        CapturingStore store = new CapturingStore();
        AtomicInteger resolutions = new AtomicInteger();
        AliasRoutingOptions routing = new AliasRoutingOptions("customer-42");
        AliasAdmission aliases = new AliasAdmission(alias -> {
            resolutions.incrementAndGet();
            assertThat(alias).isEqualTo(ALIAS);
            return Optional.of(new DurableAliasState(alias, VERSION, null, 0, 7));
        });
        DefaultDurableProcessEngine engine = engine(store, aliases);

        ProcessRun run = engine.start(RUN_ID, ALIAS, Map.of(), routing);

        assertThat(resolutions).hasValue(1);
        assertThat(run.processVersion()).isEqualTo(VERSION);
        assertThat(store.started.get().rootProcess()).isEqualTo(PROCESS);
        assertThat(new DurableKernelJsonCodec().decode(store.started.get().admissionFact().payload()))
            .containsEntry("alias", "prod")
            .containsEntry("aliasRevision", 7)
            .containsEntry("aliasTarget", "STABLE")
            .containsEntry("aliasSelectionReason", "STABLE_ONLY")
            .containsEntry("processVersion", "v1");
    }

    @Test
    void missingRoutingKeyUsesRunIdAsTheCohort() {
        ProcessRef.Version candidateVersion = ProcessRef.version("sales", "approval", "v2");
        DurableAliasState state = new DurableAliasState(ALIAS, VERSION, candidateVersion, 5_000, 7);
        ProcessAliasRoute route = new ProcessAliasRoute(ALIAS, VERSION, candidateVersion, 5_000, null, 7);
        ProcessAliasTarget expectedTarget = DeterministicAliasSelector.select(route, RUN_ID.value());
        ProcessRef.Version expectedVersion = route.versionFor(expectedTarget);
        DurableStore.RunProcess expectedProcess = new DurableStore.RunProcess(PROCESS_ID, expectedVersion.namespace(),
                expectedVersion.code(), expectedVersion);
        CapturingStore store = new CapturingStore();
        store.startResult.set(store.view(RUN_ID, expectedProcess));
        DurableVersionDefinitionSource versions =
                version -> Optional.of(
                        new DurableVersionDefinitionSource.VersionDefinition(ProcessDefinition.inline(ProcessModelType.TBBPM,
                                version.code(), new String(DEFINITION, StandardCharsets.UTF_8))));
        DefaultDurableProcessEngine engine = engine(store, new AliasAdmission(alias -> Optional.of(state)), versions);

        ProcessRun run = engine.start(RUN_ID, ALIAS, Map.of());

        assertThat(run.processVersion()).isEqualTo(expectedVersion);
        assertThat(store.started.get().rootProcess().processVersion()).isEqualTo(expectedVersion);
        assertThat(new DurableKernelJsonCodec().decode(store.started.get().admissionFact().payload()))
            .containsEntry("aliasTarget", expectedTarget.name());
    }

    @Test
    void laterAliasChangeCannotChangeAnExistingRunVersion() {
        CapturingStore store = new CapturingStore();
        AtomicInteger resolutions = new AtomicInteger();
        AtomicReference<DurableAliasState> state =
                new AtomicReference<>(new DurableAliasState(ALIAS, VERSION, null, 0, 7));
        AliasAdmission aliases = new AliasAdmission(alias -> {
            resolutions.incrementAndGet();
            return Optional.of(state.get());
        });
        DefaultDurableProcessEngine engine = engine(store, aliases);

        ProcessRun started = engine.start(RUN_ID, ALIAS, Map.of());
        state.set(new DurableAliasState(ALIAS, ProcessRef.version("sales", "approval", "v2"), null, 0, 8));
        ProcessRun recoveredView = engine.getRun(started.runId()).orElseThrow();

        assertThat(resolutions).hasValue(1);
        assertThat(started.processVersion()).isEqualTo(VERSION);
        assertThat(recoveredView.processVersion()).isEqualTo(VERSION);
        assertThat(store.started.get().rootProcess()).isEqualTo(PROCESS);
    }

    @Test
    void bpmnModelTypeIsPreservedByTheSharedBackend() {
        CapturingStore store = new CapturingStore(false);
        DurableVersionDefinitionSource bpmnSource =
                version -> Optional.of(
                        new DurableVersionDefinitionSource.VersionDefinition(ProcessDefinition.inline(ProcessModelType.BPMN,
                                version.code(), new String(BPMN_DEFINITION, StandardCharsets.UTF_8))));

        ProcessRun run = engine(store, null, bpmnSource).start(RUN_ID, VERSION, Map.of());

        assertThat(run.processVersion()).isEqualTo(VERSION);
        assertThat(store.process.get().modelType()).isEqualTo(ProcessModelType.BPMN);
        assertThat(store.process.get().definitionBytes()).isEqualTo(BPMN_DEFINITION);
        assertThat(store.started.get().rootProcess().processVersion()).isEqualTo(VERSION);
    }

    @Test
    void aliasAdmissionRejectsAStateForAnotherAlias() {
        CapturingStore store = new CapturingStore();
        AliasAdmission aliases = new AliasAdmission(alias -> Optional.of(
                new DurableAliasState(ProcessRef.alias("other", "approval", "prod"),
                        ProcessRef.version("other", "approval", "v1"), null, 0, 1)));
        DefaultDurableProcessEngine engine = engine(store, aliases);

        assertThatThrownBy(() -> engine.start(RUN_ID, ALIAS, Map.of()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("different Alias");
        assertThat(store.started.get()).isNull();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void reservedWaitSourceFailsBeforeRegistrationButExistingDefinitionsRemainLoadable(ProcessRuntimeMode mode) {
        CapturingStore store = new CapturingStore(false);
        String xml = new String(DEFINITION, StandardCharsets.UTF_8);
        String reserved = xml.replace("source=\"approved\"", "source=\"$type\"");
        var definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "approval", reserved);
        var valid = ProcessDefinition.inline(ProcessModelType.TBBPM, "approval", xml);
        var config = DurableProcessEngineConfig
            .builder(store.proxy())
            .runtimeMode(mode)
            .versionDefinitionSource(version -> Optional.of(new DurableVersionDefinitionSource.VersionDefinition(valid)))
            .build();
        try (var engine = DurableProcessEngineFactory.create(config)) {
            for (Runnable admission :
                    List.<Runnable>of(() -> engine.tooling().prepare(definition), () -> engine.start(RUN_ID, definition,
                    Map.of()))) {
                assertThatThrownBy(admission::run).isInstanceOfSatisfying(DurableProcessException.class, failure -> {
                    assertThat(failure.getErrorCode()).isEqualTo(DurableErrorCode.UNSUPPORTED_PROCESS);
                    assertThat(failure.getContext())
                        .containsEntry("problemCode", "DURABLE_RESERVED_JSON_FIELD")
                        .containsEntry("nodeId", "approval");
                    assertThat(failure).hasMessageContaining("$type");
                });
            }
            assertThat(store.process.get()).isNull();
            assertThat(store.starts).hasValue(0);

            byte[] bytes = reserved.getBytes(StandardCharsets.UTF_8);
            String digest = ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, "approval", bytes);
            UUID id = DurableProcessIdentity.fromDefinitionDigest(digest);
            store.process.set(
                    new DurableStore.StoredProcess(id, "approval", ProcessModelType.TBBPM, bytes, digest, NOW));
            var manager = ((DefaultDurableProcessEngine) engine).getProcessRuntimeManager();
            assertThatThrownBy(() -> manager
                .loadValueSerializer(id)
                .encodeWaitPayload("approval", Map.of("$type", true)))
                .hasMessageContaining("Persisted type identifiers");
            assertThat(manager.loadRuntime(id).processId()).isEqualTo(id);
            assertThatThrownBy(() -> engine.start(RUN_ID, definition, Map.of()))
                .isInstanceOf(DurableProcessException.class)
                .hasMessageContaining("$type");
            assertThat(store.starts).hasValue(0);

            store.process.set(null);
            engine.tooling().prepare(valid);
            engine.start(RUN_ID, VERSION, Map.of());
            engine.completeWait(RUN_ID, new WaitToken("valid-output"), Map.of("approved", true));
            assertThat(store.starts).hasValue(1);
            assertThat(store.completionCount).hasValue(1);
        }
    }

    @Test
    void completeWaitValidatesTypedProcessStateBeforeStoreMutation() {
        CapturingStore store = new CapturingStore();
        DefaultDurableProcessEngine engine = engine(store, null);
        WaitToken token = new WaitToken("opaque-wait-token");

        engine.completeWait(token, Map.of("approved", true));

        assertThat(store.completion.get()).isNotNull();
        assertThat(store.completion.get().runId()).isEqualTo(RUN_ID);
        assertThat(store.completion.get().tokenDigest())
            .isEqualTo(Sha256.hexDigest(UnicodeText.encodeUtf8(token.value(), "Digest text")));
        assertThat(new String(store.completion.get().result().payload(), StandardCharsets.UTF_8))
            .isEqualTo("{\"approved\":true}");
        assertThatThrownBy(() -> engine.completeWait(token, Map.of("undeclared", true)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("exact Wait output contract");
        assertThat(store.completionCount.get()).isOne();
    }

    @Test
    void rejectsAmbiguousTopLevelWaitResultBeforeCompletion() {
        CapturingStore store = new CapturingStore();
        Map<String, Object> ambiguous = new IdentityHashMap<>();
        ambiguous.put(new String("approved"), null);
        ambiguous.put(new String("approved"), true);
        try (DefaultDurableProcessEngine engine = engine(store, null)) {
            WaitToken token = new WaitToken("duplicate-result-token");
            assertThatThrownBy(() -> engine.completeWait(RUN_ID, token, ambiguous))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("result contains duplicate key: approved");
            assertThat(store.completion.get()).isNull();
            assertThat(store.completionCount.get()).isZero();
            assertThat(engine.completeWait(RUN_ID, token, Map.of("approved", true)).runId()).isEqualTo(RUN_ID);
            assertThat(store.completionCount.get()).isOne();
        }
    }

    @Test
    void runBoundWaitRejectsForeignTokenBeforeLoadingItsSerializerOrMutatingStore() {
        CapturingStore store = new CapturingStore(false);
        try (DefaultDurableProcessEngine engine = engine(store, null)) {
            assertThatThrownBy(() -> engine.completeWait(ProcessRunId.random(), new WaitToken("foreign"),
                    Map.of("undeclared", new Object())))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.INVALID_WAIT_TOKEN));
            assertThat(store.completion.get()).isNull();
            assertThat(store.completionCount.get()).isZero();
        }
    }

    @Test
    void runBoundWaitPreservesTypedValidationAndEngineLifecycle() {
        CapturingStore store = new CapturingStore();
        DefaultDurableProcessEngine engine = engine(store, null);
        WaitToken token = new WaitToken("bound-wait-token");
        assertThat(engine.completeWait(RUN_ID, token, Map.of("approved", true)).runId()).isEqualTo(RUN_ID);
        assertThat(store.completion.get().runId()).isEqualTo(RUN_ID);
        assertThatThrownBy(() -> engine.completeWait(RUN_ID, token, Map.of("undeclared", true)))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(store.completionCount.get()).isOne();
        engine.close();
        assertThatThrownBy(() -> engine.completeWait(RUN_ID, token, Map.of("approved", true)))
            .isInstanceOf(IllegalStateException.class);
        assertThat(store.completionCount.get()).isOne();
    }

    @Test
    void completeWaitCanonicalizesPojoMapPropertiesBeforeStoreMutation() {
        CapturingStore store = waitStore(WaitAnswer.class.getName());
        DefaultDurableProcessEngine engine = engine(store, null);
        WaitToken token = new WaitToken("canonical-wait-token");
        Map<String, String> properties = Map.of("a", "first", "z", "last");
        Map<String, String> reversed = new TreeMap<>(Comparator.reverseOrder());
        reversed.putAll(properties);

        engine.completeWait(token, Map.of("approved", new WaitAnswer(properties)));
        byte[] first = store.completion.get().result().bytes();
        engine.completeWait(token, Map.of("approved", new WaitAnswer(reversed)));

        assertThat(store.completion.get().result().bytes()).isEqualTo(first);
        assertThat(store.completionCount.get()).isEqualTo(2);

        engine.completeWait(token, Map.of("approved", new WaitAnswer(Map.of("a", "changed", "z", "last"))));
        assertThat(store.completion.get().result().bytes()).isNotEqualTo(first);
    }

    @Test
    void completeWaitRejectsWrongContainerValueTypesBeforeStoreMutation() {
        CapturingStore store = waitStore("java.util.Map&lt;java.lang.String,java.lang.Double&gt;");
        DefaultDurableProcessEngine engine = engine(store, null);
        WaitToken token = new WaitToken("typed-wait-token");

        assertThatThrownBy(() -> engine.completeWait(token, Map.of("approved", Map.of("count", 1))))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(store.completionCount.get()).isZero();

        engine.completeWait(token, Map.of("approved", Map.of("count", 1.0)));
        assertThat(new String(store.completion.get().result().payload(), StandardCharsets.UTF_8))
            .isEqualTo("{\"approved\":{\"count\":1.0}}");
        assertThat(store.completionCount.get()).isOne();
    }

    private static CapturingStore waitStore(String type) {
        CapturingStore store = new CapturingStore(false);
        byte[] definition = new String(DEFINITION, StandardCharsets.UTF_8)
            .replace("java.lang.Boolean", type)
            .getBytes(StandardCharsets.UTF_8);
        store.process.set(storedProcess(definition));
        return store;
    }

    private static DurableStore.StoredProcess storedProcess(byte[] definition) {
        String digest = ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, VERSION.code(), definition);
        return new DurableStore.StoredProcess(DurableProcessIdentity.fromDefinitionDigest(digest), VERSION.code(),
                ProcessModelType.TBBPM, definition, digest, NOW);
    }

    public record WaitAnswer(Map<String, String> properties) {}

    @Test
    void getRunResultDistinguishesMissingActiveAndSucceededRuns() {
        CapturingStore store = new CapturingStore();
        DefaultDurableProcessEngine engine = engine(store, null);

        assertThat(engine.getRunResult(RUN_ID)).isInstanceOf(ProcessRunResult.NotFound.class);

        store.result.set(
                new DurableStore.RunResultProjection(RUN_ID, PROCESS, ProcessRunStatus.RUNNABLE, null, null, null, null,
                        null));
        assertThat(engine.getRunResult(RUN_ID))
            .isEqualTo(
                    new ProcessRunResult.NotCompleted(RUN_ID, VERSION.namespace(), "approval", VERSION,
                            ProcessRunStatus.RUNNABLE));

        store.result.set(
                new DurableStore.RunResultProjection(RUN_ID, PROCESS, ProcessRunStatus.SUCCEEDED,
                        new DurableStore.Envelope("{\"result\":\"accepted\"}".getBytes(StandardCharsets.UTF_8)), null,
                        null, NOW, store.process.get()));
        assertThat(engine.getRunResult(RUN_ID))
            .isInstanceOfSatisfying(ProcessRunResult.Succeeded.class, succeeded -> assertThat(succeeded.output())
                .containsEntry("result", "accepted"));
    }

    @Test
    void committedResultRemainsReadableAfterAnUnrelatedInputTypeDisappears() {
        CapturingStore store = new CapturingStore();
        byte[] definition = ("""
            <bpm code="approval">
              <var name="request" dataType="%s" inOutType="param"/>
              <var name="result" dataType="java.lang.String" inOutType="return"/>
              <start id="start"><transition to="end"/></start><end id="end"/>
            </bpm>
            """)
            .formatted(RetiredRequest.class.getName())
            .getBytes(StandardCharsets.UTF_8);
        store.process.set(storedProcess(definition));
        try (DefaultDurableProcessEngine previous = engine(store, null)) {
            // This is a valid admitted definition while the original deployment's DTO exists.
            assertThat(previous.getProcessRuntimeManager().loadRuntime(store.process.get().processId())).isNotNull();
        }
        store.result.set(
                new DurableStore.RunResultProjection(RUN_ID, store.runProcess(), ProcessRunStatus.SUCCEEDED,
                        new DurableStore.Envelope("{\"result\":\"committed\"}".getBytes(StandardCharsets.UTF_8)), null,
                        null, NOW, store.process.get()));
        ClassLoader withoutRequest = new ClassLoader(getClass().getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.equals(RetiredRequest.class.getName())) {
                    throw new ClassNotFoundException("Retired non-return DTO");
                }
                return super.loadClass(name, resolve);
            }
        };
        try (DefaultDurableProcessEngine current =
                engine(store, null, DurableVersionDefinitionSource.empty(), withoutRequest)) {
            assertThat(current.getRunResult(RUN_ID))
                .isInstanceOfSatisfying(ProcessRunResult.Succeeded.class, result -> assertThat(result.output())
                    .containsExactly(Map.entry("result", "committed")));
            assertThatThrownBy(() -> current
                .getProcessRuntimeManager()
                .loadValueSerializer(store.process.get().processId()))
                .isInstanceOf(RuntimeException.class);
            assertThat(current.getRuntimeCache().size()).isZero();
        }
    }

    @Test
    void invalidStoredResultIsAServerFailureAndNeverACallerPayloadError() {
        CapturingStore store = new CapturingStore();
        try (DefaultDurableProcessEngine engine = engine(store, null)) {
            for (String json :
                    List.of("{", "{}", "{\"approved\":true}", "{\"result\":12}",
                            "{\"result\":\"first\",\"result\":\"second\"}")) {
                store.result.set(
                        new DurableStore.RunResultProjection(RUN_ID, PROCESS, ProcessRunStatus.SUCCEEDED,
                                new DurableStore.Envelope(json.getBytes(StandardCharsets.UTF_8)), null, null, NOW,
                                store.process.get()));
                assertThatThrownBy(() -> engine.getRunResult(RUN_ID))
                    .as("stored result %s", json)
                    .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                        .isEqualTo(DurableErrorCode.INTERNAL_ERROR));
            }
        }
    }

    public record RetiredRequest(String accountId) {}

    @Test
    void invalidStoredProjectionIsAServerFailureWhileStoreAvailabilityAndVmErrorsKeepTheirMeaning() {
        CapturingStore store = new CapturingStore();
        try (DefaultDurableProcessEngine engine = engine(store, null)) {
            store.resultFailure.set(new IllegalArgumentException("Corrupt stored envelope"));
            assertThatThrownBy(() -> engine.getRunResult(RUN_ID))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.INTERNAL_ERROR));
            DurableProcessException unavailable =
                    DurableProcessException.of(DurableErrorCode.STORE_UNAVAILABLE, "Database is offline");
            store.resultFailure.set(unavailable);
            assertThatThrownBy(() -> engine.getRunResult(RUN_ID)).isSameAs(unavailable);
            OutOfMemoryError vmFailure = new OutOfMemoryError("Synthetic VM error");
            store.resultFailure.set(vmFailure);
            assertThatThrownBy(() -> engine.getRunResult(RUN_ID)).isSameAs(vmFailure);
        }
    }

    @Test
    void committedResultUsesItsAtomicDefinitionSnapshotAfterRetentionDeletesTheDefinition() {
        CapturingStore store = new CapturingStore();
        store.result.set(
                new DurableStore.RunResultProjection(RUN_ID, PROCESS, ProcessRunStatus.SUCCEEDED,
                        new DurableStore.Envelope("{\"result\":\"committed\"}".getBytes(StandardCharsets.UTF_8)), null,
                        null, NOW, store.process.get()));
        // The query has its snapshot, but a concurrent purge has removed the catalog row.
        store.process.set(null);
        try (DefaultDurableProcessEngine engine = engine(store, null, DurableVersionDefinitionSource.empty())) {
            assertThat(engine.getRunResult(RUN_ID))
                .isInstanceOfSatisfying(ProcessRunResult.Succeeded.class, result -> assertThat(result.output())
                    .containsExactly(Map.entry("result", "committed")));
            assertThat(engine.getRuntimeCache().size()).isZero();
        }
    }

    @Test
    void completedResultCanBeReadWithoutItsScriptExecutionCapability() {
        CapturingStore store = new CapturingStore();
        byte[] definition = """
            <bpm code="approval">
              <var name="result" dataType="java.lang.String" inOutType="return"/>
              <start id="start"><transition to="script"/></start>
              <scriptTask id="script">
                <action type="script" execution="replayable" language="unavailable-language">
                  <output dataType="java.lang.String" target="result"/>
                  <code>application-specific script</code>
                </action>
                <transition to="end"/>
              </scriptTask>
              <end id="end"/>
            </bpm>
            """
            .getBytes(StandardCharsets.UTF_8);
        store.process.set(storedProcess(definition));
        store.result.set(
                new DurableStore.RunResultProjection(RUN_ID, store.runProcess(), ProcessRunStatus.SUCCEEDED,
                        new DurableStore.Envelope("{\"result\":\"committed\"}".getBytes(StandardCharsets.UTF_8)), null,
                        null, NOW, store.process.get()));

        try (DefaultDurableProcessEngine engine = engine(store, null)) {
            assertThat(engine.getRunResult(RUN_ID))
                .isInstanceOfSatisfying(ProcessRunResult.Succeeded.class, succeeded -> assertThat(succeeded.output())
                    .containsEntry("result", "committed"));
            assertThat(engine.getRuntimeCache().size()).isZero();
            assertThatThrownBy(() -> engine.getProcessRuntimeManager().loadRuntime(store.process.get().processId()))
                .isInstanceOf(DurableProcessException.class);
        }
    }

    @Test
    void ordinaryRetryUsesTheFirstBindingAfterTheVersionSourceAndEnginePolicyChange() {
        CapturingStore store = new CapturingStore();
        try (DefaultDurableProcessEngine first = engine(store, null)) {
            first.start(RUN_ID, VERSION, Map.of("approved", true));
        }
        DurableStore.NewRun retained = store.started.get();
        try (DefaultDurableProcessEngine retry = engine(store, null, DurableVersionDefinitionSource.empty(),
                getClass().getClassLoader(), ProcessStopPolicy.boundedDrain(Duration.ofSeconds(2), "application-policy"))) {
            assertThat(retry.start(RUN_ID, VERSION, Map.of("approved", true)).runId()).isEqualTo(RUN_ID);
            assertThat(retry.getRuntimeCache().size()).isZero();
        }
        assertThat(store.started.get()).isSameAs(retained);
        assertThat(store.starts).hasValue(1);
    }

    @Test
    void aliasDigestPreservesThePreviousSortedJsonEncoding() {
        var routing = new AliasRoutingOptions("cohort-🟠", Map.of("team", "买家", "site", "x\n\"y", "Ω", "z"));
        byte[] previous =
                new DurableKernelJsonCodec()
            .encode(Map.of("key", routing.routingKey(), "attributes", routing.attributes()));
        assertThat(DurableCreationIntent.selector(ALIAS, routing))
            .containsEntry("routingDigest",
                    DurableDigests.sha256Fields("compileflow.ordinary-start.alias-routing/v1",
                            Sha256.hexDigest(previous)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"@class", "@type", "$type"})
    void routingAttributeNamesDoNotBecomeKernelJsonKeys(String name) {
        CapturingStore store = new CapturingStore();
        AliasAdmission aliases =
                new AliasAdmission(alias -> Optional.of(new DurableAliasState(alias, VERSION, null, 0, 7)));
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put(name, "retail");
        attributes.put("region", "eu");
        try (DefaultDurableProcessEngine first = engine(store, aliases)) {
            first.start(RUN_ID, ALIAS, Map.of(), new AliasRoutingOptions("customer", attributes));
        }
        byte[] fact = store.started.get().admissionFact().payload();
        assertThat(new String(fact, StandardCharsets.UTF_8)).doesNotContain(name, "retail");
        assertThatThrownBy(() -> new DurableKernelJsonCodec().encode(attributes)).isInstanceOf(
                IllegalArgumentException.class);
        attributes.remove(name);
        attributes.put(name, "retail");
        try (DefaultDurableProcessEngine retry = engine(store, null, DurableVersionDefinitionSource.empty())) {
            assertThat(retry.start(RUN_ID, ALIAS, Map.of(), new AliasRoutingOptions("customer", attributes)).runId())
                .isEqualTo(RUN_ID);
            attributes.put(name, "business");
            assertThatThrownBy(() -> retry.start(RUN_ID, ALIAS, Map.of(),
                    new AliasRoutingOptions("customer", attributes)))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.RUN_ALREADY_EXISTS));
        }
        assertThat(store.starts).hasValue(1);
    }

    @Test
    void aliasRetryKeepsOriginalSelectionAfterDeletionAndNormalizesDefaultRouting() {
        CapturingStore store = new CapturingStore();
        AtomicInteger resolutions = new AtomicInteger();
        AliasAdmission aliases = new AliasAdmission(alias -> {
            resolutions.incrementAndGet();
            return Optional.of(new DurableAliasState(alias, VERSION, null, 0, 7));
        });
        try (DefaultDurableProcessEngine first = engine(store, aliases)) {
            first.start(RUN_ID, ALIAS, Map.of(), new AliasRoutingOptions(null, Map.of("team", "one", "site", "two")));
        }
        DurableStore.Envelope firstFact = store.started.get().admissionFact();
        Map<String, String> reordered = new LinkedHashMap<>();
        reordered.put("site", "two");
        reordered.put("team", "one");
        try (DefaultDurableProcessEngine retry = engine(store, null, DurableVersionDefinitionSource.empty())) {
            assertThat(retry
                .start(RUN_ID, ALIAS, null, new AliasRoutingOptions(RUN_ID.value(), reordered))
                .processVersion())
                .isEqualTo(VERSION);
            assertThatThrownBy(() -> retry.start(RUN_ID, ALIAS, Map.of(),
                    new AliasRoutingOptions("different", reordered)))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.RUN_ALREADY_EXISTS));
        }
        assertThat(resolutions).hasValue(1);
        assertThat(store.started.get().admissionFact()).isSameAs(firstFact);
        assertThat(new DurableKernelJsonCodec().decode(firstFact.payload()))
            .containsEntry("aliasRevision", 7)
            .containsEntry("processVersion", VERSION.version());
        assertThat(store.starts).hasValue(1);
    }

    @Test
    void classpathRetryUsesItsNormalizedOriginalSelectorAfterTheResourceDisappears(@TempDir Path directory)
            throws Exception {
        Path resource = directory.resolve("flows/approval.bpm");
        Files.createDirectories(resource.getParent());
        Files.write(resource, DEFINITION);
        CapturingStore store = new CapturingStore(false);
        try (URLClassLoader loader =
                new URLClassLoader(new URL[] {directory.toUri().toURL()}, getClass().getClassLoader());
                DefaultDurableProcessEngine first = engine(store, null, DurableVersionDefinitionSource.empty(), loader)) {
            first.start(OTHER_RUN_ID,
                    ProcessDefinition.classpath(ProcessModelType.TBBPM, "approval", "/flows/./approval.bpm"),
                    Map.of("approved", true));
        }
        Files.delete(resource);
        try (DefaultDurableProcessEngine retry = engine(store, null, DurableVersionDefinitionSource.empty())) {
            assertThat(retry
                .start(OTHER_RUN_ID,
                        ProcessDefinition.classpath(ProcessModelType.TBBPM, "approval", "flows/approval.bpm"),
                        Map.of("approved", true))
                .runId())
                .isEqualTo(OTHER_RUN_ID);
            assertThatThrownBy(() -> retry.start(OTHER_RUN_ID,
                    ProcessDefinition.classpath(ProcessModelType.TBBPM, "approval", "other/approval.bpm"),
                    Map.of("approved", true)))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.RUN_ALREADY_EXISTS));
        }
    }

    @Test
    void inlineRetryRequiresTheExactOriginalDefinitionDigest() {
        CapturingStore store = new CapturingStore(false);
        ProcessDefinition definition =
                ProcessDefinition.inline(ProcessModelType.TBBPM, "approval",
                        new String(DEFINITION, StandardCharsets.UTF_8));
        try (DefaultDurableProcessEngine engine = engine(store, null)) {
            engine.start(OTHER_RUN_ID, definition, Map.of());
            assertThat(engine.start(OTHER_RUN_ID, definition, Map.of()).runId()).isEqualTo(OTHER_RUN_ID);
            assertThatThrownBy(() -> engine.start(OTHER_RUN_ID,
                    ProcessDefinition.inline(ProcessModelType.TBBPM, "approval",
                            ((ProcessDefinition.Inline) definition).content() + "\n"), Map.of()))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.RUN_ALREADY_EXISTS));
        }
    }

    @Test
    void existingRunDistinguishesAbsentNullChangedAndIllTypedInputsUnderItsFirstSchema() {
        CapturingStore store = new CapturingStore();
        try (DefaultDurableProcessEngine engine = engine(store, null)) {
            engine.start(RUN_ID, VERSION, null);
            assertThat(engine.start(RUN_ID, VERSION, Map.of()).runId()).isEqualTo(RUN_ID);
            Map<String, Object> explicitNull = new LinkedHashMap<>();
            explicitNull.put("approved", null);
            for (Map<String, ?> changed : List.of(explicitNull, Map.of("approved", true))) {
                assertThatThrownBy(() -> engine.start(RUN_ID, VERSION, changed))
                    .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                        .isEqualTo(DurableErrorCode.RUN_ALREADY_EXISTS));
            }
            assertThatThrownBy(() -> engine.start(RUN_ID, VERSION, Map.of("approved", "true")))
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(DurableProcessException.class);
            assertThat(store.starts).hasValue(1);
        }
    }

    @Test
    void concurrentWinnerOverridesFailedCurrentResolutionAndUnknownCommitIsReadFresh() {
        CapturingStore store = new CapturingStore();
        try (DefaultDurableProcessEngine first = engine(store, null)) {
            first.start(RUN_ID, VERSION, Map.of("approved", true));
        }
        DurableStore.NewRun winner = store.started.getAndSet(null);
        DurableVersionDefinitionSource race = ignored -> {
            store.started.set(winner);
            return Optional.empty();
        };
        try (DefaultDurableProcessEngine loser = engine(store, null, race)) {
            assertThat(loser.start(RUN_ID, VERSION, Map.of("approved", true)).runId()).isEqualTo(RUN_ID);
        }
        assertThat(store.starts).hasValue(1);
        store.started.set(null);
        store.startFailure.set(DurableProcessException.of(DurableErrorCode.STORE_UNAVAILABLE, "Lost commit reply"));
        try (DefaultDurableProcessEngine retried = engine(store, null)) {
            assertThat(retried.start(RUN_ID, VERSION, Map.of("approved", true)).runId()).isEqualTo(RUN_ID);
        }
        assertThat(store.starts).hasValue(2);
    }

    @Test
    void preparedRunsWithoutCreationEvidenceRejectOrdinaryStartRetry() {
        CapturingStore store = new CapturingStore();
        try (DefaultDurableProcessEngine engine = engine(store, null)) {
            DurableStore.NewRun staged = engine.prepareStart(RUN_ID,
                    ProcessDefinition.inline(ProcessModelType.TBBPM, VERSION.code(),
                            new String(DEFINITION, StandardCharsets.UTF_8)), Map.of());
            assertThat(staged.admissionFact()).isNull();
            store.started.set(staged);
            assertThatThrownBy(() -> engine.start(RUN_ID, VERSION, Map.of()))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.RUN_ALREADY_EXISTS));
        }
    }

    @Test
    void corruptCreationEvidenceAndWrongStoredIdentityNeverBecomeIntentConflicts() {
        CapturingStore store = new CapturingStore();
        try (DefaultDurableProcessEngine engine = engine(store, null)) {
            engine.start(RUN_ID, VERSION, Map.of());
            DurableStore.NewRun admitted = store.started.get();
            store.started.set(
                    new DurableStore.NewRun(admitted.runId(), admitted.rootProcess(), admitted.recoveryProcessIds(),
                            admitted.continuation(),
                            new DurableStore.Envelope(new DurableKernelJsonCodec().encode(Map.of("creation", "broken"))),
                            admitted.stopPolicy()));
            assertThatThrownBy(() -> engine.start(RUN_ID, VERSION, Map.of()))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.INTERNAL_ERROR));
            store.creationFailure.set(new IllegalArgumentException("Corrupt projection"));
            assertThatThrownBy(() -> engine.start(RUN_ID, VERSION, Map.of()))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.INTERNAL_ERROR));
        }
    }

    @Test
    void contradictoryCreationSelectorIsCorruptEvidenceRatherThanAnIntentConflict() {
        CapturingStore store = new CapturingStore();
        DurableKernelJsonCodec codec = new DurableKernelJsonCodec();
        try (DefaultDurableProcessEngine engine = engine(store, null)) {
            engine.start(RUN_ID, VERSION, Map.of());
            DurableStore.NewRun admitted = store.started.get();
            Map<?, ?> evidence = (Map<?, ?>) codec.decode(admitted.admissionFact().payload()).get("creation");
            String inputDigest = (String) evidence.get("inputDigest");
            for (Map<String, Object> selector :
                    List.of(DurableCreationIntent.selector(ProcessRef.version(VERSION.namespace(), VERSION.code(),
                                    "other")),
                            DurableCreationIntent.selector(ProcessRef.version(VERSION.namespace(), "other",
                                    VERSION.version())),
                            Map.<String, Object>of("kind", "VERSION", "namespace", VERSION.namespace(), "code",
                                    VERSION.code(), "version", " invalid "),
                            DurableCreationIntent.selector(ProcessDefinition.inline(ProcessModelType.TBBPM,
                                    VERSION.code(), new String(DEFINITION, StandardCharsets.UTF_8))))) {
                var corrupt = new DurableStore.Envelope(codec.encode(Map.of("creation",
                        Map.of("format", 1, "selector", selector, "inputDigest", inputDigest))));
                store.started.set(
                        new DurableStore.NewRun(admitted.runId(), admitted.rootProcess(), admitted.recoveryProcessIds(),
                                admitted.continuation(), corrupt, admitted.stopPolicy()));
                assertThatThrownBy(() -> engine.start(RUN_ID, VERSION, Map.of()))
                    .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                        .isEqualTo(DurableErrorCode.INTERNAL_ERROR));
            }
            store.started.set(admitted);
            assertThat(engine.start(RUN_ID, VERSION, Map.of()).runId()).isEqualTo(RUN_ID);
            assertThat(store.starts).hasValue(1);
        }
    }

    @Test
    void contradictoryAliasAttributionIsRejectedEvenForAnIdenticalRetry() {
        CapturingStore store = new CapturingStore();
        AliasAdmission aliases =
                new AliasAdmission(alias -> Optional.of(new DurableAliasState(alias, VERSION, null, 0, 7)));
        DurableKernelJsonCodec codec = new DurableKernelJsonCodec();
        try (DefaultDurableProcessEngine engine = engine(store, aliases)) {
            engine.start(RUN_ID, ALIAS, Map.of());
            DurableStore.NewRun admitted = store.started.get();
            Map<String, Object> original = codec.decode(admitted.admissionFact().payload());
            for (String field : List.of("alias", "processVersion")) {
                Map<String, Object> fact = new LinkedHashMap<>(original);
                fact.put(field, "different");
                store.started.set(
                        new DurableStore.NewRun(admitted.runId(), admitted.rootProcess(), admitted.recoveryProcessIds(),
                                admitted.continuation(), new DurableStore.Envelope(codec.encode(fact)),
                                admitted.stopPolicy()));
                assertThatThrownBy(() -> engine.start(RUN_ID, ALIAS, Map.of()))
                    .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                        .isEqualTo(DurableErrorCode.INTERNAL_ERROR));
            }
            store.started.set(admitted);
            assertThat(engine.start(RUN_ID, ALIAS, Map.of()).processVersion()).isEqualTo(VERSION);
            assertThat(store.starts).hasValue(1);
        }
    }

    @Test
    void contradictoryDirectDefinitionDigestIsRejectedEvenForAnIdenticalRetry() {
        CapturingStore store = new CapturingStore(false);
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, VERSION.code(),
                new String(DEFINITION, StandardCharsets.UTF_8));
        DurableKernelJsonCodec codec = new DurableKernelJsonCodec();
        try (DefaultDurableProcessEngine engine = engine(store, null)) {
            engine.start(OTHER_RUN_ID, definition, Map.of());
            DurableStore.NewRun admitted = store.started.get();
            Map<?, ?> evidence = (Map<?, ?>) codec.decode(admitted.admissionFact().payload()).get("creation");
            Map<String, Object> selector = new LinkedHashMap<>(DurableCreationIntent.selector(definition));
            selector.put("definitionDigest", "0".repeat(64));
            var corrupt = new DurableStore.Envelope(codec.encode(Map.of("creation",
                    Map.of("format", 1, "selector", selector, "inputDigest", evidence.get("inputDigest")))));
            store.started.set(
                    new DurableStore.NewRun(admitted.runId(), admitted.rootProcess(), admitted.recoveryProcessIds(),
                            admitted.continuation(), corrupt, admitted.stopPolicy()));
            assertThatThrownBy(() -> engine.start(OTHER_RUN_ID, definition, Map.of()))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.INTERNAL_ERROR));
            store.started.set(admitted);
            assertThat(engine.start(OTHER_RUN_ID, definition, Map.of()).runId()).isEqualTo(OTHER_RUN_ID);
        }
    }

    @Test
    void retryLoadsOnlyTheFirstInputSchemaIncludingForJsonRequests() {
        CapturingStore store = new CapturingStore(false);
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "approval",
                """
                <bpm code="approval">
                  <var name="approved" dataType="java.lang.Boolean" inOutType="param"/>
                  <var name="retired" dataType="%s" inOutType="inner"/>
                  <start id="start"><transition to="end"/></start><end id="end"/>
                </bpm>
                """
                    .formatted(RetiredRequest.class.getName()));
        try (DefaultDurableProcessEngine first = engine(store, null)) {
            first.start(OTHER_RUN_ID, definition, Map.of("approved", true));
        }
        ClassLoader withoutLocal = withoutClass(RetiredRequest.class);
        try (DefaultDurableProcessEngine retry =
                engine(store, null, DurableVersionDefinitionSource.empty(), withoutLocal)) {
            assertThat(retry.start(OTHER_RUN_ID, definition, Map.of("approved", true)).runId()).isEqualTo(OTHER_RUN_ID);
            assertThat(retry
                .startJson(OTHER_RUN_ID, definition, "{\"params\":{\"approved\":true}}"
                            .getBytes(StandardCharsets.UTF_8))
                .runId())
                .isEqualTo(OTHER_RUN_ID);
            assertThat(retry.getRuntimeCache().size()).isZero();
            assertThatThrownBy(() -> retry
                .getProcessRuntimeManager()
                .loadValueSerializer(store.process.get().processId()))
                .isInstanceOf(RuntimeException.class);
        }
    }

    @Test
    void missingFirstInputCodecIsAnExplicitVerificationFailure() {
        CapturingStore store = new CapturingStore(false);
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "approval",
                """
                <bpm code="approval"><var name="request" dataType="%s" inOutType="param"/>
                  <start id="start"><transition to="end"/></start><end id="end"/>
                </bpm>
                """
                    .formatted(RetiredRequest.class.getName()));
        try (DefaultDurableProcessEngine first = engine(store, null)) {
            first.start(OTHER_RUN_ID, definition, Map.of());
        }
        try (DefaultDurableProcessEngine retry =
                engine(store, null, DurableVersionDefinitionSource.empty(), withoutClass(RetiredRequest.class))) {
            assertThatThrownBy(() -> retry.start(OTHER_RUN_ID, definition, Map.of()))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.UNSUPPORTED_PROCESS));
        }
    }

    @Test
    void oneCanonicalInputSnapshotFeedsBothCreationIdentityAndInitialContinuation() {
        CapturingStore store = new CapturingStore(false);
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "approval",
                """
                <bpm code="approval">
                  <var name="request" dataType="%s" inOutType="param"/>
                  <var name="amount" dataType="java.math.BigDecimal" inOutType="param"/>
                  <var name="signed" dataType="java.lang.Double" inOutType="param"/>
                  <start id="start"><transition to="end"/></start><end id="end"/>
                </bpm>
                """
                    .formatted(ReadOnceRequest.class.getName()));
        ReadOnceRequest request = new ReadOnceRequest();
        request.setValue(7);
        BigDecimal amount = new BigDecimal("1.2345678901234567890000");
        try (DefaultDurableProcessEngine engine = engine(store, null)) {
            engine.start(OTHER_RUN_ID, definition, Map.of("request", request, "amount", amount, "signed", -0.0d));
            assertThat(request.reads).isOne();
            var decoded = new RunContinuationCodec()
                .decode(store.started.get().continuation().payload(), store.started.get().rootProcess().processId(),
                        engine.getProcessRuntimeManager()::loadValueSerializer);
            Map<String, Object> variables = decoded.invocations().get(0).continuation().variables();
            assertThat(((ReadOnceRequest) variables.get("request")).getValue()).isEqualTo(7);
            assertThat((BigDecimal) variables.get("amount")).isEqualTo(amount);
            assertThat(Double.doubleToRawLongBits((Double) variables.get("signed"))).isEqualTo(Double.doubleToRawLongBits(
                    -0.0d));
            Map<String, Object> reordered = new LinkedHashMap<>();
            reordered.put("signed", -0.0d);
            reordered.put("amount", amount);
            ReadOnceRequest same = new ReadOnceRequest();
            same.setValue(7);
            reordered.put("request", same);
            assertThat(engine.start(OTHER_RUN_ID, definition, reordered).runId()).isEqualTo(OTHER_RUN_ID);
            assertThat(same.reads).isOne();
            reordered.put("amount", amount.setScale(amount.scale() + 1));
            ReadOnceRequest unchanged = new ReadOnceRequest();
            unchanged.setValue(7);
            reordered.put("request", unchanged);
            assertThatThrownBy(() -> engine.start(OTHER_RUN_ID, definition, reordered))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.RUN_ALREADY_EXISTS));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void committedStoreResultsSurviveALocalNotificationFailure(boolean diagnosticsFail) {
        CapturingStore store = new CapturingStore();
        DurableWorkerCoordinator workers = Mockito.mock(DurableWorkerCoordinator.class);
        Mockito.doThrow(new java.util.concurrent.RejectedExecutionException("scheduler stopped")).when(workers).signalWork();
        try (DefaultDurableProcessEngine engine = engine(store, null, DurableVersionDefinitionSource.empty(),
                getClass().getClassLoader(), ProcessStopPolicy.waitConfirmed(), workers)) {
            ProcessDefinition definition =
                    ProcessDefinition.inline(ProcessModelType.TBBPM, "approval",
                            new String(DEFINITION, StandardCharsets.UTF_8));

            try (var logging = Mockito.mockStatic(LoggerFactory.class, Mockito.CALLS_REAL_METHODS)) {
                if (diagnosticsFail) {
                    logging
                        .when(() -> LoggerFactory.getLogger(DefaultDurableProcessEngine.class))
                        .thenThrow(new IllegalStateException("diagnostics unavailable"));
                }
                assertThat(engine.start(OTHER_RUN_ID, definition, Map.of()).runId()).isEqualTo(OTHER_RUN_ID);
                assertThat(engine.completeWait(new WaitToken("original-wait"), Map.of("approved", true)).runId()).isEqualTo(
                        RUN_ID);
                Object originalOutcome = new Object();
                assertThat(engine.withAdmissionTransaction(() -> originalOutcome)).isSameAs(originalOutcome);
            }

            assertThat(store.starts).hasValue(1);
            assertThat(store.completionCount).hasValue(1);
            Mockito.verify(workers, Mockito.times(3)).signalWork();
        }
    }

    @Test
    void preparationNeverNotifiesBeforeTheProviderFinishesItsTransactionScope() throws Exception {
        CapturingStore store = new CapturingStore();
        DurableWorkerCoordinator workers = Mockito.mock(DurableWorkerCoordinator.class);
        try (DefaultDurableProcessEngine engine = engine(store, null, DurableVersionDefinitionSource.empty(),
                getClass().getClassLoader(), ProcessStopPolicy.waitConfirmed(), workers)) {
            ProcessDefinition definition =
                    ProcessDefinition.inline(ProcessModelType.TBBPM, "approval",
                            new String(DEFINITION, StandardCharsets.UTF_8));
            DurableStore.NewRun prepared = engine.prepareStart(RUN_ID, definition, Map.of());
            engine.stagePreparedStart(prepared, ignored -> store.view());
            Mockito.verify(workers, Mockito.never()).signalWork();
            // Opaque provider outcomes include rollback and UNKNOWN. A hint cannot reinterpret either.
            Object outcome = new Object();
            assertThat(engine.withAdmissionTransaction(() -> {
                Mockito.verify(workers, Mockito.never()).signalWork();
                return outcome;
            })).isSameAs(outcome);
            Mockito.verify(workers).signalWork();

            IllegalStateException failure = new IllegalStateException("provider did not return");
            assertThatThrownBy(() -> engine.withAdmissionTransaction(() -> {
                throw failure;
            })).isSameAs(failure);
            Mockito.verify(workers).signalWork();
        }
    }

    private ClassLoader withoutClass(Class<?> hidden) {
        return new ClassLoader(getClass().getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.equals(hidden.getName())) {
                    throw new ClassNotFoundException("Removed application class");
                }
                return super.loadClass(name, resolve);
            }
        };
    }

    public static final class ReadOnceRequest {
        private int value;
        private int reads;

        public int getValue() {
            return value + reads++;
        }

        public void setValue(int value) {
            this.value = value;
        }
    }

    private DefaultDurableProcessEngine engine(CapturingStore store, AliasAdmission aliasAdmission) {
        DurableVersionDefinitionSource versionSource =
                version -> version.equals(VERSION)
                ? Optional.of(
                        new DurableVersionDefinitionSource.VersionDefinition(ProcessDefinition.inline(ProcessModelType.TBBPM,
                                version.code(), new String(DEFINITION, StandardCharsets.UTF_8))))
                : Optional.empty();
        return engine(store, aliasAdmission, versionSource);
    }

    private DefaultDurableProcessEngine engine(CapturingStore store, AliasAdmission aliasAdmission,
            DurableVersionDefinitionSource versionSource) {
        return engine(store, aliasAdmission, versionSource, getClass().getClassLoader());
    }

    private DefaultDurableProcessEngine engine(CapturingStore store, AliasAdmission aliasAdmission,
            DurableVersionDefinitionSource versionSource, ClassLoader classLoader) {
        return engine(store, aliasAdmission, versionSource, classLoader, ProcessStopPolicy.waitConfirmed());
    }

    private DefaultDurableProcessEngine engine(CapturingStore store, AliasAdmission aliasAdmission,
            DurableVersionDefinitionSource versionSource, ClassLoader classLoader, ProcessStopPolicy stopPolicy) {
        return engine(store, aliasAdmission, versionSource, classLoader, stopPolicy, null);
    }

    private DefaultDurableProcessEngine engine(CapturingStore store, AliasAdmission aliasAdmission,
            DurableVersionDefinitionSource versionSource, ClassLoader classLoader, ProcessStopPolicy stopPolicy,
            DurableWorkerCoordinator workers) {
        InMemoryDurableProcessRuntimeCache cache = new InMemoryDurableProcessRuntimeCache();
        DurableProcessRuntimeManager processManager = new DurableProcessRuntimeManager(store.proxy(), cache,
                new DurableJavaProgramCompiler(JavaDiagnosticsConfig.defaults()), ProcessDefinitionConfig.defaults(),
                classLoader, 32, versionSource);
        return new DefaultDurableProcessEngine(store.proxy(), processManager, aliasAdmission, cache, null, null, workers,
                new DurableRuntimeMetrics(), false, new ExtensionManager(classLoader), stopPolicy);
    }

    private static final class GrowingInput extends ConcurrentHashMap<String, Object> {
        private static final long serialVersionUID = 1L;
        private final transient CountDownLatch copyStarted = new CountDownLatch(1);
        private final transient CountDownLatch writerFinished = new CountDownLatch(1);

        @Override
        public void forEach(BiConsumer<? super String, ? super Object> action) {
            copyStarted.countDown();
            try {
                if (!writerFinished.await(10, TimeUnit.SECONDS)) {
                    throw new AssertionError("Concurrent input writer did not complete");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Input copy was interrupted", interrupted);
            }
            super.forEach(action);
        }
    }

    private static final class CapturingStore {
        private final AtomicReference<DurableStore.NewRun> started = new AtomicReference<>();
        private final AtomicInteger starts = new AtomicInteger();
        private final AtomicReference<RuntimeException> startFailure = new AtomicReference<>();
        private final AtomicReference<RuntimeException> creationFailure = new AtomicReference<>();
        private final AtomicReference<ProcessRun> startResult = new AtomicReference<>();
        private final AtomicReference<DurableStore.WaitCompletion> completion = new AtomicReference<>();
        private final AtomicInteger completionCount = new AtomicInteger();
        private final AtomicReference<DurableStore.StoredProcess> process = new AtomicReference<>();
        private final AtomicReference<DurableStore.RunResultProjection> result = new AtomicReference<>();
        private final AtomicReference<Throwable> resultFailure = new AtomicReference<>();
        private final DurableStore proxy;

        private CapturingStore() {
            this(true);
        }

        private CapturingStore(boolean registered) {
            if (registered) {
                process.set(
                        new DurableStore.StoredProcess(PROCESS_ID, VERSION.code(), ProcessModelType.TBBPM, DEFINITION,
                                ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, VERSION.code(), DEFINITION), NOW));
            }
            startResult.set(view());
            InvocationHandler handler =
                    (instance, method, arguments) -> switch (method.getName()) {
                case "registerProcess" -> register((DurableStore.ProcessRegistration) arguments[0]);
                case "findProcess" -> Optional.ofNullable(process.get());
                case "findRun" -> Optional
                    .ofNullable(started.get())
                    .filter(value -> value.runId().equals(arguments[0]))
                    .map(value -> view(value.runId(), value.rootProcess()));
                case "findRunCreation" -> {
                    if (creationFailure.get() != null) {
                        throw creationFailure.get();
                    }
                    yield Optional
                        .ofNullable(started.get())
                        .filter(value -> value.runId().equals(arguments[0]))
                        .map(value -> new DurableStore.RunCreation(view(value.runId(), value.rootProcess()),
                                value.rootProcess(), process.get(), value.admissionFact()));
                }
                case "findRunResult" -> {
                    Throwable failure = resultFailure.get();
                    if (failure != null) {
                        throw failure;
                    }
                    yield Optional.ofNullable(result.get());
                }
                case "findWaitTarget" -> Optional.of(
                        new DurableStore.WaitTarget(RUN_ID, runProcess(), runProcess().processId(), "approval",
                                (String) arguments[0]));
                case "start" -> start((DurableStore.NewRun) arguments[0]);
                case "completeWait" -> completeWait((DurableStore.WaitCompletion) arguments[0]);
                case "toString" -> "CapturingDurableStore";
                default -> throw new AssertionError("Unexpected Store call: " + method.getName());
            };
            proxy = (DurableStore) Proxy.newProxyInstance(DurableStore.class.getClassLoader(),
                    new Class<?>[] {DurableStore.class}, handler);
        }

        private DurableStore proxy() {
            return proxy;
        }

        private ProcessRun start(DurableStore.NewRun command) {
            started.set(command);
            starts.incrementAndGet();
            RuntimeException failure = startFailure.getAndSet(null);
            if (failure != null) {
                throw failure;
            }
            ProcessRun configured = startResult.get();
            if (configured.runId().equals(RUN_ID) && !command.runId().equals(RUN_ID)) {
                return view(command.runId(), command.rootProcess());
            }
            return configured;
        }

        private ProcessRun completeWait(DurableStore.WaitCompletion value) {
            completion.set(value);
            completionCount.incrementAndGet();
            return view();
        }

        private DurableStore.StoredProcess register(DurableStore.ProcessRegistration registration) {
            DurableStore.StoredProcess candidate = new DurableStore.StoredProcess(registration.processId(),
                    registration.processCode(), registration.modelType(), registration.definitionBytes(),
                    registration.definitionDigest(), NOW);
            process.compareAndSet(null, candidate);
            return process.get();
        }

        private DurableStore.RunProcess runProcess() {
            DurableStore.StoredProcess definition = process.get();
            return definition == null
                    ? PROCESS
                    : new DurableStore.RunProcess(definition.processId(), VERSION.namespace(), VERSION.code(), VERSION);
        }

        private ProcessRun view() {
            return view(RUN_ID, PROCESS);
        }

        private ProcessRun view(ProcessRunId runId, DurableStore.RunProcess process) {
            return new ProcessRun(runId, process.namespace(), process.processCode(), process.processVersion(),
                    ProcessRunStatus.RUNNABLE, new ProcessRunControl(ProcessRunControlState.ACTIVE, 0),
                    ActiveWorkSummary.NONE, NOW, null, null, null, null, NOW, NOW, null);
        }
    }

    @Test
    void concreteJavaStartRetainsDeclaredContainerTypes() {
        CapturingStore store = new CapturingStore(false);
        try (DefaultDurableProcessEngine engine = engine(store, null)) {
            engine.start(OTHER_RUN_ID, concreteContainerDefinition(), concreteContainerInput());
            assertThat(store.started.get()).isNotNull();
        }
    }

    @Test
    void concreteJsonStartRetainsDeclaredContainerTypes() {
        CapturingStore store = new CapturingStore(false);
        try (DefaultDurableProcessEngine engine = engine(store, null)) {
            DurableProcessEngineFactory
                .createJsonCommands(engine)
                .start(OTHER_RUN_ID, concreteContainerDefinition(),
                        "{\"params\":{\"approved\":[{\"answer\":\"yes\"}]}}".getBytes(StandardCharsets.UTF_8));
            assertThat(store.started.get()).isNotNull();
        }
    }

    @Test
    void concreteWaitRetainsDeclaredContainerTypes() {
        CapturingStore store = waitStore(concreteContainerType());
        try (DefaultDurableProcessEngine engine = engine(store, null)) {
            engine.completeWait(new WaitToken("concrete-wait"), concreteContainerInput());
            assertThat(store.completion.get()).isNotNull();
        }
    }

    @Test
    void concretePreparedStartRetainsDeclaredContainerTypes() {
        CapturingStore store = new CapturingStore(false);
        try (DefaultDurableProcessEngine engine = engine(store, null)) {
            assertThat(engine
                .prepareStart(OTHER_RUN_ID, concreteContainerDefinition(), concreteContainerInput())
                .continuation()
                .payload())
                .isNotEmpty();
        }
    }

    @Test
    void concreteCodecControlAcceptsDeclaredContainerTypes() {
        CapturingStore store = waitStore(concreteContainerType());
        try (DefaultDurableProcessEngine engine = engine(store, null)) {
            var serializer = engine.getProcessRuntimeManager().loadValueSerializer(store.process.get().processId());
            byte[] encoded = serializer.encodeWaitPayload("approval", concreteContainerInput());
            Object decoded = serializer.decodeWaitPayload("approval", encoded).get("approved");
            assertThat(decoded).isInstanceOf(ArrayList.class);
            assertThat(((ArrayList<?>) decoded).get(0)).isInstanceOf(HashMap.class);
        }
    }

    private static String concreteContainerType() {
        return "java.util.ArrayList&lt;java.util.HashMap&lt;java.lang.String,java.lang.String&gt;&gt;";
    }

    private static Map<String, Object> concreteContainerInput() {
        return Map.of("approved", new ArrayList<>(List.of(new HashMap<>(Map.of("answer", "yes")))));
    }

    private static ProcessDefinition concreteContainerDefinition() {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, "approval",
                new String(DEFINITION, StandardCharsets.UTF_8).replace("java.lang.Boolean", concreteContainerType()));
    }
}
