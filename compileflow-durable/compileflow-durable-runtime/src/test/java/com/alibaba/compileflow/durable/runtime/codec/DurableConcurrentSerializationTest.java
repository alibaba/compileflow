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
package com.alibaba.compileflow.durable.runtime.codec;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.runtime.kernel.BranchActivation;
import com.alibaba.compileflow.durable.runtime.kernel.ConcurrentBranchFrame;
import com.alibaba.compileflow.durable.runtime.kernel.ConcurrentFork;
import com.alibaba.compileflow.durable.runtime.kernel.ConcurrentFrontierOperations;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.InvalidDurableStateException;
import com.alibaba.compileflow.durable.runtime.kernel.ResumePoint;
import com.alibaba.compileflow.durable.runtime.program.DurableCompilerTestSupport;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class DurableConcurrentSerializationTest {
    private static final ResumePoint POSITION = ResumePoint.beforeElement("approval");

    @Test
    void allSupportedFrontiersFitWithOneSharedSelectionAndBaseline() {
        DurableValueSerializer serializer = serializer("java.lang.String");
        Map<String, Object> baseline = Map.of("value", "x".repeat(16 * 1024));
        List<BranchActivation> selected = IntStream
            .range(0, ContinuationSnapshot.MAX_FRONTIERS)
            .mapToObj(index -> new BranchActivation(index * 3, "approval"))
            .toList();
        List<FrontierSnapshot> branches = ConcurrentFrontierOperations.fork(FrontierSnapshot.root(POSITION, baseline,
                        List.of()), "fork", "join", selected);
        ContinuationSnapshot source = new ContinuationSnapshot(branches);

        byte[] encoded = serializer.encode(source);

        assertThat(encoded.length).isLessThan(DurableValueSerializer.Limits.defaults().maxBytes());
        var root = JsonMapper.builder().build().readTree(encoded);
        assertThat(root.get("forks").size()).isOne();
        assertThat(root.get("forks").get(0).get("selected").size()).isEqualTo(ContinuationSnapshot.MAX_FRONTIERS);
        root
            .get("frontiers")
            .forEach(frontier -> assertThat(frontier.get("variables").isEmpty()).isTrue());
        ContinuationSnapshot restored = serializer.decode(encoded);
        assertThat(restored.frontiers()).hasSize(ContinuationSnapshot.MAX_FRONTIERS);
        ConcurrentFork owner = frame(restored.frontiers().get(0), 0).fork();
        for (int index = 0; index < restored.frontiers().size(); index++) {
            FrontierSnapshot frontier = restored.frontiers().get(index);
            assertThat(frame(frontier, 0).fork()).isSameAs(owner);
            assertThat(frame(frontier, 0).activation().ordinal()).isEqualTo(index * 3);
            assertThat(frontier.variables()).containsEntry("value", baseline.get("value"));
        }
        assertThat(serializer.encode(restored)).containsExactly(encoded);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.00", "null", "1.0"})
    void deltasPreserveTypedValuesNullAndExplicitSameValueWriteConflicts(String value) {
        DurableValueSerializer serializer = serializer("java.math.BigDecimal");
        Map<String, Object> baseline = Map.of("value", new BigDecimal("1.0"));
        List<FrontierSnapshot> branches = ConcurrentFrontierOperations.fork(FrontierSnapshot.root(POSITION, baseline,
                        List.of()), "fork", "join", selected());
        Map<String, Object> changed = new LinkedHashMap<>();
        changed.put("value", "null".equals(value) ? null : new BigDecimal(value));
        FrontierSnapshot first =
                ConcurrentFrontierOperations.progress(branches.get(0), POSITION, changed, List.of(), Set.of("value"));
        FrontierSnapshot second =
                ConcurrentFrontierOperations.progress(branches.get(1), POSITION, baseline, List.of(), Set.of("value"));
        byte[] encoded = serializer.encode(new ContinuationSnapshot(List.of(first, second)));
        ContinuationSnapshot restored = serializer.decode(encoded);
        assertThat(restored.frontiers().get(0).variables().get("value")).isEqualTo(changed.get("value"));
        assertThat(((BigDecimal) restored.frontiers().get(1).variables().get("value")).scale()).isOne();
        assertThat(frame(restored.frontiers().get(1), 0).writtenVariables()).containsExactly("value");
        assertThat(serializer.encode(restored)).containsExactly(encoded);

        List<FrontierSnapshot> parked = restored
            .frontiers()
            .stream()
            .map(frontier -> ConcurrentFrontierOperations.parkAtJoin(frontier, "join", frontier.variables(),
                    frontier.scopeFrames(), Set.of()))
            .toList();
        var joined = ConcurrentFrontierOperations.completeJoin(parked, parked.get(0), "end", List.of());
        assertThat(joined.outcome()).isInstanceOf(FrontierStepResult.Failed.class);
        assertThat(((FrontierStepResult.Failed) joined.outcome()).code()).isEqualTo(
                "CONCURRENT_VARIABLE_WRITE_CONFLICT");
    }

    @Test
    void nestedForksShareAncestryWithoutHashingOrComparingBusinessValues() {
        DurableValueSerializer serializer = serializer(NoEqualityValue.class.getName());
        Map<String, Object> baseline = Map.of("value", new NoEqualityValue(7));
        List<FrontierSnapshot> outer = ConcurrentFrontierOperations.fork(FrontierSnapshot.root(POSITION, baseline,
                        List.of()), "outer", "outerJoin", selected());
        List<FrontierSnapshot> inner = ConcurrentFrontierOperations.fork(outer.get(0), "inner", "innerJoin", selected());
        ContinuationSnapshot source = new ContinuationSnapshot(List.of(inner.get(1), outer.get(1), inner.get(0)));

        byte[] encoded = serializer.encode(source);
        ContinuationSnapshot restored = serializer.decode(encoded);

        assertThat(JsonMapper.builder().build().readTree(encoded).get("forks").size()).isEqualTo(2);
        assertThat(restored.frontiers())
            .extracting(FrontierSnapshot::frontierId)
            .containsExactlyElementsOf(source.frontiers().stream().map(FrontierSnapshot::frontierId).toList());
        ConcurrentFork outerOwner = frame(restored.frontiers().get(0), 0).fork();
        assertThat(frame(restored.frontiers().get(1), 0).fork()).isSameAs(outerOwner);
        assertThat(frame(restored.frontiers().get(2), 0).fork()).isSameAs(outerOwner);
        ConcurrentFork innerOwner = frame(restored.frontiers().get(0), 1).fork();
        assertThat(frame(restored.frontiers().get(2), 1).fork()).isSameAs(innerOwner);
        assertThat(innerOwner).isNotSameAs(outerOwner);
        assertThat(((NoEqualityValue) innerOwner.baselineVariables().get("value")).value()).isEqualTo(7);
        assertThat(serializer.encode(restored)).containsExactly(encoded);

        List<FrontierSnapshot> innerArrivals = List
            .of(restored.frontiers().get(0), restored.frontiers().get(2))
            .stream()
            .map(frontier -> ConcurrentFrontierOperations.parkAtJoin(frontier, "innerJoin", frontier.variables(),
                    frontier.scopeFrames(), Set.of()))
            .toList();
        FrontierSnapshot joinedInner = ConcurrentFrontierOperations.join(innerArrivals, "innerJoin", "approval");
        ContinuationSnapshot afterJoin = new ContinuationSnapshot(List.of(restored.frontiers().get(1), joinedInner));
        byte[] joinedBytes = serializer.encode(afterJoin);
        ContinuationSnapshot restoredJoin = serializer.decode(joinedBytes);
        assertThat(restoredJoin.frontiers())
            .extracting(FrontierSnapshot::frontierId)
            .containsExactly(outer.get(1).frontierId(), outer.get(0).frontierId());
        assertThat(JsonMapper.builder().build().readTree(joinedBytes).get("forks").size()).isOne();
        assertThat(serializer.encode(restoredJoin)).containsExactly(joinedBytes);
    }

    @Test
    void rejectsInvalidForkReferencesDuplicateOwnersUnusedOwnersAndUnknownWrites() {
        DurableValueSerializer serializer = serializer("java.lang.String");
        Map<String, Object> baseline = Map.of("value", "accepted");
        ContinuationSnapshot snapshot = new ContinuationSnapshot(ConcurrentFrontierOperations.fork(FrontierSnapshot.root(POSITION,
                        baseline, List.of()), "fork", "join", selected()));
        byte[] encoded = serializer.encode(snapshot);
        List<Consumer<ObjectNode>> corruptions = new ArrayList<>();
        corruptions.add(root -> firstBranch(root).put("fork", -1));
        corruptions.add(root -> firstBranch(root).put("fork", 1));
        corruptions.add(root -> firstBranch(root).put("fork", "0"));
        corruptions.add(root -> root.get("forks").asArray().add(root.get("forks").get(0).deepCopy()));
        corruptions.add(root -> {
            ObjectNode unused = root.get("forks").get(0).deepCopy().asObject();
            unused.put("splitId", "unused");
            root.get("forks").asArray().add(unused);
        });
        corruptions.add(root -> root.get("forks").get(0).get("selected").get(0).asObject().put("ordinal", 1));
        corruptions.add(root -> firstBranch(root).get("writes").asArray().add("undeclared"));
        corruptions.add(root -> root.remove("forks"));
        var json = JsonMapper.builder().build();
        for (Consumer<ObjectNode> corruption : corruptions) {
            ObjectNode root = json.readTree(encoded).asObject();
            corruption.accept(root);
            byte[] changed = json.writeValueAsBytes(root);
            assertThat(changed).isNotEqualTo(encoded);
            assertThatThrownBy(() -> serializer.decode(changed)).isInstanceOf(InvalidDurableStateException.class);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsAMissingSelectedBranchAtEveryForkDepth(boolean nestedBranch) {
        DurableValueSerializer serializer = serializer("java.lang.String");
        FrontierSnapshot root = FrontierSnapshot.root(POSITION, Map.of("value", "accepted"), List.of());
        List<FrontierSnapshot> outer = ConcurrentFrontierOperations.fork(root, "outer", "outerJoin", selected());
        List<FrontierSnapshot> inner = ConcurrentFrontierOperations.fork(outer.get(0), "inner", "innerJoin", selected());
        ContinuationSnapshot complete = new ContinuationSnapshot(List.of(inner.get(0), outer.get(1), inner.get(1)));
        byte[] encoded = serializer.encode(complete);
        assertThat(serializer.decode(encoded).frontiers()).hasSize(3);

        var json = JsonMapper.builder().build();
        ObjectNode damaged = json.readTree(encoded).asObject();
        damaged.get("frontiers").asArray().remove(nestedBranch ? 2 : 1);

        assertThatThrownBy(() -> serializer.decode(json.writeValueAsBytes(damaged)))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessageContaining("selected branch");
    }

    private static ObjectNode firstBranch(ObjectNode root) {
        return root.get("frontiers").get(0).get("branches").get(0).asObject();
    }

    private static List<BranchActivation> selected() {
        return List.of(new BranchActivation(0, "approval"), new BranchActivation(1, "approval"));
    }

    private static ConcurrentBranchFrame frame(FrontierSnapshot frontier, int index) {
        return (ConcurrentBranchFrame) frontier.branchFrames().get(index);
    }

    private DurableValueSerializer serializer(String type) {
        String source = """
                <bpm code="snapshot.forks">
                  <var name="value" dataType="%s" inOutType="param"/>
                  <start id="start"><transition to="approval"/></start>
                  <waitTask id="approval"><transition to="end"/></waitTask>
                  <end id="end"/>
                </bpm>
                """
            .formatted(type);
        var model =
                TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("snapshot.forks", source.getBytes(StandardCharsets.UTF_8)));
        return new DurableValueSerializer(DurableCompilerTestSupport.lower(model));
    }

    public record NoEqualityValue(int value) {
        @Override
        public boolean equals(Object other) {
            throw new AssertionError("Business equality must not identify a fork");
        }

        @Override
        public int hashCode() {
            throw new AssertionError("Business hashCode must not identify a fork");
        }
    }
}
