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

import com.alibaba.compileflow.durable.runtime.kernel.InvalidDurableStateException;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.runtime.kernel.BranchActivation;
import com.alibaba.compileflow.durable.runtime.kernel.ConcurrentBranchFrame;
import com.alibaba.compileflow.durable.runtime.kernel.ConcurrentFork;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierId;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.ResumePoint;
import com.alibaba.compileflow.durable.runtime.program.DurableCompilerTestSupport;
import com.alibaba.compileflow.durable.runtime.machine.DurableMachinePlan;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class DurableStateContractTest {
    private static final ResumePoint POSITION = ResumePoint.afterElement("approval");

    @Test
    void materializedStateRejectsMissingFieldsInsteadOfInventingNulls() {
        var serializer = new DurableValueSerializer(
                waitMachine(
                        """
            <var name="approved" dataType="java.lang.Boolean" inOutType="param"/>
            <var name="note" dataType="java.lang.String" inOutType="inner"/>
            """));
        Map<String, Object> incomplete = Map.of("approved", true);
        assertThatThrownBy(() -> serializer.encode(new ContinuationSnapshot(POSITION, incomplete, List.of())))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessageContaining("every declared field");

        Map<String, Object> complete = new LinkedHashMap<>(incomplete);
        complete.put("note", null);
        ContinuationSnapshot snapshot = new ContinuationSnapshot(POSITION, complete, List.of());
        assertThat(serializer.decode(serializer.encode(snapshot))).isEqualTo(snapshot);
        assertThat(serializer.decode(serializer.encode(ContinuationSnapshot.start(incomplete))).variables())
            .isEqualTo(incomplete);

        BranchActivation leftActivation = new BranchActivation(0, "left");
        BranchActivation rightActivation = new BranchActivation(1, "right");
        Set<BranchActivation> selected = Set.of(leftActivation, rightActivation);
        ConcurrentFork incompleteFork = new ConcurrentFork(FrontierId.ROOT, "fork", "join", incomplete, selected);
        ConcurrentBranchFrame left = new ConcurrentBranchFrame(incompleteFork, leftActivation);
        ConcurrentBranchFrame right = new ConcurrentBranchFrame(incompleteFork, rightActivation);
        ContinuationSnapshot incompleteBaseline = new ContinuationSnapshot(List.of(new FrontierSnapshot(left.frontierId(),
                        POSITION, incomplete, List.of(), List.of(left)),
                new FrontierSnapshot(right.frontierId(), POSITION, incomplete, List.of(), List.of(right))));
        assertThatThrownBy(() -> serializer.encode(incompleteBaseline))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessageContaining("every declared field");

        ConcurrentFork completeFork = new ConcurrentFork(FrontierId.ROOT, "fork", "join", complete, selected);
        ConcurrentBranchFrame completeLeft = new ConcurrentBranchFrame(completeFork, leftActivation);
        ConcurrentBranchFrame completeRight = new ConcurrentBranchFrame(completeFork, rightActivation);
        ContinuationSnapshot incompleteBranch = new ContinuationSnapshot(List.of(new FrontierSnapshot(completeLeft.frontierId(),
                        POSITION, incomplete, List.of(), List.of(completeLeft)),
                new FrontierSnapshot(completeRight.frontierId(), POSITION, complete, List.of(), List.of(completeRight))));
        assertThatThrownBy(() -> serializer.encode(incompleteBranch))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessageContaining("every declared field");
    }

    @Test
    void startRejectsInternalAndReturnVariablesOnEncodeAndRecovery() {
        DurableValueSerializer serializer = new DurableValueSerializer(
                machine("<var name=\"result\" dataType=\"java.lang.String\" inOutType=\"return\"/>"));

        assertThatThrownBy(() -> serializer.encode(ContinuationSnapshot.start(Map.of("result", "forged"))))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("not a Start input");
        assertThatThrownBy(() -> serializer.decode(
                bytes(
                        "{\"forks\":[],\"frontiers\":[{\"id\":\"root\",\"resumeKind\":\"START\","
                        + "\"resumeElement\":null,\"variables\":{\"result\":\"forged\"},"
                        + "\"scopes\":[],\"branches\":[],\"multiInstance\":null}]}")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("not a Start input");
    }

    @Test
    void concurrentWriteNamesRecoverAtTheProcessStateBoundary() {
        for (String variable : List.of("v".repeat(129), "v".repeat(256), "𐐀".repeat(256))) {
            DurableMachinePlan plan = waitMachine("""
                <var name="%s" dataType="java.lang.Boolean" inOutType="param"/>
                """
                .formatted(variable));
            DurableValueSerializer.Limits defaults = DurableValueSerializer.Limits.defaults();
            DurableValueSerializer serializer = new DurableValueSerializer(plan);
            Map<String, Object> baseline = Map.of(variable, false);
            BranchActivation leftActivation = new BranchActivation(0, "left");
            BranchActivation rightActivation = new BranchActivation(1, "right");
            Set<BranchActivation> selected = Set.of(leftActivation, rightActivation);
            ConcurrentFork fork = new ConcurrentFork(FrontierId.ROOT, "fork", "join", baseline, selected);
            ConcurrentBranchFrame left = new ConcurrentBranchFrame(fork, leftActivation, Set.of(variable));
            ConcurrentBranchFrame right = new ConcurrentBranchFrame(fork, rightActivation);
            ContinuationSnapshot source = new ContinuationSnapshot(List.of(new FrontierSnapshot(left.frontierId(),
                            POSITION, Map.of(variable, true), List.of(), List.of(left)),
                    new FrontierSnapshot(right.frontierId(), POSITION, baseline, List.of(), List.of(right))));

            byte[] encoded = serializer.encode(source);
            if (variable.getBytes(StandardCharsets.UTF_8).length > 512) {
                DurableValueSerializer.Limits limits = new DurableValueSerializer.Limits(defaults.maxBytes(),
                        defaults.maxDepth(), defaults.maxTokens(), defaults.maxCollectionEntries(),
                        defaults.maxStringBytes(), 512, defaults.maxNumberCharacters());
                DurableValueSerializer bounded = new DurableValueSerializer(plan, limits, getClass().getClassLoader());
                assertThatThrownBy(() -> bounded.encode(source)).isInstanceOf(DurableEncodingLimitException.class);
                assertThatThrownBy(() -> bounded.decode(encoded)).isInstanceOf(IllegalArgumentException.class);
            }
            ContinuationSnapshot recovered = serializer.decode(encoded);
            assertThat(recovered).isEqualTo(source);
            assertThat(serializer.encode(recovered)).isEqualTo(encoded);
            assertThat(((ConcurrentBranchFrame) recovered.frontiers().get(0).branchFrames().get(0)).writtenVariables())
                .containsExactly(variable);
        }
    }

    private static DurableMachinePlan machine(String variables) {
        return machine(variables,
                """
            <start id="start" g="0,0,32,32"><transition to="end"/></start>
            <end id="end" g="80,0,32,32"/>
            """);
    }

    private static DurableMachinePlan waitMachine(String variables) {
        return machine(variables,
                """
            <start id="start" g="0,0,32,32"><transition to="approval"/></start>
            <waitTask id="approval" event="approved" g="60,0,100,40"><transition to="end"/></waitTask>
            <end id="end" g="200,0,32,32"/>
            """);
    }

    private static DurableMachinePlan machine(String variables, String nodes) {
        String xml = "<bpm code=\"serializer.test\">" + variables + nodes + "</bpm>";
        var model =
                TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("serializer.test", xml.getBytes(StandardCharsets.UTF_8)));
        return DurableCompilerTestSupport.lower(model);
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
