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
package com.alibaba.compileflow.durable.runtime.kernel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;

class MultiInstanceFrontierOperationsTest {
    private static final MultiInstanceFrontierOperations.CompletionTarget END =
            (state, frames, writes) -> new FrontierTarget.Node("end");

    @Test
    void operationLevelIterationsUseAnUnambiguousBodyCoordinate() {
        List<String> items = List.of("A");
        FrontierSnapshot parent = FrontierSnapshot.root(ResumePoint.beforeElement("loop"),
                Map.of("slot", "", "results", List.of(), "items", items), List.of());

        List<FrontierSnapshot> frontiers =
                MultiInstanceFrontierOperations.start(List.of(), parent, "loop", "loop", "items", null, "slot", () -> "",
                        1);

        assertThat(frontiers)
            .filteredOn(frontier -> frontier.multiInstanceController() == null)
            .singleElement()
            .satisfies(iteration -> {
                assertThat(iteration.resumePoint()).isEqualTo(ResumePoint.beforeIterationBody("loop"));
                assertThat(iteration.runnable()).isTrue();
                assertThat(iteration.variables()).containsEntry("slot", "");
            });
    }

    @Test
    void orphanIterationCannotBecomeAnAuthoritativeContinuation() {
        MultiInstanceBranchFrame branch = new MultiInstanceBranchFrame(FrontierId.ROOT, "loop", 0);
        FrontierSnapshot orphan = new FrontierSnapshot(branch.frontierId(), ResumePoint.beforeElement("body"),
                Map.of("items", List.of("A"), "slot", "A", "results", List.of()),
                List.of(new ParallelForEachFrame("loop", 0, "A")), List.of(branch));

        assertThatThrownBy(() -> new ContinuationSnapshot(List.of(orphan)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("active controller");
    }

    @Test
    void completionRejectsAScopeIndexDifferentFromItsBranchIdentity() {
        List<String> items = List.of("A", "B");
        FrontierSnapshot parent = FrontierSnapshot.root(ResumePoint.beforeElement("loop"),
                Map.of("slot", "", "results", List.of(), "items", items), List.of());
        List<FrontierSnapshot> frontiers =
                MultiInstanceFrontierOperations.start(List.of(), parent, "loop", "body", "items", null, "slot", () -> "",
                        2);
        FrontierSnapshot iteration =
                frontiers
            .stream()
            .filter(frontier -> frontier.multiInstanceController() == null)
            .findFirst()
            .orElseThrow();
        FrontierSnapshot mismatched = new FrontierSnapshot(iteration.frontierId(), iteration.resumePoint(),
                iteration.variables(), List.of(new ParallelForEachFrame("loop", 1, "B")), iteration.branchFrames());
        List<FrontierSnapshot> remaining = new ArrayList<>(frontiers);
        remaining.remove(iteration);

        assertThatThrownBy(() -> MultiInstanceFrontierOperations.completeIteration(remaining, mismatched, "loop", "body",
                "items", null, "slot", "results", () -> "", Map.of("slot", "wrong"), 2, List.of(), END))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("does not match its controller");
    }

    @Test
    void enclosingWhileFailureIsTerminalAndPreservesConsumedOccurrences() {
        FrontierSnapshot parent = FrontierSnapshot.root(ResumePoint.beforeElement("loop"), Map.of("items", List.of("A")),
                List.of(new WhileFrame("outer", 0)));
        List<FrontierSnapshot> frontiers =
                MultiInstanceFrontierOperations.start(List.of(), parent, "loop", "body", "items", null, null, null, 1);
        FrontierSnapshot iteration =
                frontiers
            .stream()
            .filter(frontier -> frontier.multiInstanceController() == null)
            .findFirst()
            .orElseThrow();
        List<FrontierSnapshot> remaining = new ArrayList<>(frontiers);
        remaining.remove(iteration);
        OccurrenceKey consumed = new OccurrenceKey(BoundaryKind.WAIT, new java.util.UUID(0L, 1L));

        MultiInstanceFrontierOperations.CompletionTarget failureTarget =
                (state, frames, writes) -> new FrontierTarget.Failure(FrontierStepResult.whileMaxIterationsExceeded(
                        "outer"));
        MachineTurnResult result = MultiInstanceFrontierOperations.completeIteration(remaining, iteration, "loop",
                "body", "items", null, null, null, null, iteration.variables(), 1, List.of(consumed), failureTarget);
        assertThat(result.outcome()).isEqualTo(FrontierStepResult.whileMaxIterationsExceeded("outer"));
        assertThat(result.frontierId()).isEqualTo(iteration.frontierId());
        assertThat(result.continuation()).isNull();
        assertThat(result.consumedOccurrences()).containsExactly(consumed);
        assertThatThrownBy(() -> MultiInstanceFrontierOperations.completeIteration(remaining, iteration, "loop", "body", "i"
                + "tems", null, null, null, null, iteration.variables(), 1, List.of(consumed), (state, frames, writes) -> new FrontierTarget.IterationEnd(
                        "outer")))
            .isInstanceOf(InvalidDurableStateException.class);
    }

    @Test
    void currentRuntimeBudgetControlsFutureIssuanceAfterRecovery() {
        List<Integer> items = List.of(0, 1, 2, 3);
        FrontierSnapshot parent = FrontierSnapshot.root(ResumePoint.beforeElement("loop"),
                Map.of("slot", -1, "results", List.of(), "items", items), List.of());
        List<FrontierSnapshot> frontiers =
                MultiInstanceFrontierOperations.start(List.of(), parent, "loop", "body", "items", null, "slot", () -> -1,
                        3);

        assertThat(controller(frontiers).activeIndices()).containsExactly(0, 1, 2);
        assertThat(controller(frontiers).canIssue(1)).isFalse();

        frontiers = completeFirst(frontiers, items, 1);
        assertThat(controller(frontiers).activeIndices()).containsExactly(1, 2);
        frontiers = completeFirst(frontiers, items, 1);
        assertThat(controller(frontiers).activeIndices()).containsExactly(2);
        frontiers = completeFirst(frontiers, items, 1);

        assertThat(controller(frontiers).activeIndices()).containsExactly(3);
        assertThat(frontiers).hasSize(2);
    }

    @Test
    void thousandItemsRemainWindowBoundedAndCollectByInputIndexDespiteOutOfOrderCompletion() {
        List<Integer> items = new ArrayList<>();
        for (int index = 0; index < 1_000; index++) {
            items.add(index);
        }
        FrontierSnapshot parent = FrontierSnapshot.root(ResumePoint.beforeElement("loop"),
                Map.of("slot", -1, "results", List.of(), "items", items), List.of());
        List<FrontierSnapshot> frontiers =
                MultiInstanceFrontierOperations.start(List.of(), parent, "loop", "body", "items", null, "slot", () -> -1,
                        8);

        while (frontiers
            .stream()
            .anyMatch(frontier -> frontier.multiInstanceController() != null)) {
            assertThat(frontiers).hasSizeLessThanOrEqualTo(9);
            FrontierSnapshot iteration = frontiers
                .stream()
                .filter(frontier -> frontier.multiInstanceController() == null)
                .reduce((first, last) -> last)
                .orElseThrow();
            ParallelForEachFrame frame = (ParallelForEachFrame) iteration.scopeFrames().get(0);
            List<FrontierSnapshot> remaining = new ArrayList<>(frontiers);
            remaining.remove(iteration);
            frontiers = MultiInstanceFrontierOperations
                .completeIteration(remaining, iteration, "loop", "body", "items", null, "slot", "results", () -> -1,
                        Map.of("slot", frame.position() * 2, "results", List.of(), "items", items), 8, List.of(), END)
                .continuation()
                .frontiers();
        }

        assertThat(frontiers)
            .singleElement()
            .satisfies(frontier -> {
                @SuppressWarnings("unchecked")
                List<Integer> results = (List<Integer>) frontier.variables().get("results");
                assertThat(results).containsExactlyElementsOf(items.stream().map(index -> index * 2).toList());
            });
    }

    @Test
    void parallelCollectionReferencesRetainTheCompleteProcessStateNameRange() {
        for (String variable : List.of("v".repeat(128), "v".repeat(129), "v".repeat(256), "𐐀".repeat(256))) {
            FrontierSnapshot parent =
                    FrontierSnapshot.root(ResumePoint.beforeElement("loop"), Map.of(variable, List.of("A")), List.of());
            List<FrontierSnapshot> frontiers =
                    MultiInstanceFrontierOperations.start(List.of(), parent, "loop", "body", variable, null, null, null,
                            1);

            assertThat(controller(frontiers).activeIndices()).containsExactly(0);
            FrontierSnapshot iteration =
                    frontiers
                .stream()
                .filter(frontier -> frontier.multiInstanceController() == null)
                .findFirst()
                .orElseThrow();
            List<FrontierSnapshot> remaining = new ArrayList<>(frontiers);
            remaining.remove(iteration);
            assertThat(MultiInstanceFrontierOperations
                .completeIteration(remaining, iteration, "loop", "body", variable, null, null, null, null,
                        iteration.variables(), 1, List.of(), END)
                .continuation()
                .frontiers())
                .singleElement()
                .satisfies(completed -> {
                    assertThat(completed.resumePoint()).isEqualTo(ResumePoint.beforeElement("end"));
                    assertThat(completed.variables()).containsEntry(variable, List.of("A"));
                });
        }
    }

    @Test
    void lexicalCollectionUsesItsOwnerCoordinateWithoutAStateNameLimit() {
        String lexicalName = "batch".repeat(60);
        List<String> items = List.of("A");
        FrontierSnapshot parent = FrontierSnapshot.root(ResumePoint.beforeElement("loop"),
                Map.of("batches", List.of(items)), List.of(new ForEachFrame("outer", 0, List.of(items))));

        List<FrontierSnapshot> frontiers = MultiInstanceFrontierOperations.start(List.of(), parent, "loop", "body",
                lexicalName, "outer", null, null, 1);

        assertThat(controller(frontiers).activeIndices()).containsExactly(0);
        assertThat(frontiers)
            .filteredOn(frontier -> frontier.multiInstanceController() == null)
            .singleElement()
            .satisfies(iteration -> {
                assertThat(((ParallelForEachFrame) iteration.scopeFrames().get(1)).currentValue()).isEqualTo("A");
            });
    }

    private static MultiInstanceState controller(List<FrontierSnapshot> frontiers) {
        return frontiers
            .stream()
            .map(FrontierSnapshot::multiInstanceController)
            .filter(Objects::nonNull)
            .findFirst()
            .orElseThrow();
    }

    private static List<FrontierSnapshot> completeFirst(List<FrontierSnapshot> frontiers, List<Integer> items,
            int maxActive) {
        FrontierSnapshot iteration =
                frontiers
            .stream()
            .filter(frontier -> frontier.multiInstanceController() == null)
            .findFirst()
            .orElseThrow();
        ParallelForEachFrame frame = (ParallelForEachFrame) iteration.scopeFrames().get(0);
        List<FrontierSnapshot> remaining = new ArrayList<>(frontiers);
        remaining.remove(iteration);
        return MultiInstanceFrontierOperations
            .completeIteration(remaining, iteration, "loop", "body", "items", null, "slot", "results", () -> -1,
                    Map.of("slot", frame.position(), "results", List.of(), "items", items), maxActive, List.of(), END)
            .continuation()
            .frontiers();
    }
}
