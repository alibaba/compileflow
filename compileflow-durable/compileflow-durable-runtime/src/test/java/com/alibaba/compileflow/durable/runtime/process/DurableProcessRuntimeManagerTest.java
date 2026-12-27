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
package com.alibaba.compileflow.durable.runtime.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.AdditionalAnswers.delegatesTo;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.runtime.codec.RunContinuationCodec;
import com.alibaba.compileflow.durable.runtime.kernel.RunContinuation;
import com.alibaba.compileflow.durable.runtime.machine.DurableProcessCompiler;
import com.alibaba.compileflow.durable.runtime.observability.DurableRuntimeMetrics;
import com.alibaba.compileflow.durable.runtime.program.DurableInterpretedProgramCompiler;
import com.alibaba.compileflow.durable.runtime.program.DurableJavaProgramCompiler;
import com.alibaba.compileflow.durable.runtime.program.DurableProgramCompiler;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.durable.spi.store.DurableCatalogStore;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;

class DurableProcessRuntimeManagerTest {
    private static final Instant NOW = Instant.parse("2026-08-16T00:00:00Z");
    private static final ProcessRef.Version PROCESS = ProcessRef.version("test", "prepare.once", "v1");
    private static final ProcessDefinition.Inline DEFINITION = definition(PROCESS.code());

