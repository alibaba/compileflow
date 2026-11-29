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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.command.EffectResolutionDecision;
import com.alibaba.compileflow.durable.api.command.ResolveEffectCommand;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.run.ActiveWorkSummary;
import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunControl;
import com.alibaba.compileflow.durable.api.run.ProcessRunControlState;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.runtime.codec.DurableKernelJsonCodec;
import com.alibaba.compileflow.durable.runtime.codec.RunContinuationCodec;
import com.alibaba.compileflow.durable.runtime.json.DurableJsonCommands;
import com.alibaba.compileflow.durable.spi.admission.DurableAliasState;
import com.alibaba.compileflow.durable.spi.admission.DurableAliasStateSource;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.AliasRoutingOptions;
import com.alibaba.compileflow.engine.ProcessAliasTarget;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.routing.DeterministicAliasSelector;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasRoute;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class DurableJsonCommandsTest {
    private static final Instant NOW = Instant.parse("2026-10-15T00:00:00Z");
    private static final ProcessRef.Version V1 = ProcessRef.version("sales", "approval", "v1");
    private static final ProcessRef.Version V2 = ProcessRef.version("sales", "approval", "v2");
    private static final ProcessRef.Alias ALIAS = ProcessRef.alias("sales", "approval", "prod");
    private static final ProcessRunId RUN = ProcessRunId.random();

    @Test
    void aliasJsonBindsTheSingleSelectedVersionAndRetainsAdmissionFacts() {
        Authority authority = new Authority();
        AtomicInteger selections = new AtomicInteger();
        AtomicReference<DurableAliasState> state = new AtomicReference<>(new DurableAliasState(ALIAS, V1, null, 0, 7));
        DurableAliasStateSource aliases =
                alias -> {
            selections.incrementAndGet();
            return Optional.of(state.get());
        };
        DurableVersionDefinitionSource versions =
                version -> {
            state.set(new DurableAliasState(ALIAS, V2, null, 0, 8));
            return Optional.of(
                    new DurableVersionDefinitionSource.VersionDefinition(
                            definition("approval", version.equals(V1) ? "java.lang.Double" : "java.math.BigDecimal")));
        };
        try (DefaultDurableProcessEngine engine = engine(authority, aliases, versions)) {
            ProcessRun run = commands(engine)
                .start(RUN, ALIAS, AliasRoutingOptions.defaults(),
                        bytes("{\"params\":{\"value\":-0,\"amount\":1.00},\"routing\":{\"alias\":\"ignored\"}}"));
            assertThat(selections).hasValue(1);
            assertThat(run.processVersion()).isEqualTo(V1);
            Map<String, Object> values = state(engine, authority.started.get());
            assertThat(values.get("value")).isInstanceOf(Double.class);
            assertThat(Double.doubleToRawLongBits((Double) values.get("value"))).isEqualTo(Long.MIN_VALUE);
            assertThat(values.get("amount")).isEqualTo(new BigDecimal("1.00"));
            assertThat(new DurableKernelJsonCodec().decode(authority.started.get().admissionFact().payload()))
                .containsEntry("alias", "prod")
                .containsEntry("aliasRevision", 7)
                .containsEntry("aliasTarget", "STABLE")
                .containsEntry("processVersion", "v1");
        }
    }

    @Test
    void duplicateJsonRunIsRejectedBeforeAliasLookupOrBusinessBinding() {
        Authority authority = new Authority();
        AtomicInteger selections = new AtomicInteger();
        try (DefaultDurableProcessEngine engine = engine(authority, alias -> {
            selections.incrementAndGet();
            return Optional.of(new DurableAliasState(ALIAS, V1, null, 0, 1));
        }, versions("java.lang.Double"))) {
            DurableJsonCommands commands = commands(engine);
            commands.start(RUN, V1, bytes("{\"params\":{\"value\":1}}"));
            assertThatThrownBy(() -> commands.start(RUN, ALIAS, AliasRoutingOptions.defaults(), bytes("not JSON")))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.RUN_ALREADY_EXISTS));
            assertThat(selections).hasValue(0);
            verify(authority.store, times(1)).start(any());
        }
    }

    @Test
    void jsonAliasUsesRunIdAsTheDefaultRoutingKey() {
        Authority authority = new Authority();
        DurableAliasState state = new DurableAliasState(ALIAS, V1, V2, 5_000, 9);
        ProcessAliasRoute route = new ProcessAliasRoute(ALIAS, V1, V2, 5_000, null, 9);
        ProcessAliasTarget expected = DeterministicAliasSelector.select(route, RUN.value());
        try (DefaultDurableProcessEngine engine =
                engine(authority, ignored -> Optional.of(state), versions("java.lang.Double"))) {
            ProcessRun run =
                    commands(engine).start(RUN, ALIAS, AliasRoutingOptions.defaults(), bytes("{\"params\":{}}"));
            assertThat(run.processVersion()).isEqualTo(route.versionFor(expected));
            assertThat(new DurableKernelJsonCodec().decode(authority.started.get().admissionFact().payload()))
                .containsEntry("aliasTarget", expected.name());
        }
    }

    @Test
    void inlineJsonPreservesNumbersAndRejectsInvalidValuesBeforeRunSubmission() {
        Authority authority = new Authority();
        try (DefaultDurableProcessEngine engine = engine(authority, null, versions("java.lang.Double"))) {
            DurableJsonCommands commands = commands(engine);
            ProcessDefinition definition = definition("approval", "java.lang.Double");
            assertThatThrownBy(() -> commands.start(RUN, definition, bytes("{\"params\":{\"value\":1e400}}")))
                .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> commands.start(RUN, definition, bytes("{\"params\":{\"value\":\"NaN\"}}")))
                .isInstanceOf(IllegalArgumentException.class);
            assertThat(authority.started.get()).isNull();
            commands.start(RUN, definition, bytes("{\"params\":{\"value\":-1e-400,\"amount\":-1e-400}}"));
            Map<String, Object> values = state(engine, authority.started.get());
            assertThat(Double.doubleToRawLongBits((Double) values.get("value"))).isEqualTo(Long.MIN_VALUE);
            assertThat(values.get("amount")).isEqualTo(new BigDecimal("-1e-400"));
        }
    }

    @Test
    void effectJsonUsesTheChildOccurrenceContractAndPreservesTheReviewFence() {
        Authority authority = new Authority();
        try (DefaultDurableProcessEngine engine = engine(authority, null, versions("java.lang.String"))) {
            DurableJsonCommands commands = commands(engine);
            ProcessRun root = commands.start(RUN, V1, bytes("{\"params\":{}}"));
            String childXml = """
                <bpm code="child">
                  <var name="value" dataType="java.lang.Double" inOutType="return"/>
                  <start id="start"><transition to="effect"/></start>
                  <autoTask id="effect">
                    <action type="class" execution="effect" class="%s" method="value">
                      <output dataType="java.lang.Double" target="value"/>
                    </action><transition to="end"/>
                  </autoTask><end id="end"/>
                </bpm>
                """
                .formatted(Actions.class.getName());
            DurableStore.RunProcess child = engine
                .getProcessRuntimeManager()
                .register(ProcessDefinition.inline(ProcessModelType.TBBPM, "child", childXml));
            UUID effectId = UUID.randomUUID();
            when(authority.store.findEffectTarget(RUN, effectId))
                .thenReturn(Optional.of(
                        new DurableStore.EffectTarget(RUN, effectId, authority.started.get().rootProcess(),
                                child.processId(), "effect")));
            AtomicReference<DurableStore.EffectResolution> resolution = new AtomicReference<>();
            when(authority.store.resolveEffect(any())).thenAnswer(call -> {
                resolution.set(call.getArgument(0));
                return root;
            });
            AuditPrincipal actor = new AuditPrincipal("reviewer");
            commands.resolveEffect(new ResolveEffectCommand(RUN, effectId.toString(), 11,
                            EffectResolutionDecision.CONFIRM_SUCCEEDED, Map.of(), actor, "verified", "audit-1"),
                    bytes("{\"result\":{\"value\":-0.00}}"));
            DurableStore.EffectResolution stored = resolution.get();
            assertThat(stored.expectedReviewRevision()).isEqualTo(11);
            assertThat(stored.actor()).isEqualTo(actor);
            assertThat(stored.reason()).isEqualTo("verified");
            assertThat(stored.auditContextId()).isEqualTo("audit-1");
            Map<String, Object> decoded = engine
                .getProcessRuntimeManager()
                .requireValueSerializer(child.processId())
                .decodeEffectOutput("effect", stored.result().payload());
            assertThat(Double.doubleToRawLongBits((Double) decoded.get("value"))).isEqualTo(Long.MIN_VALUE);
            verify(authority.store, times(1)).findEffectTarget(RUN, effectId);
        }
    }

    @Test
    void nonSuccessJsonResolutionRejectsResultWithoutLookingUpAnEffect() {
        Authority authority = new Authority();
        try (DefaultDurableProcessEngine engine = engine(authority, null, versions("java.lang.Double"))) {
            assertThatThrownBy(() -> commands(engine)
                .resolveEffect(new ResolveEffectCommand(RUN, UUID.randomUUID().toString(), 1,
                                EffectResolutionDecision.CONFIRM_NOT_EXECUTED_RETRY, Map.of(),
                                new AuditPrincipal("reviewer"), "verified", null), bytes("{\"result\":{\"value\":1}}")))
                .isInstanceOf(IllegalArgumentException.class);
            verify(authority.store, never()).findEffectTarget(any(), any());
            verify(authority.store, never()).resolveEffect(any());
        }
    }

    @Test
    void jsonCompositionCannotBypassCustomEngineOrItsLifecycle() {
        Authority authority = new Authority();
        DefaultDurableProcessEngine engine = engine(authority, null, versions("java.lang.Double"));
        try {
            assertThatThrownBy(() -> DurableProcessEngineFactory.createJsonCommands(mock(DurableProcessEngine.class)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot be bypassed");
            DurableJsonCommands json = commands(engine);
            engine.close();
            assertThatThrownBy(() -> json.start(RUN, V1, bytes("{\"params\":{}}"))).isInstanceOf(
                    IllegalStateException.class);
            assertThat(authority.started.get()).isNull();
        } finally {
            engine.close();
        }
    }

    private static DurableJsonCommands commands(DefaultDurableProcessEngine engine) {
        return DurableProcessEngineFactory.createJsonCommands(engine);
    }

    private static Map<String, Object> state(DefaultDurableProcessEngine engine, DurableStore.NewRun run) {
        return new RunContinuationCodec()
            .decode(run.continuation().payload(), run.rootProcess().processId(),
                    engine.getProcessRuntimeManager()::requireValueSerializer)
            .invocations()
            .get(0)
            .continuation()
            .frontiers()
            .get(0)
            .variables();
    }

    private static DurableVersionDefinitionSource versions(String type) {
        return version -> Optional.of(
                new DurableVersionDefinitionSource.VersionDefinition(definition(version.code(), type)));
    }

    private static ProcessDefinition.Inline definition(String code, String type) {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, code,
                """
                <bpm code="%s">
                  <var name="value" dataType="%s" inOutType="param"/>
                  <var name="amount" dataType="java.math.BigDecimal" inOutType="param"/>
                  <start id="start"><transition to="end"/></start><end id="end"/>
                </bpm>
                """
                    .formatted(code, type));
    }

    private static DefaultDurableProcessEngine engine(Authority authority, DurableAliasStateSource aliases,
            DurableVersionDefinitionSource versions) {
        return (DefaultDurableProcessEngine) DurableProcessEngineFactory.create(DurableProcessEngineConfig
            .builder(authority.store)
            .runtimeMode(ProcessRuntimeMode.INTERPRETED)
            .aliasStateSource(aliases)
            .versionDefinitionSource(versions)
            .worker(
                    new DurableProcessEngineConfig.Worker(false, null, Duration.ofSeconds(30), Duration.ofMillis(100),
                            Duration.ofSeconds(1), 100, 4, 1, 1, 1))
            .build());
    }

    private static byte[] bytes(String json) {
        return json.getBytes(StandardCharsets.UTF_8);
    }

    public static final class Actions {
        public static Double value() {
            return -0d;
        }
    }

    private static final class Authority {
        final DurableStore store = mock(DurableStore.class);
        final Map<UUID, DurableStore.StoredProcess> definitions = new HashMap<>();
        final Map<ProcessRunId, ProcessRun> runs = new HashMap<>();
        final Map<ProcessRunId, DurableStore.NewRun> creations = new HashMap<>();
        final AtomicReference<DurableStore.NewRun> started = new AtomicReference<>();

        Authority() {
            when(store.registerProcess(any())).thenAnswer(call -> {
                DurableStore.ProcessRegistration registration = call.getArgument(0);
                return definitions.computeIfAbsent(registration.processId(), id -> new DurableStore.StoredProcess(id,
                        registration.processCode(), registration.modelType(), registration.definitionBytes(),
                        registration.definitionDigest(), NOW));
            });
            when(store.findProcess(any())).thenAnswer(call -> Optional.ofNullable(definitions.get(call.getArgument(0))));
            when(store.findRun(any())).thenAnswer(call -> Optional.ofNullable(runs.get(call.getArgument(0))));
            when(store.findRunCreation(any())).thenAnswer(call -> {
                ProcessRunId id = call.getArgument(0);
                DurableStore.NewRun creation = creations.get(id);
                return creation == null
                        ? Optional.empty()
                        : Optional.of(
                                new DurableStore.RunCreation(runs.get(id), creation.rootProcess(),
                                        definitions.get(creation.rootProcess().processId()), creation.admissionFact()));
            });
            when(store.start(any())).thenAnswer(call -> {
                DurableStore.NewRun run = call.getArgument(0);
                started.set(run);
                creations.put(run.runId(), run);
                DurableStore.RunProcess process = run.rootProcess();
                ProcessRun view = new ProcessRun(run.runId(), process.namespace(), process.processCode(),
                        process.processVersion(), ProcessRunStatus.RUNNABLE,
                        new ProcessRunControl(ProcessRunControlState.ACTIVE, 0), ActiveWorkSummary.NONE, NOW, null, null,
                        null, null, NOW, NOW, null);
                runs.put(run.runId(), view);
                return view;
            });
        }
    }

    @Test
    void concreteOperatorResultRetainsDeclaredContainerTypes() {
        concreteEffectResolution(false);
    }

    @Test
    void concreteJsonOperatorResultRetainsDeclaredContainerTypes() {
        concreteEffectResolution(true);
    }

    private void concreteEffectResolution(boolean json) {
        Authority authority = new Authority();
        try (DefaultDurableProcessEngine engine = engine(authority, null, versions("java.lang.String"))) {
            ProcessRun root = commands(engine).start(RUN, V1, bytes("{\"params\":{}}"));
            String type = "java.util.ArrayList&lt;java.util.HashMap&lt;java.lang.String,java.lang.String&gt;&gt;";
            String xml = """
                <bpm code="child">
                  <var name="value" dataType="%s" inOutType="return"/>
                  <start id="start"><transition to="effect"/></start>
                  <autoTask id="effect">
                    <action type="class" execution="effect" class="%s" method="values">
                      <output dataType="%s" target="value"/>
                    </action><transition to="end"/>
                  </autoTask><end id="end"/>
                </bpm>
                """
                .formatted(type, ConcreteActions.class.getName(), type);
            var child =
                    engine
                .getProcessRuntimeManager()
                .register(ProcessDefinition.inline(ProcessModelType.TBBPM, "child", xml));
            UUID effectId = UUID.randomUUID();
            when(authority.store.findEffectTarget(RUN, effectId))
                .thenReturn(Optional.of(
                        new DurableStore.EffectTarget(RUN, effectId, authority.started.get().rootProcess(),
                                child.processId(), "effect")));
            AtomicReference<DurableStore.EffectResolution> resolution = new AtomicReference<>();
            when(authority.store.resolveEffect(any())).thenAnswer(call -> {
                resolution.set(call.getArgument(0));
                return root;
            });
            var result = Map.of("value", ConcreteActions.values());
            var command = new ResolveEffectCommand(RUN, effectId.toString(), 11,
                    EffectResolutionDecision.CONFIRM_SUCCEEDED, json ? Map.of() : result, new AuditPrincipal("reviewer"),
                    "verified", null);
            if (json) {
                commands(engine).resolveEffect(command, bytes("""
                                {"result":{"value":[{"answer":"yes"}]}}
                                """));
            } else {
                engine.operator().resolveEffect(command);
            }
            var values = engine
                .getProcessRuntimeManager()
                .requireValueSerializer(child.processId())
                .decodeEffectOutput("effect", resolution.get().result().payload());
            assertThat(values.get("value")).isInstanceOf(ArrayList.class);
            assertThat(((ArrayList<?>) values.get("value")).get(0)).isInstanceOf(HashMap.class);
        }
    }

    public static final class ConcreteActions {
        public static ArrayList<HashMap<String, String>> values() {
            return new ArrayList<>(List.of(new HashMap<>(Map.of("answer", "yes"))));
        }
    }
}
