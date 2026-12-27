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
package com.alibaba.compileflow.durable.runtime.machine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.validation.DurablePayload;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.kernel.ResumePoint;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionInvocation;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.AwaitPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessCallPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.IterationPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.OperationPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.TimerPlan;
import com.alibaba.compileflow.engine.core.runtime.script.JavaSourceScriptExecutor;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.tbbpm.semantic.TbbpmSemanticFrontend;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import com.alibaba.compileflow.engine.tbbpm.model.TbbpmModel;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class DurableProcessEligibilityCheckerTest {
    private static final String GOLDEN_FIXTURE = "tbbpm-durable-v1/all-constructs.bpm";

    @Test
    void semanticVariantUniverseIsExplicitAndExhaustive() {
        assertThat(ProcessSemanticPlan.NodeKind.values())
            .containsExactlyInAnyOrder(ProcessSemanticPlan.NodeKind.START, ProcessSemanticPlan.NodeKind.END,
                    ProcessSemanticPlan.NodeKind.ACTIVITY, ProcessSemanticPlan.NodeKind.EXCLUSIVE_GATEWAY,
                    ProcessSemanticPlan.NodeKind.PARALLEL_GATEWAY, ProcessSemanticPlan.NodeKind.INCLUSIVE_GATEWAY,
                    ProcessSemanticPlan.NodeKind.BREAK, ProcessSemanticPlan.NodeKind.CONTINUE);
        assertThat(Set.of(OperationPlan.class.getPermittedSubclasses()))
            .containsExactlyInAnyOrder(ActionPlan.class, AwaitPlan.class, TimerPlan.class, ProcessCallPlan.class);
        assertThat(Set.of(IterationPlan.class.getPermittedSubclasses()))
            .containsExactlyInAnyOrder(IterationPlan.While.class, IterationPlan.ForEach.class);
        assertThat(Set.of(ActionInvocation.class.getPermittedSubclasses()))
            .containsExactlyInAnyOrder(ActionInvocation.ClassMethod.class, ActionInvocation.Bean.class,
                    ActionInvocation.Script.class);
    }

    @Test
    void completeTbbpmSourceFixtureLowersThroughTheSourceNeutralDurableTarget() throws IOException {
        TbbpmModel model = goldenFixture();
        ProcessSemanticPlan semantics = new TbbpmSemanticFrontend().compile(model);

        ScriptExecutorRegistry scripts = ScriptExecutorRegistry.from(List.of(new JavaSourceScriptExecutor()));
        DurableProcessCompiler compiler = new DurableProcessCompiler(scripts);
        assertThat(compiler.check(semantics).problems()).isEmpty();
        DurableMachinePlan plan = compiler.lower(semantics);
        List<String> resumeKeys = new ArrayList<>(plan
            .steps()
            .keySet()
            .stream()
            .map(nodeId -> ResumePoint.beforeElement(nodeId).key())
            .toList());
        resumeKeys.add(ResumePoint.afterElement("timer").key());
        resumeKeys.add(ResumePoint.afterElement("wait").key());
        resumeKeys.add(ResumePoint.afterElement("event").key());
        resumeKeys.add(ResumePoint.afterElement("child").key());
        resumeKeys.add(ResumePoint.atJoin("parallelJoin").key());
        resumeKeys.add(ResumePoint.atJoin("inclusiveJoin").key());
        assertThat(plan.resumes()).containsOnlyKeys(resumeKeys.toArray(String[]::new));
        assertThat(operationNodeIds(plan, TimerPlan.class)).containsExactly("timer");
        assertThat(operationNodeIds(plan, AwaitPlan.class)).containsExactlyInAnyOrder("wait", "event");
        assertThat(operationNodeIds(plan, ProcessCallPlan.class)).containsExactly("child");
    }

    @Test
    void preparationValidatesAndBindsEachExpressionOnce() throws IOException {
        ProcessSemanticPlan semantics = new TbbpmSemanticFrontend().compile(goldenFixture());
        AtomicInteger validations = new AtomicInteger();
        DurableExpressionValidator validator =
                (expression, visibleTypes, targetType) -> {
            validations.incrementAndGet();
            return List.of();
        };
        ScriptExecutorRegistry scripts = ScriptExecutorRegistry.from(List.of(new JavaSourceScriptExecutor()));
        new DurableProcessCompiler(scripts, validator, true).lower(semantics);

        assertThat(validations).hasValue(expressionCount(semantics));
    }

    @Test
    void acceptsAtPrefixedStringDefaultsAsLiterals() {
        TbbpmModel model = TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("durable.literal.default",
                    """
            <bpm code="durable.literal.default">
              <var name="value" dataType="java.lang.String" inOutType="param" defaultValue="@name"/>
              <start id="start"><transition to="end"/></start>
              <end id="end"/>
            </bpm>
            """
                        .getBytes(StandardCharsets.UTF_8)));
        ProcessSemanticPlan semantics = new TbbpmSemanticFrontend().compile(model);
        ScriptExecutorRegistry scripts = ScriptExecutorRegistry.from(List.of(new JavaSourceScriptExecutor()));
        assertThat(new DurableProcessCompiler(scripts).check(semantics).problems()).isEmpty();
    }

    @Test
    void rejectsElementIdentitiesThatCannotBePersisted() {
        String oversizedId = "n".repeat(129);
        ProcessSemanticPlan.NodePlan start = new ProcessSemanticPlan.NodePlan(oversizedId,
                ProcessSemanticPlan.NodeKind.START, ProcessSemanticPlan.ROOT_SCOPE_ID, null,
                List.of(new ProcessSemanticPlan.TransitionPlan("end", null, false)), null, null, null);
        ProcessSemanticPlan.NodePlan end = new ProcessSemanticPlan.NodePlan("end", ProcessSemanticPlan.NodeKind.END,
                ProcessSemanticPlan.ROOT_SCOPE_ID, null, List.of(), null, null, null);
        ProcessSemanticPlan semantics =
                new ProcessSemanticPlan("durable.id.bound", Map.of(), Map.of(oversizedId, start, "end", end));
        ScriptExecutorRegistry scripts = ScriptExecutorRegistry.from(List.of(new JavaSourceScriptExecutor()));
        assertThat(new DurableProcessCompiler(scripts).check(semantics).problems())
            .extracting(DurableProcessEligibility.Problem::code)
            .contains("DURABLE_ELEMENT_ID_TOO_LONG");

        String maximumId = "😀".repeat(128);
        ProcessSemanticPlan.NodePlan unicodeStart = new ProcessSemanticPlan.NodePlan(maximumId,
                ProcessSemanticPlan.NodeKind.START, ProcessSemanticPlan.ROOT_SCOPE_ID, null,
                List.of(new ProcessSemanticPlan.TransitionPlan("end", null, false)), null, null, null);
        ProcessSemanticPlan unicodeSemantics =
                new ProcessSemanticPlan("durable.unicode.id", Map.of(), Map.of(maximumId, unicodeStart, "end", end));

        assertThat(new DurableProcessCompiler(scripts).check(unicodeSemantics).problems())
            .extracting(DurableProcessEligibility.Problem::code)
            .doesNotContain("DURABLE_ELEMENT_ID_TOO_LONG");
    }

    @Test
    void stateVariableNameBoundsAgreeBetweenEligibilityAndLowering() {
        DurableProcessCompiler compiler = new DurableProcessCompiler();
        for (String variable : List.of("v".repeat(128), "v".repeat(129), "v".repeat(256), "𐐀".repeat(256))) {
            ProcessSemanticPlan semantics = variableNameSemantics(variable);
            assertThat(compiler.check(semantics).problems()).isEmpty();
            assertThat(compiler.lower(semantics).stateSchema().requireField(variable).name()).isEqualTo(variable);
        }
        ProcessSemanticPlan oversized = variableNameSemantics("v".repeat(257));
        assertThat(compiler.check(oversized).problems())
            .extracting(DurableProcessEligibility.Problem::code)
            .contains("DURABLE_VARIABLE_NAME_TOO_LONG");
        assertThatThrownBy(() -> compiler.lower(oversized))
            .isInstanceOf(DurableProcessEligibilityException.class)
            .hasMessageContaining("DURABLE_VARIABLE_NAME_TOO_LONG");
    }

    @Test
    void persistedStateNamesAndWaitSourcesShareTheJsonFieldContract() {
        for (var compiler : List.of(new DurableProcessCompiler(), DurableProcessCompiler.structural())) {
            // "$type" is a valid Process field name. The other reserved JSON keys contain '@'
            // and are already rejected by the Process frontends.
            ProcessSemanticPlan semantics = waitOutputSemantics(List.of("$type"));
            assertThat(compiler.check(semantics).problems())
                .singleElement()
                .satisfies(problem -> {
                    assertThat(problem.code()).isEqualTo("DURABLE_RESERVED_JSON_FIELD");
                    assertThat(problem.nodeId()).isEqualTo("wait");
                    assertThat(problem.message()).contains("$type");
                });
            assertThatThrownBy(() -> compiler.lower(semantics))
                .isInstanceOf(DurableProcessEligibilityException.class)
                .hasMessageContaining("DURABLE_RESERVED_JSON_FIELD")
                .hasMessageContaining("$type");
            assertThat(compiler.check(waitOutputSemantics(List.of("$typeName", "$Type"))).isEligible()).isTrue();
            var variable = variableNameSemantics("$type");
            assertThat(compiler.check(variable).problems())
                .extracting(DurableProcessEligibility.Problem::code)
                .containsExactly("DURABLE_RESERVED_JSON_FIELD");
            assertThatThrownBy(() -> compiler.lower(variable))
                .isInstanceOf(DurableProcessEligibilityException.class)
                .hasMessageContaining("$type");
        }
    }

    @Test
    void reservedKeyAppliesToPersistedEffectInputOnly() {
        String xml =
                """
            <bpm code="durable.action.fields">
              <start id="start"><transition to="send"/></start>
              <autoTask id="send">
                <action type="class" execution="%s" class="example.Work" method="apply">
                  <input target="$type" dataType="java.lang.String" value="constant"/>
                </action>
                <transition to="end"/>
              </autoTask>
              <end id="end"/>
            </bpm>
            """;
        for (String execution : List.of("effect", "replayable")) {
            var source =
                    FlowSource.of("durable.action.fields", xml.formatted(execution).getBytes(StandardCharsets.UTF_8));
            var semantics = new TbbpmSemanticFrontend().compile(TbbpmXmlParser.getInstance().parse(source));
            var problems = DurableProcessCompiler.structural().check(semantics).problems();
            if ("effect".equals(execution)) {
                assertThat(problems)
                    .extracting(DurableProcessEligibility.Problem::code)
                    .containsExactly("DURABLE_RESERVED_JSON_FIELD");
            } else {
                assertThat(problems).isEmpty();
            }
        }
    }

    @Test
    void waitOutputSourceBoundsMatchCompletionPayloadAndCountUnicodeCodePoints() {
        DurableProcessCompiler compiler = new DurableProcessCompiler();
        for (String source :
                List.of("$typeName", "a".repeat(DurablePayload.MAX_KEY_CHARACTERS),
                        "𐐀".repeat(DurablePayload.MAX_KEY_CHARACTERS))) {
            ProcessSemanticPlan semantics = waitOutputSemantics(List.of(source));
            assertThat(compiler.check(semantics).problems()).isEmpty();
            DurableValueSerializer serializer = new DurableValueSerializer(compiler.lower(semantics));
            Map<String, Object> payload = DurablePayload.immutablePayload(Map.of(source, "accepted"), "result");
            assertThat(serializer.decodeWaitPayload("wait", serializer.encodeWaitPayload("wait", payload))).isEqualTo(
                    payload);
        }
        for (String source :
                List.of("a".repeat(DurablePayload.MAX_KEY_CHARACTERS + 1),
                        "𐐀".repeat(DurablePayload.MAX_KEY_CHARACTERS + 1))) {
            ProcessSemanticPlan semantics = waitOutputSemantics(List.of(source));
            for (DurableProcessCompiler target : List.of(compiler, DurableProcessCompiler.structural())) {
                assertThat(target.check(semantics).problems())
                    .extracting(DurableProcessEligibility.Problem::code)
                    .contains("DURABLE_WAIT_OUTPUT_SOURCE_TOO_LONG");
                assertThatThrownBy(() -> target.lower(semantics))
                    .isInstanceOf(DurableProcessEligibilityException.class)
                    .hasMessageContaining("DURABLE_WAIT_OUTPUT_SOURCE_TOO_LONG");
            }
            assertThatThrownBy(() -> DurablePayload.immutablePayload(Map.of(source, "rejected"), "result"))
                .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void waitOutputCountCannotExceedTheClosedCompletionPayloadLimit() {
        DurableProcessCompiler compiler = new DurableProcessCompiler();
        List<String> sources =
                IntStream
            .range(0, DurablePayload.MAX_INPUT_ENTRIES)
            .mapToObj(index -> "field" + index)
            .toList();
        ProcessSemanticPlan semantics = waitOutputSemantics(sources);
        assertThat(compiler.check(semantics).problems()).isEmpty();
        DurableValueSerializer serializer = new DurableValueSerializer(compiler.lower(semantics));
        Map<String, Object> payload = new LinkedHashMap<>();
        sources.forEach(source -> payload.put(source, "accepted"));
        Map<String, Object> admitted = DurablePayload.immutablePayload(payload, "result");
        assertThat(serializer.decodeWaitPayload("wait", serializer.encodeWaitPayload("wait", admitted))).isEqualTo(
                admitted);

        List<String> oversizedSources = new ArrayList<>(sources);
        oversizedSources.add("extraField");
        ProcessSemanticPlan oversized = waitOutputSemantics(oversizedSources);
        for (DurableProcessCompiler target : List.of(compiler, DurableProcessCompiler.structural())) {
            assertThat(target.check(oversized).problems())
                .extracting(DurableProcessEligibility.Problem::code)
                .contains("DURABLE_WAIT_OUTPUT_LIMIT_EXCEEDED");
            assertThatThrownBy(() -> target.lower(oversized))
                .isInstanceOf(DurableProcessEligibilityException.class)
                .hasMessageContaining("DURABLE_WAIT_OUTPUT_LIMIT_EXCEEDED");
        }
        payload.put("extraField", "rejected");
        assertThatThrownBy(() -> DurablePayload.immutablePayload(payload, "result"))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void waitOutputNamesMustFitTheSharedCompletionEncodingBudget() {
        for (String character : List.of("界", "𐐀")) {
            List<String> sources = IntStream
                .range(0, 400)
                .mapToObj(index -> character.repeat(252) + String.format(java.util.Locale.ROOT, "%04d", index))
                .toList();
            ProcessSemanticPlan semantics = waitOutputSemantics(sources);
            for (DurableProcessCompiler compiler : List.of(new DurableProcessCompiler(),
                    DurableProcessCompiler.structural())) {
                assertThat(compiler.check(semantics).problems())
                    .extracting(DurableProcessEligibility.Problem::code)
                    .containsExactly("DURABLE_WAIT_OUTPUT_LIMIT_EXCEEDED");
                assertThatThrownBy(() -> compiler.lower(semantics))
                    .isInstanceOf(DurableProcessEligibilityException.class)
                    .hasMessageContaining("JSON bytes");
            }
        }
    }

    @Test
    void waitOutputBudgetAccountsForTheShortestValueOfEachKnownType() {
        Map<String, Object> shortest = Map.of("Boolean", true, "java.lang.String", "", "java.lang.Double", 0.0,
                "java.lang.Character", 'a', "java.util.List&lt;Integer&gt;", List.of());
        shortest.forEach((type, value) -> {
            int valueBytes = value instanceof Boolean ? 4 : value instanceof String || value instanceof List<?> ? 2 : 3;
            List<String> sources = new ArrayList<>();
            Map<String, Object> payload = new LinkedHashMap<>();
            for (int index = 0; index < 1024; index++) {
                String name =
                        "x".repeat((index == 0 ? 247 : 248) - valueBytes)
                        + String.format(java.util.Locale.ROOT, "%04d", index);
                sources.add(name);
                payload.put(name, value);
            }
            var compiler = new DurableProcessCompiler();
            var plan = compiler.lower(waitOutputSemantics(sources, type));
            var serializer = new DurableValueSerializer(plan);
            byte[] encoded = serializer.encodeWaitPayload("wait", payload);
            assertThat(encoded).hasSize(DurablePayload.defaultMaxEncodedBytes());
            assertThat(serializer.decodeWaitPayload("wait", encoded)).isEqualTo(payload);

            sources.set(0, "x" + sources.get(0));
            var tooLarge = waitOutputSemantics(sources, type);
            for (var target : List.of(compiler, DurableProcessCompiler.structural())) {
                assertThat(target.check(tooLarge).problems())
                    .extracting(DurableProcessEligibility.Problem::code)
                    .containsExactly("DURABLE_WAIT_OUTPUT_LIMIT_EXCEEDED");
                assertThatThrownBy(() -> target.lower(tooLarge))
                    .isInstanceOf(DurableProcessEligibilityException.class)
                    .hasMessageContaining("262145 JSON bytes");
            }
        });
    }

    @Test
    void waitOutputNameBudgetAllowsTheExactCodecByteLimit() {
        List<String> sources = new ArrayList<>();
        for (int index = 0; index < 1024; index++) {
            sources.add("x".repeat(index == 0 ? 246 : 247) + String.format(java.util.Locale.ROOT, "%04d", index));
        }
        ProcessSemanticPlan impossible = waitOutputSemantics(sources, "java.lang.Boolean");
        assertThatThrownBy(() -> new DurableProcessCompiler().lower(impossible))
            .isInstanceOf(DurableProcessEligibilityException.class)
            .hasMessageContaining("265216 JSON bytes");
        ProcessSemanticPlan semantics = waitOutputSemantics(sources, "java.lang.Integer");
        DurableProcessCompiler compiler = new DurableProcessCompiler();
        assertThat(compiler.check(semantics).problems()).isEmpty();
        DurableMachinePlan plan = compiler.lower(semantics);
        DurableValueSerializer serializer = new DurableValueSerializer(plan);
        Map<String, Object> payload = new LinkedHashMap<>();
        sources.forEach(source -> payload.put(source, 0));
        byte[] encoded = serializer.encodeWaitPayload("wait", payload);
        assertThat(encoded).hasSize(262144);
        assertThat(serializer.decodeWaitPayload("wait", encoded)).isEqualTo(payload);

        DurableValueSerializer.Limits limits = DurableValueSerializer.Limits.defaults();
        assertThat(encoded.length).isEqualTo(limits.maxBytes()).isEqualTo(DurablePayload.defaultMaxEncodedBytes());
        DurableValueSerializer oneByteLarger = new DurableValueSerializer(plan,
                new DurableValueSerializer.Limits(limits.maxBytes() + 1, limits.maxDepth(), limits.maxTokens(),
                        limits.maxCollectionEntries(), limits.maxStringBytes(), limits.maxNameBytes(),
                        limits.maxNumberCharacters()), getClass().getClassLoader());
        payload.put(sources.get(0), 10);
        assertThat(oneByteLarger.encodeWaitPayload("wait", payload)).hasSize(262145);
        assertThatThrownBy(() -> serializer.encodeWaitPayload("wait", payload))
            .isInstanceOf(com.alibaba.compileflow.durable.runtime.codec.DurableEncodingLimitException.class)
            .hasMessageContaining("byte limit");

        sources.set(0, "x" + sources.get(0));
        ProcessSemanticPlan oversized = waitOutputSemantics(sources, "java.lang.Integer");
        for (DurableProcessCompiler target : List.of(compiler, DurableProcessCompiler.structural())) {
            assertThat(target.check(oversized).problems())
                .extracting(DurableProcessEligibility.Problem::code)
                .containsExactly("DURABLE_WAIT_OUTPUT_LIMIT_EXCEEDED");
            assertThatThrownBy(() -> target.lower(oversized))
                .isInstanceOf(DurableProcessEligibilityException.class)
                .hasMessageContaining("262145 JSON bytes");
        }
    }

    @Test
    void foreachItemsAndCopiedActionInputsRequireConcreteTypeArguments() {
        String source =
                """
            <bpm code="durable.wildcards">
              <var name="batches" dataType="java.util.List&lt;java.util.List&lt;String&gt;&gt;" inOutType="param"/>
              <start id="start"><transition to="outer"/></start>
              <foreach id="outer" collection="batches" item="batch" itemType="java.util.List&lt;? extends String&gt;">
                <transition to="end"/>
                <start id="outerStart"><transition to="copy"/></start>
                <autoTask id="copy">
                  <action type="class" execution="%s" class="java.util.Collections" method="unmodifiableList">
                    <input target="values" source="batch" dataType="java.util.List&lt;?&gt;"/>
                  </action>
                  <transition to="outerEnd"/>
                </autoTask>
                <end id="outerEnd"/>
              </foreach>
              <end id="end"/>
            </bpm>
            """;
        for (String execution : List.of("effect", "replayable")) {
            var model = TbbpmXmlParser
                .getInstance()
                .parse(FlowSource.of("durable.wildcards", source.formatted(execution).getBytes(StandardCharsets.UTF_8)));
            var semantics = new TbbpmSemanticFrontend().compile(model);
            var problems = DurableProcessCompiler.structural().check(semantics).problems();
            assertThat(problems)
                .extracting(DurableProcessEligibility.Problem::code)
                .containsExactly("DURABLE_WILDCARD_TYPE_UNSUPPORTED", "DURABLE_WILDCARD_TYPE_UNSUPPORTED");
            assertThat(problems).extracting(DurableProcessEligibility.Problem::nodeId).containsExactlyInAnyOrder("outer",
                    "copy");
        }
    }

    @Test
    void lexicalCollectionNameIsNotAPersistedStateField() {
        String lexicalName = "batch".repeat(60);
        String source = """
            <bpm code="durable.lexical.name">
              <var name="batches" dataType="java.util.List" inOutType="param"/>
              <start id="start"><transition to="outer"/></start>
              <foreach id="outer" collection="batches" item="%1$s" itemType="java.util.List">
                <transition to="end"/>
                <start id="outerStart"><transition to="inner"/></start>
                <foreach id="inner" execution="parallel" collection="%1$s" item="value" itemType="java.lang.String">
                  <transition to="outerEnd"/>
                  <start id="innerStart"><transition to="innerEnd"/></start>
                  <end id="innerEnd"/>
                </foreach>
                <end id="outerEnd"/>
              </foreach>
              <end id="end"/>
            </bpm>
            """
            .formatted(lexicalName);
        TbbpmModel model = TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("durable.lexical.name", source.getBytes(StandardCharsets.UTF_8)));
        ProcessSemanticPlan semantics = new TbbpmSemanticFrontend().compile(model);
        DurableProcessCompiler compiler = new DurableProcessCompiler();

        assertThat(compiler.check(semantics).problems()).isEmpty();
        DurableMachinePlan plan = compiler.lower(semantics);
        assertThat(plan.stateSchema().fields()).hasSize(1);
        assertThat((DurableMachinePlan.Iteration.ForEach) plan.requireIteration("inner")).satisfies(loop -> {
            assertThat(loop.collectionVariable()).isEqualTo(lexicalName);
            assertThat(loop.collectionOwnerIterationId()).isEqualTo("outer");
        });
    }

    private static ProcessSemanticPlan variableNameSemantics(String variable) {
        String source = """
            <bpm code="durable.variable.bound">
              <var name="%s" dataType="java.lang.Integer" inOutType="param"/>
              <start id="start"><transition to="end"/></start>
              <end id="end"/>
            </bpm>
            """
            .formatted(variable);
        TbbpmModel model = TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("durable.variable.bound", source.getBytes(StandardCharsets.UTF_8)));
        return new TbbpmSemanticFrontend().compile(model);
    }

    private static ProcessSemanticPlan waitOutputSemantics(List<String> sources) {
        return waitOutputSemantics(sources, "java.lang.String");
    }

    private static ProcessSemanticPlan waitOutputSemantics(List<String> sources, String targetType) {
        StringBuilder variables = new StringBuilder();
        StringBuilder outputs = new StringBuilder();
        for (int index = 0; index < sources.size(); index++) {
            String target = "value" + index;
            variables
                .append("<var name=\"")
                .append(target)
                .append("\" dataType=\"")
                .append(targetType)
                .append("\" inOutType=\"return\"/>");
            outputs.append("<output source=\"").append(sources.get(index)).append("\" target=\"").append(target).append(
                    "\"/>");
        }
        String source = """
            <bpm code="durable.wait.output.bounds">
              %s
              <start id="start"><transition to="wait"/></start>
              <waitTask id="wait">%s<transition to="end"/></waitTask>
              <end id="end"/>
            </bpm>
            """
            .formatted(variables, outputs);
        TbbpmModel model = TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("durable.wait.output.bounds", source.getBytes(StandardCharsets.UTF_8)));
        return new TbbpmSemanticFrontend().compile(model);
    }

    private TbbpmModel goldenFixture() throws IOException {
        ClassLoader loader = getClass().getClassLoader();
        try (InputStream input = loader.getResourceAsStream(GOLDEN_FIXTURE)) {
            assertThat(input).as("golden fixture resource").isNotNull();
            byte[] bytes = Objects.requireNonNull(input).readAllBytes();
            return TbbpmXmlParser.getInstance().parse(FlowSource.of("durable.protocol.all-constructs", bytes));
        }
    }

    private static List<String> operationNodeIds(DurableMachinePlan plan, Class<?> operationType) {
        return plan
            .semanticPlan()
            .getNodes()
            .values()
            .stream()
            .filter(node -> operationType.isInstance(node.operation()))
            .map(ProcessSemanticPlan.NodePlan::id)
            .toList();
    }

    private static int expressionCount(ProcessSemanticPlan semantics) {
        int count = 0;
        for (ProcessSemanticPlan.NodePlan node : semantics.getNodes().values()) {
            count += node.controlCondition() == null ? 0 : 1;
            count += (int) node
                .outgoingTransitions()
                .stream()
                .filter(transition -> transition.condition() != null)
                .count();
            count += node.iteration() instanceof IterationPlan.While ? 1 : 0;
            count += node.operation() instanceof TimerPlan timer && !timer.isLiteral() ? 1 : 0;
        }
        return count;
    }
}