    @Test
    void sameCodeInAnotherVersionDoesNotMakeItsNodeALocationInTheRoot() {
        var store = mock(DurableCatalogStore.class);
        var cache = mock(DurableProcessRuntimeCache.class);
        var child = callerWithListExpression("(missing)");
        var root = ProcessDefinition.inline(ProcessModelType.TBBPM, "root",
                callDefinitionXml("root", "root", "version=\"v1\"").replace("\"call\"", "\"invoke\""));
        var manager = manager(store, cache, versionSource(ProcessRef.version("root", "v1"), child));
        assertThatThrownBy(() -> manager.prepare(child))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getContext())
                .containsEntry("processCode", "root")
                .containsEntry("causeCode", "CF_VALIDATION_002")
                .containsEntry("nodeId", "invoke")
                .containsEntry("fieldPath", "input.source"));
        assertThatThrownBy(() -> manager.prepare(root)).isInstanceOfSatisfying(DurableProcessException.class, failure -> {
            assertThat(failure.getContext())
                .containsEntry("processCode", "root")
                .containsEntry("causeCode", "CF_VALIDATION_002")
                .doesNotContainKeys("nodeId", "fieldPath");
            assertThat(failure.getCause())
                .isInstanceOfSatisfying(DurableProcessException.class, childFailure -> assertThat(childFailure.getContext())
                    .containsEntry("nodeId", "invoke"));
        });
        Mockito.verifyNoInteractions(store, cache);
    }

    @Test
    void readOnlyPreparationNeverAccessesStoreOrRecoveryCache() {
        DurableCatalogStore store = mock(DurableCatalogStore.class);
        DurableProcessRuntimeCache cache = mock(DurableProcessRuntimeCache.class);
        DurableProcessRuntimeManager manager = manager(store, cache, versionSource(PROCESS, DEFINITION));

        var direct = manager.prepare(DEFINITION);
        var published = manager.prepare(PROCESS);

        assertThat(direct).isEqualTo(published);
        assertThat(direct.definitionCount()).isEqualTo(1);
        assertThat(direct.code()).isEqualTo(PROCESS.code());
        Mockito.verifyNoInteractions(store, cache);
    }

    @Test
    void rejectsWildcardValueDeclarationsBeforeRegistrationOrPreparation() {
        var store = mock(DurableCatalogStore.class);
        var cache = mock(DurableProcessRuntimeCache.class);
        var manager = manager(store, cache);
        for (String type :
                List.of("java.util.List&lt;?&gt;", "java.util.List&lt;? extends String&gt;",
                        "java.util.Map&lt;String, java.util.List&lt;? super Integer&gt;[]&gt;")) {
            var definition = valueDefinition(type);
            for (Runnable operation : List.<Runnable>of(() -> manager.prepare(definition), () -> manager.register(
                    definition))) {
                assertThatThrownBy(operation::run).isInstanceOfSatisfying(DurableProcessException.class, failure -> {
                    assertThat(failure.getErrorCode()).isEqualTo(DurableErrorCode.UNSUPPORTED_PROCESS);
                    assertThat(failure.getContext())
                        .containsEntry("problemCode", "DURABLE_WILDCARD_TYPE_UNSUPPORTED")
                        .containsEntry("processCode", "values");
                    assertThat(failure).hasMessageContaining("Process variable 'items'");
                });
            }
        }
        Mockito.verifyNoInteractions(store, cache);
    }

    @Test
    void preparationReportsUnsupportedValueSchemasThroughTheDurableErrorContract() {
        var store = mock(DurableCatalogStore.class);
        var cache = mock(DurableProcessRuntimeCache.class);
        var manager = manager(store, cache);
        for (String type : List.of("java.util.List", "java.util.Map&lt;Integer, String&gt;", "java.lang.Object")) {
            assertThatThrownBy(() -> manager.prepare(valueDefinition(type)))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> {
                    assertThat(failure.getErrorCode()).isEqualTo(DurableErrorCode.UNSUPPORTED_PROCESS);
                    assertThat(failure.getContext())
                        .containsEntry("problemCode", "DURABLE_VALUE_TYPE_UNSUPPORTED")
                        .containsEntry("processCode", "values");
                    assertThat(failure.getCause()).isInstanceOf(IllegalArgumentException.class);
                });
        }
        Mockito.verifyNoInteractions(store, cache);
    }

    @Test
    void valueOnlyPreparationRejectsUnsupportedSchemasWithoutLoadingAnExecutable() {
        var store = new MemoryCatalogStore();
        var cache = new InMemoryDurableProcessRuntimeCache(1);
        var manager = manager(store, cache);
        var stored = manager.register(valueDefinition("java.util.List"));

        assertThatThrownBy(() -> manager.loadValueSerializer(stored.processId()))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(DurableErrorCode.UNSUPPORTED_PROCESS);
                assertThat(failure.getContext()).containsEntry("problemCode", "DURABLE_VALUE_TYPE_UNSUPPORTED");
            });
        assertThat(cache.size()).isZero();
    }

    private static ProcessDefinition.Inline valueDefinition(String type) {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, "values",
                """
                <bpm code="values">
                  <var name="items" dataType="%s" inOutType="param"/>
                  <start id="start"><transition to="end"/></start>
                  <end id="end"/>
                </bpm>
                """
                    .formatted(type));
    }

    @Test
    void bpmnParallelJoinRejectsAlternativeIncomingEdgesBeforeStoreAccess() {
        DurableCatalogStore store = mock(DurableCatalogStore.class);
        DurableProcessRuntimeCache cache = mock(DurableProcessRuntimeCache.class);
        DurableProcessRuntimeManager manager = manager(store, cache);
        ProcessDefinition.Inline definition = bpmnChoiceBeforeParallelJoin(false);

        for (Runnable operation : List.<Runnable>of(() -> manager.prepare(definition), () -> manager.register(
                definition))) {
            assertThatThrownBy(operation::run).isInstanceOfSatisfying(DurableProcessException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(DurableErrorCode.UNSUPPORTED_PROCESS);
                assertThat(failure.getCause()).hasMessageContaining("one incoming sequenceFlow per parallel branch");
            });
        }
        Mockito.verifyNoInteractions(store, cache);
    }

    @Test
    void bpmnExclusiveMergeBeforeParallelJoinPreparesWithoutStoreAccess() {
        DurableCatalogStore store = mock(DurableCatalogStore.class);
        DurableProcessRuntimeCache cache = mock(DurableProcessRuntimeCache.class);
        DurableProcessRuntimeManager manager = manager(store, cache);

        assertThat(manager.prepare(bpmnChoiceBeforeParallelJoin(true)).definitionCount()).isOne();
        Mockito.verifyNoInteractions(store, cache);
    }

    private static ProcessDefinition.Inline bpmnChoiceBeforeParallelJoin(boolean mergeAlternatives) {
        String branchJoin = mergeAlternatives ? "merge" : "join";
        String merge = mergeAlternatives
                ? """
                    <bpmn:exclusiveGateway id="merge"/>
                    <bpmn:sequenceFlow id="merge_join" sourceRef="merge" targetRef="join"/>
                    """
                : "";
        String source = """
                <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                                  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                                  targetNamespace="urn:compileflow:test">
                  <bpmn:message id="continue_message" name="continue"/>
                  <bpmn:process id="bpmn.parallel.incoming" isExecutable="true">
                    <bpmn:startEvent id="start"/>
                    <bpmn:parallelGateway id="fork"/>
                    <bpmn:exclusiveGateway id="choice" default="to_left"/>
                    <bpmn:receiveTask id="left" messageRef="continue_message"/>
                    <bpmn:receiveTask id="right" messageRef="continue_message"/>
                    <bpmn:parallelGateway id="join"/>
                    <bpmn:endEvent id="end"/>
                    <bpmn:sequenceFlow id="start_fork" sourceRef="start" targetRef="fork"/>
                    <bpmn:sequenceFlow id="fork_choice" sourceRef="fork" targetRef="choice"/>
                    <bpmn:sequenceFlow id="fork_right" sourceRef="fork" targetRef="right"/>
                    <bpmn:sequenceFlow id="skip_left" sourceRef="choice" targetRef="%1$s">
                      <bpmn:conditionExpression xsi:type="bpmn:tFormalExpression"
                                                language="java">true</bpmn:conditionExpression>
                    </bpmn:sequenceFlow>
                    <bpmn:sequenceFlow id="to_left" sourceRef="choice" targetRef="left"/>
                    <bpmn:sequenceFlow id="left_join" sourceRef="left" targetRef="%1$s"/>
                    <bpmn:sequenceFlow id="right_join" sourceRef="right" targetRef="join"/>
                    <bpmn:sequenceFlow id="join_end" sourceRef="join" targetRef="end"/>
                    %2$s
                  </bpmn:process>
                </bpmn:definitions>
                """
            .formatted(branchJoin, merge);
        return ProcessDefinition.inline(ProcessModelType.BPMN, "bpmn.parallel.incoming", source);
    }

    @Test
    void preparationChecksEveryDependencyWithoutRegistration() {
        ProcessRef.Version child = ProcessRef.version("test", "prepare.child", "v1");
        ProcessDefinition.Inline parent = ProcessDefinition.inline(ProcessModelType.TBBPM, PROCESS.code(),
                callDefinitionXml(PROCESS.code(), child.code(), "version=\"v1\""));
        Map<ProcessRef.Version, DurableVersionDefinitionSource.VersionDefinition> definitions = Map.of(PROCESS,
                new DurableVersionDefinitionSource.VersionDefinition(parent, Map.of("call", child)), child,
                new DurableVersionDefinitionSource.VersionDefinition(definition(child.code()), Map.of()));
        DurableCatalogStore store = mock(DurableCatalogStore.class);
        DurableProcessRuntimeCache cache = mock(DurableProcessRuntimeCache.class);
        DurableProcessRuntimeManager manager = manager(store, cache, ref -> Optional.ofNullable(definitions.get(ref)));

        assertThat(manager.prepare(PROCESS).definitionCount()).isEqualTo(2);
        Mockito.verifyNoInteractions(store, cache);
        DurableProcessRuntimeManager missingChild = manager(store, cache, versionSource(PROCESS, parent));
        assertThatThrownBy(() -> missingChild.prepare(PROCESS)).isInstanceOf(DurableProcessException.class);
        Mockito.verifyNoInteractions(store, cache);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void preparationChecksCallExpressionTypesBeforeErasureWithoutRegisteringTheGraph(ProcessRuntimeMode mode) {
        DurableCatalogStore store = mock(DurableCatalogStore.class);
        DurableProcessRuntimeCache cache = mock(DurableProcessRuntimeCache.class);
        var child = ProcessDefinition.inline(ProcessModelType.TBBPM, "child",
                """
                <bpm code="child">
                  <var name="numbers" dataType="java.util.List&lt;java.lang.Integer&gt;" inOutType="param"/>
                  <start id="start"><transition to="end"/></start>
                  <end id="end"/>
                </bpm>
                """);
        DurableProgramCompiler compiler = mode == ProcessRuntimeMode.COMPILED
                ? new DurableJavaProgramCompiler()
                : new DurableInterpretedProgramCompiler();
        var manager = new DurableProcessRuntimeManager(store, cache, compiler, ProcessDefinitionConfig.defaults(),
                getClass().getClassLoader(), 32, versionSource(ProcessRef.version("child", "v1"), child));
        for (String source :
                List.of("items", "(items)", "items /* label */", "items.subList(0, 1)",
                        "((java.util.List&lt;? extends String&gt;) items).subList(0, 1)",
                        "((java.util.List&lt;? super String&gt;) items)")) {
            assertThatThrownBy(() -> manager.prepare(callerWithListExpression(source)))
                .as("%s with %s", mode, source)
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> {
                    assertThat(failure.getErrorCode()).isEqualTo(DurableErrorCode.INVALID_ARGUMENT);
                    assertThat(failure.getContext())
                        .containsEntry("nodeId", "invoke")
                        .containsEntry("fieldPath", "input.source")
                        .containsEntry("problemCode", "INVALID_PROCESS_CALL_MAPPING");
                    assertThat(failure)
                        .hasMessageContaining("call 'invoke'")
                        .hasMessageContaining("cannot map to 'numbers'")
                        .hasMessageContaining("java.lang.String")
                        .hasMessageContaining("java.lang.Integer")
                        .hasMessageNotContaining(source);
                });
        }
        assertThat(manager.prepare(callerWithListExpression("java.util.List.of(42)")).definitionCount()).isEqualTo(2);
        String wildcard = "((java.util.List&lt;? extends Integer&gt;) java.util.List.of(42)).subList(0, 1)";
        assertThat(manager.prepare(callerWithListExpression(wildcard)).definitionCount()).isEqualTo(2);
        Mockito.verifyNoInteractions(store, cache);
    }

    private static ProcessDefinition.Inline callerWithListExpression(String source) {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, "root",
                """
                <bpm code="root">
                  <var name="items" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
                  <start id="start"><transition to="invoke"/></start>
                  <bpmCall id="invoke" code="child" version="v1">
                    <input source="%s" target="numbers"/>
                    <transition to="end"/>
                  </bpmCall>
                  <end id="end"/>
                </bpm>
                """
                    .formatted(source));
    }

    @Test
    void versionAdmissionRegistersAndLoadsOneStoredProcess() {
        MemoryCatalogStore store = new MemoryCatalogStore();
        InMemoryDurableProcessRuntimeCache cache = new InMemoryDurableProcessRuntimeCache(2);
        DurableProcessRuntimeManager manager = manager(store, cache, versionSource(PROCESS, DEFINITION));

        DurableStore.RunProcess first = manager.register(PROCESS);
        DurableStore.RunProcess second = manager.register(PROCESS);
        DurableProcessRuntime program = manager.loadRuntime(first.processId());

        assertThat(second).isEqualTo(first);
        assertThat(first.processVersion()).isEqualTo(PROCESS);
        assertThat(program.processId()).isEqualTo(first.processId());
        assertThat(program.processCode()).isEqualTo(PROCESS.code());
        assertThat(cache.get(first.processId())).contains(program);
        assertThat(store.processReads).hasValue(1);
    }

    @Test
    void definitionAndVersionAdmissionShareOneStoredProcess() {
        MemoryCatalogStore store = new MemoryCatalogStore();
        DurableProcessRuntimeManager manager =
                manager(store, new InMemoryDurableProcessRuntimeCache(2), versionSource(PROCESS, DEFINITION));

        DurableStore.RunProcess direct = manager.register(DEFINITION);
        DurableStore.RunProcess versioned = manager.register(PROCESS);

        assertThat(versioned.processId()).isEqualTo(direct.processId());
        assertThat(direct.processId().toString()).isEqualTo("cade5505-3e3f-86a8-9e9b-ac5179c781e0");
        assertThat(direct.processId().version()).isEqualTo(8);
        assertThat(direct.processVersion()).isNull();
        assertThat(versioned.processVersion()).isEqualTo(PROCESS);
        assertThat(store.byId).hasSize(1);
    }

    @Test
    void preparationIsCachedPerStoredProcessId() {
        MemoryCatalogStore store = new MemoryCatalogStore();
        DurableProcessRuntimeManager manager =
                manager(store, new InMemoryDurableProcessRuntimeCache(2), versionSource(PROCESS, DEFINITION));
        DurableStore.RunProcess process = manager.register(PROCESS);

        assertThat(manager.loadRuntime(process.processId())).isSameAs(manager.loadRuntime(process.processId()));
        assertThat(store.processReads).hasValue(1);
    }

    @Test
    void rejectsForeignCachedRuntimeBeforeUsingItsExecutableOrValueSchema() {
        MemoryCatalogStore store = new MemoryCatalogStore();
        var validManager = manager(store, new InMemoryDurableProcessRuntimeCache(2));
        DurableStore.RunProcess process = validManager.register(DEFINITION);
        DurableStore.RunProcess other = validManager.register(definition("other.process"));
        DurableProcessRuntime foreign = validManager.loadRuntime(other.processId());
        DurableProcessRuntimeCache cache = mock(DurableProcessRuntimeCache.class);
        Mockito.when(cache.get(process.processId())).thenReturn(Optional.of(foreign));
        var manager = manager(store, cache);

        assertThatThrownBy(() -> manager.loadRuntime(process.processId()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("Runtime cache returned a different Process identity");
        assertThatThrownBy(() -> manager.loadValueSerializer(process.processId()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("Runtime cache returned a different Process identity");
        assertThat(store.processReads).hasValue(1);
    }

    @Test
    void rejectsForeignCachePublicationAndAllowsRetry() {
        MemoryCatalogStore store = new MemoryCatalogStore();
        var validManager = manager(store, new InMemoryDurableProcessRuntimeCache(2));
        DurableStore.RunProcess process = validManager.register(DEFINITION);
        DurableStore.RunProcess other = validManager.register(definition("other.process"));
        DurableProcessRuntime foreign = validManager.loadRuntime(other.processId());
        DurableProcessRuntimeCache cache = mock(DurableProcessRuntimeCache.class);
        Mockito.when(cache.get(process.processId())).thenReturn(Optional.empty());
        Mockito.when(cache.cacheExact(Mockito.any())).thenReturn(foreign);
        var manager = manager(store, cache);

        assertThatThrownBy(() -> manager.loadRuntime(process.processId()))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("Runtime cache returned a different Process identity");

        Mockito
            .when(cache.cacheExact(Mockito.any()))
            .thenAnswer(invocation -> invocation.getArgument(0));
        assertThat(manager.loadRuntime(process.processId()).processId()).isEqualTo(process.processId());
    }

    @ParameterizedTest
    @CsvSource({"runtime,false", "values,false", "input,false", "input-snapshot,false", "result,false",
            "result-snapshot,false",
            "input-snapshot,true", "result-snapshot,true"})
    void storedDefinitionReadersRejectIdentityMismatch(String reader, boolean cached) {
        MemoryCatalogStore store = new MemoryCatalogStore();
        InMemoryDurableProcessRuntimeCache cache = new InMemoryDurableProcessRuntimeCache(2);
        DurableProcessRuntimeManager manager = manager(store, cache);
        DurableStore.RunProcess process = manager.register(DEFINITION);
        DurableStore.StoredProcess original = store.byId.get(process.processId());
        if (cached) {
            assertThat(readStoredDefinition(reader, manager, original)).isNotNull();
        }

        byte[] replacement = DEFINITION
            .content()
            .replace("<start", "<var name='replacement' dataType='java.lang.String' inOutType='param'/><start")
            .getBytes(StandardCharsets.UTF_8);
        DurableStore.StoredProcess mismatched = new DurableStore.StoredProcess(original.processId(),
                original.processCode(), original.modelType(), replacement,
                ProcessDefinitionDigest.compute(original.modelType(), original.processCode(), replacement), NOW);
        store.byId.put(original.processId(), mismatched);

        assertThatThrownBy(() -> readStoredDefinition(reader, manager, mismatched))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.ARTIFACT_DIGEST_MISMATCH));
        assertThat(cache.size()).isZero();

        store.byId.put(original.processId(), original);
        assertThat(readStoredDefinition(reader, manager, original)).isNotNull();
    }

    private static Object readStoredDefinition(String reader, DurableProcessRuntimeManager manager,
            DurableStore.StoredProcess snapshot) {
        return switch (reader) {
            case "runtime" -> manager.loadRuntime(snapshot.processId());
            case "values" -> manager.loadValueSerializer(snapshot.processId());
            case "input" -> manager.loadProcessInputCodec(snapshot.processId());
            case "input-snapshot" -> manager.loadProcessInputCodec(snapshot);
            case "result" -> manager.loadProcessResultReader(snapshot.processId());
            case "result-snapshot" -> manager.loadProcessResultReader(snapshot);
            default -> throw new IllegalArgumentException("Unknown reader: " + reader);
        };
    }

    @Test
    void valueSchemasUseABoundedCacheWithoutCompilingExecutablePrograms() {
        MemoryCatalogStore store = new MemoryCatalogStore();
        InMemoryDurableProcessRuntimeCache cache = new InMemoryDurableProcessRuntimeCache(1);
        DurableProcessRuntimeManager manager = new DurableProcessRuntimeManager(store, cache,
                new DurableProcessCompiler(),
                (plan, loader) -> {
                    throw new AssertionError("Reading values must not compile executable code");
                }, ProcessDefinitionConfig.defaults(), getClass().getClassLoader(), 32,
                DurableVersionDefinitionSource.empty(), new DurableRuntimeMetrics(), JavaDiagnosticsConfig.defaults(), 1);
        var first = manager.register(definition("values.first"));
        var second = manager.register(definition("values.second"));

        var firstSerializer = manager.loadValueSerializer(first.processId());
        assertThat(manager.loadValueSerializer(first.processId())).isSameAs(firstSerializer);
        assertThat(store.processReads).hasValue(1);
        manager.loadValueSerializer(second.processId());
        assertThat(manager.loadValueSerializer(first.processId())).isNotSameAs(firstSerializer);
        assertThat(store.processReads).hasValue(3);
        assertThat(cache.size()).isZero();

        manager.clearCaches();
        manager.loadValueSerializer(first.processId());
        assertThat(store.processReads).hasValue(4);
    }

    @Test
    void resultReadersHaveAnIndependentBoundAndAreClearedWithFullSchemas() {
        MemoryCatalogStore store = new MemoryCatalogStore();
        InMemoryDurableProcessRuntimeCache cache = new InMemoryDurableProcessRuntimeCache(1);
        DurableProcessRuntimeManager manager = new DurableProcessRuntimeManager(store, cache,
                new DurableProcessCompiler(),
                (plan, loader) -> {
                    throw new AssertionError("Reading values must not compile executable code");
                }, ProcessDefinitionConfig.defaults(), getClass().getClassLoader(), 32,
                DurableVersionDefinitionSource.empty(), new DurableRuntimeMetrics(), JavaDiagnosticsConfig.defaults(), 1);
        var first = manager.register(definition("results.first"));
        var second = manager.register(definition("results.second"));
        var reader = manager.loadProcessResultReader(first.processId());
        assertThat(manager.loadProcessResultReader(first.processId())).isSameAs(reader);
        manager.loadProcessResultReader(second.processId());
        assertThat(manager.loadProcessResultReader(first.processId())).isNotSameAs(reader);
        assertThat(store.processReads).hasValue(3);
        manager.loadValueSerializer(first.processId());
        assertThat(store.processReads).hasValue(4);
        manager.clearCaches();
        manager.loadProcessResultReader(first.processId());
        manager.loadValueSerializer(first.processId());
        assertThat(store.processReads).hasValue(6);
        assertThat(cache.size()).isZero();
    }

    @Test
    void delayedCacheMissReusesARuntimePublishedBeforeLoadOwnership() throws InterruptedException {
        MemoryCatalogStore store = new MemoryCatalogStore();
        DurableProcessRuntimeCache resident = new InMemoryDurableProcessRuntimeCache(2);
        DurableProcessRuntimeCache cache = mock(DurableProcessRuntimeCache.class, delegatesTo(resident));
        DurableProcessRuntimeManager manager = manager(store, cache);
        DurableStore.RunProcess process = manager.register(DEFINITION);
        CountDownLatch observedMiss = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        AtomicReference<DurableProcessRuntime> delayedResult = new AtomicReference<>();
        AtomicReference<Throwable> delayedFailure = new AtomicReference<>();
        Thread delayed = new Thread(() -> {
            try {
                delayedResult.set(manager.loadRuntime(process.processId()));
            } catch (Throwable failure) {
                delayedFailure.set(failure);
            }
        }, "delayed-runtime-load");
        doAnswer(invocation -> {
            Object result = resident.get(process.processId());
            if (Thread.currentThread() == delayed && observedMiss.getCount() != 0) {
                observedMiss.countDown();
                if (!resume.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("Cache miss was not resumed");
                }
            }
            return result;
        }).when(cache).get(process.processId());

        delayed.start();
        DurableProcessRuntime first;
        try {
            assertThat(observedMiss.await(5, TimeUnit.SECONDS)).isTrue();
            first = manager.loadRuntime(process.processId());
        } finally {
            resume.countDown();
            delayed.join(5_000);
        }

        assertThat(delayed.isAlive()).isFalse();
        assertThat(delayedFailure.get()).isNull();
        assertThat(delayedResult.get()).isSameAs(first);
        assertThat(store.processReads).hasValue(1);
    }

    @Test
    void concurrentLoadFailurePreservesTheDurableErrorAndAllowsRetry() throws InterruptedException {
        BlockingMissingProcessStore store = new BlockingMissingProcessStore();
        DurableProcessRuntimeManager manager = manager(store, new InMemoryDurableProcessRuntimeCache(1));
        UUID processId = UUID.randomUUID();
        AtomicReference<Throwable> loaderFailure = new AtomicReference<>();
        AtomicReference<Throwable> waiterFailure = new AtomicReference<>();
        Thread loader = new Thread(() -> loaderFailure.set(captureFailure(() -> manager.loadRuntime(processId))),
                "durable-runtime-loader");
        Thread waiter = new Thread(() -> waiterFailure.set(captureFailure(() -> manager.loadRuntime(processId))),
                "durable-runtime-waiter");

        loader.start();
        assertThat(store.loadStarted.await(5, TimeUnit.SECONDS)).isTrue();
        waiter.start();
        try {
            awaitCompletableFutureWait(waiter);
        } finally {
            store.allowLoad.countDown();
            loader.join(5_000);
            waiter.join(5_000);
        }

        assertThat(loader.isAlive()).isFalse();
        assertThat(waiter.isAlive()).isFalse();
        assertThat(loaderFailure.get()).isInstanceOfSatisfying(DurableProcessException.class, failure -> {
            assertThat(failure.getErrorCode()).isEqualTo(DurableErrorCode.INTERNAL_ERROR);
            assertThat(failure).hasMessage("Stored Durable Process was not found");
        });
        assertThat(waiterFailure.get()).isSameAs(loaderFailure.get());
        assertThat(store.processReads).hasValue(1);

        assertThatThrownBy(() -> manager.loadRuntime(processId))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(DurableErrorCode.INTERNAL_ERROR);
                assertThat(failure).hasMessage("Stored Durable Process was not found");
            });
        assertThat(store.processReads).hasValue(2);
    }

    @Test
    void exactVersionRecoversFromItsOwnStoredDefinition() {
        MemoryCatalogStore store = new MemoryCatalogStore();
        DurableVersionDefinitionSource source =
                version -> {
            String coordinate = version.version().equals("v1") ? "80,0" : "90,0";
            ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, version.code(),
                    definitionXml(version.code()).replace("80,0", coordinate));
            return Optional.of(new DurableVersionDefinitionSource.VersionDefinition(definition));
        };
        DurableProcessRuntimeManager manager = manager(store, new InMemoryDurableProcessRuntimeCache(1), source);
        ProcessRef.Version v1 = ProcessRef.version("test", "exact", "v1");
        ProcessRef.Version v2 = ProcessRef.version("test", "exact", "v2");
        DurableStore.RunProcess exact = manager.register(v1);
        DurableStore.RunProcess current = manager.register(v2);

        DurableProcessRuntimeManager restarted = manager(store, new InMemoryDurableProcessRuntimeCache(1), source);
        DurableProcessRuntime recovered = restarted.loadRuntime(exact.processId());

        assertThat(exact.processVersion()).isEqualTo(v1);
        assertThat(current.processId()).isNotEqualTo(exact.processId());
        assertThat(recovered.processId()).isEqualTo(exact.processId());
    }

    @Test
    void recoveryUsesStoredSemanticsWithoutConsultingTheAdmissionSource() {
        MemoryCatalogStore store = new MemoryCatalogStore();
        AtomicInteger sourceReads = new AtomicInteger();
        DurableVersionDefinitionSource source =
                version -> {
            sourceReads.incrementAndGet();
            return version.equals(PROCESS)
                    ? Optional.of(new DurableVersionDefinitionSource.VersionDefinition(DEFINITION))
                    : Optional.empty();
        };
        DurableProcessRuntimeManager admitting = manager(store, new InMemoryDurableProcessRuntimeCache(1), source);
        DurableStore.RunProcess process = admitting.register(PROCESS);

        DurableProcessRuntimeManager recovering =
                manager(store, new InMemoryDurableProcessRuntimeCache(1), DurableVersionDefinitionSource.empty());
        DurableProcessRuntime recovered = recovering.loadRuntime(process.processId());

        assertThat(sourceReads).hasValue(1);
        assertThat(recovered.processId()).isEqualTo(process.processId());
        assertThatThrownBy(() -> recovering.register(PROCESS))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.VERSION_NOT_FOUND));
    }

    @Test
    void changedDefinitionGetsANewExactProcessIdentity() {
        MemoryCatalogStore store = new MemoryCatalogStore();
        DurableProcessRuntimeManager manager = manager(store, new InMemoryDurableProcessRuntimeCache(2));
        ProcessDefinition.Inline process = definition("convention.process");
        DurableStore.RunProcess first = manager.register(process);
        ProcessDefinition.Inline changed = ProcessDefinition.inline(ProcessModelType.TBBPM, process.code(),
                definitionXml(process.code()).replace("80,0", "90,0"));

        DurableStore.RunProcess second = manager.register(changed);

        assertThat(second.processId()).isNotEqualTo(first.processId());
        assertThat(first.processVersion()).isNull();
        assertThat(second.processVersion()).isNull();
        assertThat(first)
            .extracting(DurableStore.RunProcess::namespace, DurableStore.RunProcess::processCode)
            .containsExactly(ProcessRef.DEFAULT_NAMESPACE, process.code());
    }

    @Test
    void localDefinitionLoadingUsesTheDurableFailureBoundary() {
        DurableProcessRuntimeManager manager =
                manager(new MemoryCatalogStore(), new InMemoryDurableProcessRuntimeCache(1));

        assertThatThrownBy(() -> manager.register(ProcessDefinition.classpath(ProcessModelType.TBBPM, "missing",
                "missing".replace(".", "/") + ".bpm")))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.INVALID_ARGUMENT));
    }

    @Test
    void admissionPersistsDistinctCallSitesWhilePreparingSharedMembersOnce() {
        MemoryCatalogStore store = new MemoryCatalogStore();
        DurableProcessRuntimeManager manager = manager(store, new InMemoryDurableProcessRuntimeCache(8));
        ProcessDefinition.Inline rootDefinition = ProcessDefinition.inline(ProcessModelType.TBBPM, "root",
                """
                <bpm code="root">
                  <start id="start" g="0,0,32,32"><transition to="first"/></start>
                  <bpmCall id="first" code="child" classpath="flows/child.bpm" g="50,0,32,32">
                    <transition to="second"/>
                  </bpmCall>
                  <bpmCall id="second" code="child" classpath="flows/child.bpm" g="100,0,32,32">
                    <transition to="end"/>
                  </bpmCall>
                  <end id="end" g="150,0,32,32"/>
                </bpm>
                """);
        DurableStore.RunProcess storedRoot = manager.register(rootDefinition);

        DurableStore.NewRun command = manager.createNewRun(ProcessRunId.random(), storedRoot, Map.of(), null);
        RunContinuation continuation = new RunContinuationCodec()
            .decode(command.continuation().payload(), storedRoot.processId(), manager::loadValueSerializer);
        LinkedHashSet<UUID> recoveryProcessIds = new LinkedHashSet<>(continuation.processCallTargets().values());
        recoveryProcessIds.add(storedRoot.processId());

        assertThat(continuation.processCallTargets()).hasSize(3);
        assertThat(command.recoveryProcessIds()).containsExactlyInAnyOrderElementsOf(recoveryProcessIds);
        assertThat(continuation.processCallTargets().keySet())
            .extracting(RunContinuation.ProcessCallSite::callSiteId)
            .containsExactlyInAnyOrder("first", "second", "grandchild");
    }

    @Test
    void admissionRejectsMappingsOutsideTheExactChildContract() {
        MemoryCatalogStore store = new MemoryCatalogStore();
        DurableProcessRuntimeManager manager = manager(store, new InMemoryDurableProcessRuntimeCache(4));
        ProcessDefinition.Inline rootDefinition = ProcessDefinition.inline(ProcessModelType.TBBPM, "root",
                """
                <bpm code="root">
                  <var name="request" dataType="java.lang.String" inOutType="param"/>
                  <start id="start" g="0,0,32,32"><transition to="child"/></start>
                  <bpmCall id="child" code="child" classpath="flows/child.bpm" g="50,0,32,32">
                    <input source="request" target="missing"/>
                    <transition to="end"/>
                  </bpmCall>
                  <end id="end" g="120,0,32,32"/>
                </bpm>
                """);
        DurableStore.RunProcess storedRoot = manager.register(rootDefinition);

        assertThatThrownBy(() -> manager.createNewRun(ProcessRunId.random(), storedRoot, Map.of("request", "value"),
                null))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(DurableErrorCode.INVALID_ARGUMENT);
                assertThat(failure).hasMessageContaining("input target 'missing' is not declared");
            });
    }

    @Test
    void exactVersionCallsFreezeMixedModelRecoveryClosureAtEveryEdge() {
        for (ProcessModelType rootType : List.of(ProcessModelType.TBBPM, ProcessModelType.BPMN)) {
            for (int depth : List.of(1, 2)) {
                verifyVersionGraph(rootType, depth, false);
                verifyVersionGraph(rootType, depth, true);
            }
        }
    }

    private void verifyVersionGraph(ProcessModelType rootType, int depth, boolean mixed) {
        MemoryCatalogStore store = new MemoryCatalogStore();
        Map<ProcessRef.Version, DurableVersionDefinitionSource.VersionDefinition> definitions = new LinkedHashMap<>();
        Map<ProcessRef.Version, Integer> reads = new LinkedHashMap<>();
        for (int i = 0; i <= depth; i++) {
            ProcessRef.Version ref = ProcessRef.version("test", "edge" + i, "v1");
            ProcessRef.Version child = ProcessRef.version("test", "edge" + (i + 1), "v1");
            ProcessModelType type = mixed && i == depth
                    ? (rootType == ProcessModelType.TBBPM ? ProcessModelType.BPMN : ProcessModelType.TBBPM)
                    : rootType;
            String xml;
            if (type == ProcessModelType.TBBPM) {
                xml = i == depth
                        ? definition(ref.code()).content()
                        : callDefinitionXml(ref.code(), child.code(), "version=\"v1\"");
            } else {
                xml = """
                        <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                                     xmlns:cf="http://www.compileflow.org" targetNamespace="https://compileflow.test">
                          <process id="%s" isExecutable="true">
                            <startEvent id="start"/><endEvent id="end"/>
                            %s
                          </process>
                        </definitions>
                        """
                    .formatted(ref.code(),
                            i == depth
                            ? "<sequenceFlow id=\"toEnd\" sourceRef=\"start\" targetRef=\"end\"/>"
                            : "<callActivity id=\"call\" calledElement=\"" + child.code() + "\" cf:version=\"v1\"/>"
                            + "<sequenceFlow id=\"toCall\" sourceRef=\"start\" targetRef=\"call\"/>"
                            + "<sequenceFlow id=\"toEnd\" sourceRef=\"call\" targetRef=\"end\"/>");
            }
            definitions.put(ref,
                    new DurableVersionDefinitionSource.VersionDefinition(ProcessDefinition.inline(type, ref.code(), xml),
                            i == depth ? Map.of() : Map.of("call", child)));
        }
        DurableProcessRuntimeManager manager = manager(store, new InMemoryDurableProcessRuntimeCache(4), ref -> {
            reads.merge(ref, 1, Integer::sum);
            return Optional.ofNullable(definitions.get(ref));
        });
        DurableStore.RunProcess root = manager.register(ProcessRef.version("test", "edge0", "v1"));
        var run = manager.createNewRun(ProcessRunId.random(), root, Map.of(), null);
        assertThat(run.recoveryProcessIds()).hasSize(depth + 1);
        DurableProcessRuntimeManager restarted = manager(store, new InMemoryDurableProcessRuntimeCache(4), ref -> {
            throw new AssertionError("Recovery must not resolve a Version");
        });
        for (var processId : run.recoveryProcessIds()) {
            assertThat(restarted.loadRuntime(processId)).isNotNull();
        }
        assertThat(reads.values())
            .hasSize(depth + 1)
            .allMatch(count -> count == 1);
    }

    @Test
    void versionedCallInheritsItsCallerNamespace() {
        MemoryCatalogStore store = new MemoryCatalogStore();
        ProcessRef.Version rootVersion = ProcessRef.version("commerce", "order", "v7");
        ProcessRef.Version childVersion = ProcessRef.version("commerce", "payment", "v3");
        ProcessDefinition.Inline root = ProcessDefinition.inline(ProcessModelType.TBBPM, rootVersion.code(),
                callDefinitionXml(rootVersion.code(), childVersion.code(), "version=\"v3\""));
        DurableVersionDefinitionSource source =
                version -> {
            if (version.equals(rootVersion)) {
                return Optional.of(
                        new DurableVersionDefinitionSource.VersionDefinition(root, Map.of("call", childVersion)));
            }
            if (version.equals(childVersion)) {
                return Optional.of(
                        new DurableVersionDefinitionSource.VersionDefinition(definition(childVersion.code())));
            }
            return Optional.empty();
        };
        DurableProcessRuntimeManager manager = manager(store, new InMemoryDurableProcessRuntimeCache(4), source);

        DurableStore.RunProcess storedRoot = manager.register(rootVersion);
        manager.createNewRun(ProcessRunId.random(), storedRoot, Map.of(), null);

        assertThat(store.byId.values()).anySatisfy(child -> assertThat(child.processCode()).isEqualTo("payment"));
    }

    @Test
    void directDefinitionMayUsePublishedChildVersion() {
        MemoryCatalogStore store = new MemoryCatalogStore();
        ProcessRef.Version childVersion = ProcessRef.version(ProcessRef.DEFAULT_NAMESPACE, "payment", "v3");
        DurableVersionDefinitionSource source =
                version -> version.equals(childVersion)
                ? Optional.of(new DurableVersionDefinitionSource.VersionDefinition(definition(childVersion.code())))
                : Optional.empty();
        DurableProcessRuntimeManager manager = manager(store, new InMemoryDurableProcessRuntimeCache(2), source);
        ProcessDefinition.Inline root = ProcessDefinition.inline(ProcessModelType.TBBPM, "order",
                callDefinitionXml("order", "payment", "version=\"v3\""));
        DurableStore.RunProcess storedRoot = manager.register(root);

        DurableStore.NewRun command = manager.createNewRun(ProcessRunId.random(), storedRoot, Map.of(), null);

        assertThat(command.recoveryProcessIds()).hasSize(2);
        assertThat(store.byId.values()).anySatisfy(child -> assertThat(child.processCode()).isEqualTo("payment"));
    }

    @Test
    void versionedBpmnParentCannotUseResourceChild() {
        ProcessRef.Version rootVersion = ProcessRef.version("commerce", "bpmn.parent", "v1");
        ProcessDefinition.Inline root = ProcessDefinition.inline(ProcessModelType.BPMN, rootVersion.code(),
                bpmnCallDefinitionXml(rootVersion.code(), "bpmn.child", "flows/bpmn-child.bpmn"));
        MemoryCatalogStore store = new MemoryCatalogStore();
        DurableProcessRuntimeManager manager =
                manager(store, new InMemoryDurableProcessRuntimeCache(4), versionSource(rootVersion, root));
        assertThatThrownBy(() -> manager.register(rootVersion))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.UNSUPPORTED_PROCESS));
    }

    @Test
    void versionedTbbpmParentCannotUseResourceChild() {
        ProcessRef.Version rootVersion = ProcessRef.version("commerce", "tbbpm.parent", "v1");
        ProcessDefinition.Inline root = ProcessDefinition.inline(ProcessModelType.TBBPM, rootVersion.code(),
                callDefinitionXml(rootVersion.code(), "child", "classpath=\"flows/child.bpm\""));
        MemoryCatalogStore store = new MemoryCatalogStore();
        DurableProcessRuntimeManager manager =
                manager(store, new InMemoryDurableProcessRuntimeCache(4), versionSource(rootVersion, root));
        assertThatThrownBy(() -> manager.register(rootVersion))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DurableErrorCode.UNSUPPORTED_PROCESS));
    }

    @Test
    void directDefinitionOwnsItsModelType() {
        MemoryCatalogStore store = new MemoryCatalogStore();
        DurableProcessRuntimeManager manager =
                manager(store, new InMemoryDurableProcessRuntimeCache(4), DurableVersionDefinitionSource.empty());
        ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.BPMN, "bpmn.local",
                """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                             targetNamespace="https://compileflow.alibaba.com/test">
                  <process id="bpmn.local" isExecutable="true">
                    <startEvent id="start"/>
                    <endEvent id="end"/>
                    <sequenceFlow id="toEnd" sourceRef="start" targetRef="end"/>
                  </process>
                </definitions>
                """);
        DurableStore.RunProcess stored = manager.register(definition);

        assertThat(store.findProcess(stored.processId()))
            .get()
            .extracting(DurableStore.StoredProcess::modelType)
            .isEqualTo(ProcessModelType.BPMN);
    }

    @Test
    void overDepthGraphsStopLoadingBeforeTheNextDefinitionForPreparationAndAdmission() {
        AtomicInteger reads = new AtomicInteger();
        DurableVersionDefinitionSource source =
                requested -> {
            reads.incrementAndGet();
            int index = Integer.parseInt(requested.code().substring(1));
            ProcessRef.Version child = ProcessRef.version("test", "p" + (index + 1), "v1");
            return Optional.of(
                    versionDefinition(requested, callDefinitionXml(requested.code(), child.code(), "version=\"v1\""),
                            Map.of("call", child)));
        };
        var store = new MemoryCatalogStore();
        var manager =
                manager(store, new InMemoryDurableProcessRuntimeCache(4), ProcessDefinitionConfig.defaults(), 2, source);
        var root = ProcessRef.version("test", "p0", "v1");

        assertThatThrownBy(() -> manager.prepare(root))
            .isInstanceOf(DurableProcessException.class)
            .hasMessageContaining("depth");
        assertThat(reads).hasValue(2);
        assertThat(store.byId).isEmpty();

        reads.set(0);
        var registered = manager.register(root);
        assertThatThrownBy(() -> manager.createNewRun(ProcessRunId.random(), registered, Map.of(), null))
            .isInstanceOf(DurableProcessException.class)
            .hasMessageContaining("depth");
        assertThat(reads).hasValue(2);
        assertThat(store.byId).hasSize(2);
    }

    @Test
    void mappingCompilationFailuresUseTheDurableErrorContract() {
        var definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "mapping",
                """
                <bpm code="mapping">
                  <var name="result" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="return"/>
                  <start id="start"><transition to="effect"/></start>
                  <autoTask id="effect">
                    <action type="class" execution="effect" class="java.util.Collections" method="emptyList">
                      <output target="result" dataType="java.util.List&lt;java.lang.Integer&gt;"/>
                    </action>
                    <transition to="end"/>
                  </autoTask>
                  <end id="end"/>
                </bpm>
                """);
        var store = new MemoryCatalogStore();
        var manager = manager(store, new InMemoryDurableProcessRuntimeCache(2), DurableVersionDefinitionSource.empty());
        assertThatThrownBy(() -> manager.prepare(definition))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(DurableErrorCode.UNSUPPORTED_PROCESS);
                assertThat(failure.getContext()).containsEntry("processCode", "mapping").containsEntry("causeCode",
                        "CF_COMPILE_002");
                assertThat(failure.getCause()).isInstanceOf(CompileFlowException.class);
            });
        assertThat(store.byId).isEmpty();
        var registered = manager.register(definition);
        assertThatThrownBy(() -> manager.createNewRun(ProcessRunId.random(), registered, Map.of(), null))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getContext())
                .containsEntry("causeCode", "CF_COMPILE_002"));
    }

    @Test
    void processCallDepthUsesTheLongestPathForSharedDescendants() {
        ProcessRef.Version root = ProcessRef.version("test", "depth-root", "v1");
        ProcessRef.Version first = ProcessRef.version("test", "depth-first", "v1");
        ProcessRef.Version second = ProcessRef.version("test", "depth-second", "v1");
        ProcessRef.Version bridge = ProcessRef.version("test", "depth-bridge", "v1");
        ProcessRef.Version shared = ProcessRef.version("test", "depth-shared", "v1");
        ProcessRef.Version leaf = ProcessRef.version("test", "depth-leaf", "v1");
        Map<ProcessRef.Version, DurableVersionDefinitionSource.VersionDefinition> definitions = Map.of(root,
                versionDefinition(root, twoCallDefinition(root.code(), first.code(), second.code()),
                        Map.of("first", first, "second", second)), first,
                versionDefinition(first, callDefinitionXml(first.code(), shared.code(), "version=\"v1\""),
                        Map.of("call", shared)), second,
                versionDefinition(second, callDefinitionXml(second.code(), bridge.code(), "version=\"v1\""),
                        Map.of("call", bridge)), bridge,
                versionDefinition(bridge, callDefinitionXml(bridge.code(), shared.code(), "version=\"v1\""),
                        Map.of("call", shared)), shared,
                versionDefinition(shared, callDefinitionXml(shared.code(), leaf.code(), "version=\"v1\""),
                        Map.of("call", leaf)), leaf,
                versionDefinition(leaf, definition(leaf.code()).content(), Map.of()));
        MemoryCatalogStore store = new MemoryCatalogStore();
        DurableVersionDefinitionSource source = requested -> Optional.ofNullable(definitions.get(requested));
        DurableProcessRuntimeManager manager =
                manager(store, new InMemoryDurableProcessRuntimeCache(8), ProcessDefinitionConfig.defaults(), 4, source);

        DurableStore.RunProcess storedRoot = manager.register(root);

        assertThatThrownBy(() -> manager.createNewRun(ProcessRunId.random(), storedRoot, Map.of(), null))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(DurableErrorCode.UNSUPPORTED_PROCESS);
                assertThat(failure).hasMessageContaining(root.code(), shared.code(), leaf.code());
            });
    }

    @Test
    void rejectsDefinitionsThatExceedTheDurableLimitBeforeParsing() {
        ProcessDefinitionConfig config =
                ProcessDefinitionConfig.builder().maxBytes(DurableStore.MAX_DEFINITION_BYTES + 1024).build();
        DurableProcessRuntimeManager manager = manager(new MemoryCatalogStore(),
                new InMemoryDurableProcessRuntimeCache(1), config, 32, DurableVersionDefinitionSource.empty());
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "too.large",
                "<bpm code=\"too.large\">" + " ".repeat(DurableStore.MAX_DEFINITION_BYTES) + "</bpm>");

        assertThatThrownBy(() -> manager.register(definition))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(DurableErrorCode.UNSUPPORTED_PROCESS);
                assertThat(failure).hasMessageContaining("Durable size limit");
            });
    }

    @Test
    void versionAdmissionHonorsTheConfiguredDefinitionLimit() {
        MemoryCatalogStore store = new MemoryCatalogStore();
        ProcessDefinitionConfig config = ProcessDefinitionConfig.builder().maxBytes(32).build();
        DurableProcessRuntimeManager manager =
                manager(store, new InMemoryDurableProcessRuntimeCache(1), config, 32, versionSource(PROCESS, DEFINITION));

        for (Runnable admission : List.<Runnable>of(() -> manager.register(DEFINITION), () -> manager.register(PROCESS))) {
            assertThatThrownBy(admission::run).isInstanceOfSatisfying(DurableProcessException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(DurableErrorCode.INVALID_ARGUMENT);
                assertThat(failure)
                    .hasRootCauseMessage(
                            "Process definition exceeds the configured size limit: code=" + PROCESS.code()
                            + ", source=inline content, maxBytes=32, observedBytes=" + DEFINITION.content().length());
            });
        }
        assertThat(store.byId).isEmpty();
    }

    @Test
    void versionAdmissionChecksTheDurableLimitBeforeParsing() {
        MemoryCatalogStore store = new MemoryCatalogStore();
        ProcessDefinitionConfig config =
                ProcessDefinitionConfig.builder().maxBytes(DurableStore.MAX_DEFINITION_BYTES + 1024).build();
        ProcessDefinition.Inline oversized = ProcessDefinition.inline(ProcessModelType.TBBPM, PROCESS.code(),
                "not XML" + " ".repeat(DurableStore.MAX_DEFINITION_BYTES));
        DurableProcessRuntimeManager manager =
                manager(store, new InMemoryDurableProcessRuntimeCache(1), config, 32, versionSource(PROCESS, oversized));

        assertThatThrownBy(() -> manager.register(PROCESS))
            .isInstanceOfSatisfying(DurableProcessException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(DurableErrorCode.UNSUPPORTED_PROCESS);
                assertThat(failure).hasMessageContaining("Durable size limit");
            });
        assertThat(store.byId).isEmpty();
    }

    @Test
    void recoveryDoesNotApplyNewAdmissionLimitsToStoredSemantics() {
        MemoryCatalogStore store = new MemoryCatalogStore();
        DurableStore.RunProcess process = manager(store, new InMemoryDurableProcessRuntimeCache(1))
            .register(DEFINITION);
        ProcessDefinitionConfig config = ProcessDefinitionConfig.builder().maxBytes(32).build();
        DurableProcessRuntimeManager recovering =
                manager(store, new InMemoryDurableProcessRuntimeCache(1), config, 32, version -> {
            throw new AssertionError("Recovery must not consult an admission source");
        });

        assertThat(recovering.loadRuntime(process.processId()).processId()).isEqualTo(process.processId());
    }

    private DurableProcessRuntimeManager manager(DurableCatalogStore store, DurableProcessRuntimeCache cache) {
        return manager(store, cache, DurableVersionDefinitionSource.empty());
    }

    private DurableProcessRuntimeManager manager(DurableCatalogStore store, DurableProcessRuntimeCache cache,
            DurableVersionDefinitionSource versionSource) {
        return manager(store, cache, ProcessDefinitionConfig.defaults(), 32, versionSource);
    }

    private DurableProcessRuntimeManager manager(DurableCatalogStore store, DurableProcessRuntimeCache cache,
            ProcessDefinitionConfig config, int maxCallDepth, DurableVersionDefinitionSource versionSource) {
        return new DurableProcessRuntimeManager(store, cache,
                new DurableInterpretedProgramCompiler(JavaDiagnosticsConfig.defaults()), config,
                getClass().getClassLoader(), maxCallDepth, versionSource);
    }

    private static DurableVersionDefinitionSource versionSource(ProcessRef.Version version,
            ProcessDefinition.Inline definition) {
        return requested -> requested.equals(version)
                ? Optional.of(new DurableVersionDefinitionSource.VersionDefinition(definition))
                : Optional.empty();
    }

    private static ProcessDefinition.Inline definition(String code) {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, code, definitionXml(code));
    }

    private static String definitionXml(String code) {
        return """
            <bpm code="%s">
              <start id="start" g="0,0,32,32"><transition to="end"/></start>
              <end id="end" g="80,0,32,32"/>
            </bpm>
            """
            .formatted(code);
    }

    private static String callDefinitionXml(String code, String childCode, String target) {
        return """
            <bpm code="%s">
              <start id="start" g="0,0,32,32"><transition to="call"/></start>
              <bpmCall id="call" code="%s" %s g="40,0,80,32"><transition to="end"/></bpmCall>
              <end id="end" g="140,0,32,32"/>
            </bpm>
            """
            .formatted(code, childCode, target);
    }

    private static String twoCallDefinition(String code, String first, String second) {
        return """
            <bpm code="%s">
              <start id="start" g="0,0,32,32"><transition to="first"/></start>
              <bpmCall id="first" code="%s" version="v1" g="40,0,80,32">
                <transition to="second"/>
              </bpmCall>
              <bpmCall id="second" code="%s" version="v1" g="140,0,80,32">
                <transition to="end"/>
              </bpmCall>
              <end id="end" g="240,0,32,32"/>
            </bpm>
            """
            .formatted(code, first, second);
    }

    private static DurableVersionDefinitionSource.VersionDefinition versionDefinition(ProcessRef.Version version,
            String definition, Map<String, ProcessRef.Version> callBindings) {
        return new DurableVersionDefinitionSource.VersionDefinition(ProcessDefinition.inline(ProcessModelType.TBBPM,
                        version.code(), definition), callBindings);
    }

    private static Throwable captureFailure(Runnable operation) {
        try {
            operation.run();
            return null;
        } catch (Throwable failure) {
            return failure;
        }
    }

    private static void awaitCompletableFutureWait(Thread thread) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            for (StackTraceElement frame : thread.getStackTrace()) {
                if (frame.getClassName().equals(CompletableFuture.class.getName())) {
                    return;
                }
            }
            Thread.sleep(10);
        }
        throw new AssertionError("Concurrent runtime loader did not wait for the active load");
    }

    private static String bpmnCallDefinitionXml(String code, String childCode, String classpath) {
        return """
            <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                         xmlns:cf="http://www.compileflow.org"
                         targetNamespace="https://compileflow.alibaba.com/test">
              <process id="%s" isExecutable="true">
                <startEvent id="start"/>
                <callActivity id="call" calledElement="%s" cf:classpath="%s"/>
                <endEvent id="end"/>
                <sequenceFlow id="toCall" sourceRef="start" targetRef="call"/>
                <sequenceFlow id="toEnd" sourceRef="call" targetRef="end"/>
              </process>
            </definitions>
            """
            .formatted(code, childCode, classpath);
    }

    private static final class MemoryCatalogStore implements DurableCatalogStore {
        private final Map<UUID, DurableStore.StoredProcess> byId = new LinkedHashMap<>();
        private final AtomicInteger processReads = new AtomicInteger();

        @Override
        public DurableStore.StoredProcess registerProcess(DurableStore.ProcessRegistration registration) {
            DurableStore.StoredProcess stored = new DurableStore.StoredProcess(registration.processId(),
                    registration.processCode(), registration.modelType(), registration.definitionBytes(),
                    registration.definitionDigest(), NOW);
            DurableStore.StoredProcess existing = byId.putIfAbsent(registration.processId(), stored);
            if (existing != null) {
                return existing;
            }
            byId.putIfAbsent(registration.processId(), stored);
            return stored;
        }

        @Override
        public Optional<DurableStore.StoredProcess> findProcess(UUID processId) {
            processReads.incrementAndGet();
            return Optional.ofNullable(byId.get(processId));
        }

        @Override
        public void checkAvailability() {
            // In-memory catalog is always available.
        }
    }

    private static final class BlockingMissingProcessStore implements DurableCatalogStore {
        private final CountDownLatch loadStarted = new CountDownLatch(1);
        private final CountDownLatch allowLoad = new CountDownLatch(1);
        private final AtomicInteger processReads = new AtomicInteger();

        @Override
        public DurableStore.StoredProcess registerProcess(DurableStore.ProcessRegistration registration) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<DurableStore.StoredProcess> findProcess(UUID processId) {
            processReads.incrementAndGet();
            loadStarted.countDown();
            try {
                if (!allowLoad.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("Timed out waiting to finish the runtime load");
                }
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Runtime load was interrupted", failure);
            }
            return Optional.empty();
        }

        @Override
        public void checkAvailability() {
            // In-memory catalog is always available.
        }
    }
}
