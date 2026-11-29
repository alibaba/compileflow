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
import java.util.Set;
import org.junit.jupiter.api.Test;

class ConcurrentFrontierOperationsTest {
    @Test
    void forkAndJoinUseStableIdentitySnapshotIsolationAndDisjointWriteMerge() {
        FrontierSnapshot root = FrontierSnapshot.root(ResumePoint.beforeElement("fork"),
                Map.of("left", 0, "right", 0, "unchanged", 7), List.of());

        List<FrontierSnapshot> branches =
                ConcurrentFrontierOperations.fork(root, "fork", "join", List.of(branch(1, "right"), branch(0, "left")));

        assertThat(branches)
            .extracting(frontier -> frontier.resumePoint().elementId())
            .containsExactly("left", "right");
        FrontierSnapshot left = ConcurrentFrontierOperations.parkAtJoin(branches.get(0), "join",
                Map.of("left", 1, "right", 0, "unchanged", 7), List.of(), Set.of("left"));
        FrontierSnapshot right = ConcurrentFrontierOperations.parkAtJoin(branches.get(1), "join",
                Map.of("left", 0, "right", 2, "unchanged", 7), List.of(), Set.of("right"));

        FrontierSnapshot joined = ConcurrentFrontierOperations.join(List.of(right, left), "join", "after");

        assertThat(joined.frontierId()).isEqualTo(FrontierId.ROOT);
        assertThat(joined.resumePoint()).isEqualTo(ResumePoint.beforeElement("after"));
        assertThat(joined.variables()).containsExactlyInAnyOrderEntriesOf(Map.of("left", 1, "right", 2, "unchanged", 7));
        assertThat(joined.branchFrames()).isEmpty();
    }

    @Test
    void joinFailsClosedWhenTwoBranchesWriteTheSameProcessVariable() {
        FrontierSnapshot root = FrontierSnapshot.root(ResumePoint.beforeElement("fork"), Map.of("value", 0), List.of());
        List<FrontierSnapshot> branches =
                ConcurrentFrontierOperations.fork(root, "fork", "join", List.of(branch(0, "a"), branch(1, "b")));
        FrontierSnapshot first = ConcurrentFrontierOperations.parkAtJoin(branches.get(0), "join", Map.of("value", 1),
                List.of(), Set.of("value"));
        FrontierSnapshot second = ConcurrentFrontierOperations.parkAtJoin(branches.get(1), "join", Map.of("value", 2),
                List.of(), Set.of("value"));

        assertThatThrownBy(() -> ConcurrentFrontierOperations.join(List.of(first, second), "join", "after"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("same Process variable 'value'");
    }

    @Test
    void structuralDamageInALaterSiblingCannotBecomeAnEarlierWriteConflict() {
        FrontierSnapshot root = FrontierSnapshot.root(ResumePoint.beforeElement("fork"), Map.of("value", 0), List.of());
        List<FrontierSnapshot> branches = ConcurrentFrontierOperations
            .fork(root, "fork", "join", List.of(branch(0, "a"), branch(1, "b"), branch(2, "c")))
            .stream()
            .sorted(java.util.Comparator.comparing(FrontierSnapshot::frontierId))
            .toList();
        FrontierSnapshot first = ConcurrentFrontierOperations.parkAtJoin(branches.get(0), "join", Map.of("value", 1),
                List.of(), Set.of("value"));
        FrontierSnapshot second = ConcurrentFrontierOperations.parkAtJoin(branches.get(1), "join", Map.of("value", 2),
                List.of(), Set.of("value"));
        FrontierSnapshot original = branches.get(2);
        FrontierSnapshot damaged = new FrontierSnapshot(original.frontierId(), ResumePoint.atJoin("join"),
                Map.of("other", 0), original.scopeFrames(), original.branchFrames());

        assertThatThrownBy(() -> ConcurrentFrontierOperations.completeJoin(List.of(first, second, damaged), first,
                "after", List.of()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("baseline schema");
    }

    @Test
    void branchCannotParkAtAJoinOutsideItsDeclaredConvergence() {
        FrontierSnapshot root = FrontierSnapshot.root(ResumePoint.beforeElement("fork"), Map.of("value", 0), List.of());
        FrontierSnapshot branch =
                ConcurrentFrontierOperations.fork(root, "fork", "declaredJoin", List.of(branch(0, "branch"))).get(0);

        assertThatThrownBy(() -> ConcurrentFrontierOperations.parkAtJoin(branch, "differentJoin", branch.variables(),
                branch.scopeFrames(), Set.of()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("declared convergence");
    }

    @Test
    void nestedJoinRestoresItsParentFrontierAndPropagatesExactWritesToTheOuterJoin() {
        Map<String, Object> baseline = Map.of("a", 0, "b", 0, "c", 0, "d", 0);
        FrontierSnapshot root = FrontierSnapshot.root(ResumePoint.beforeElement("outer"), baseline, List.of());
        List<FrontierSnapshot> outer = ConcurrentFrontierOperations.fork(root, "outer", "outer-join",
                List.of(branch(0, "left"), branch(1, "right")));
        FrontierSnapshot leftBeforeNested = ConcurrentFrontierOperations.progress(outer.get(0),
                ResumePoint.beforeElement("inner"), Map.of("a", 1, "b", 0, "c", 0, "d", 0), List.of(), Set.of("a"));
        List<FrontierSnapshot> inner = ConcurrentFrontierOperations.fork(leftBeforeNested, "inner", "inner-join",
                List.of(branch(0, "inner-a"), branch(1, "inner-b")));
        FrontierSnapshot innerA = ConcurrentFrontierOperations.parkAtJoin(inner.get(0), "inner-join",
                Map.of("a", 1, "b", 2, "c", 0, "d", 0), List.of(), Set.of("b"));
        FrontierSnapshot innerB = ConcurrentFrontierOperations.parkAtJoin(inner.get(1), "inner-join",
                Map.of("a", 1, "b", 0, "c", 3, "d", 0), List.of(), Set.of("c"));
        FrontierSnapshot restoredLeft =
                ConcurrentFrontierOperations.join(List.of(innerB, innerA), "inner-join", "outer-join");
        restoredLeft = ConcurrentFrontierOperations.parkAtJoin(restoredLeft, "outer-join", restoredLeft.variables(),
                List.of(), Set.of());
        FrontierSnapshot right = ConcurrentFrontierOperations.parkAtJoin(outer.get(1), "outer-join",
                Map.of("a", 0, "b", 0, "c", 0, "d", 4), List.of(), Set.of("d"));

        FrontierSnapshot joined =
                ConcurrentFrontierOperations.join(new ArrayList<>(List.of(right, restoredLeft)), "outer-join", "after");

        assertThat(joined.variables()).containsExactlyInAnyOrderEntriesOf(Map.of("a", 1, "b", 2, "c", 3, "d", 4));
        assertThat(joined.frontierId()).isEqualTo(FrontierId.ROOT);
    }

    @Test
    void duplicateBodyTargetsRemainDistinctActivations() {
        FrontierSnapshot root = FrontierSnapshot.root(ResumePoint.beforeElement("fork"), Map.of(), List.of());

        List<FrontierSnapshot> branches =
                ConcurrentFrontierOperations.fork(root, "fork", "join",
                        List.of(branch(0, "shared"), branch(1, "shared")));

        assertThat(branches).hasSize(2).extracting(FrontierSnapshot::frontierId).doesNotHaveDuplicates();
        assertThat(branches)
            .extracting(value -> value.resumePoint().elementId())
            .containsExactly("shared", "shared");
    }

    @Test
    void frontierCreationCannotExceedTheRecoveryAncestryLimit() {
        FrontierSnapshot frontier = FrontierSnapshot.root(ResumePoint.beforeElement("fork0"), Map.of(), List.of());
        for (int index = 0; index < 64; index++) {
            frontier = ConcurrentFrontierOperations
                .fork(frontier, "fork" + index, "join" + index, List.of(branch(0, "body" + index)))
                .get(0);
        }
        assertThat(frontier.branchFrames()).hasSize(64);
        FrontierSnapshot boundary = frontier;
        assertThatThrownBy(() -> ConcurrentFrontierOperations.fork(boundary, "overflow", "overflowJoin",
                List.of(branch(0, "overflowBody"))))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessageContaining("branch ancestry");
    }

    @Test
    void branchWritesRetainTheCompleteProcessStateNameRange() {
        for (String variable : List.of("v".repeat(128), "v".repeat(129), "v".repeat(256), "𐐀".repeat(256))) {
            FrontierSnapshot root =
                    FrontierSnapshot.root(ResumePoint.beforeElement("fork"), Map.of(variable, 0), List.of());
            List<FrontierSnapshot> branches =
                    ConcurrentFrontierOperations.fork(root, "fork", "join",
                            List.of(branch(0, "left"), branch(1, "right")));
            FrontierSnapshot left = ConcurrentFrontierOperations.parkAtJoin(branches.get(0), "join", Map.of(variable, 1),
                    List.of(), Set.of(variable));
            FrontierSnapshot right =
                    ConcurrentFrontierOperations.parkAtJoin(branches.get(1), "join", Map.of(variable, 0), List.of(),
                            Set.of());

            assertThat(ConcurrentFrontierOperations.join(List.of(left, right), "join", "after").variables())
                .containsEntry(variable, 1);
        }
    }

    @Test
    void variableNameBoundDoesNotExpandElementIdentities() {
        String oversizedVariable = "v".repeat(257);
        FrontierSnapshot root =
                FrontierSnapshot.root(ResumePoint.beforeElement("fork"), Map.of(oversizedVariable, 0), List.of());
        FrontierSnapshot branch =
                ConcurrentFrontierOperations.fork(root, "fork", "join", List.of(branch(0, "body"))).get(0);

        assertThatThrownBy(() -> ConcurrentFrontierOperations.progress(branch, ResumePoint.beforeElement("body"),
                branch.variables(), List.of(), Set.of(oversizedVariable)))
            .isInstanceOf(InvalidDurableStateException.class);
        assertThatThrownBy(() -> ConcurrentFrontierOperations.fork(root, "f".repeat(129), "join",
                List.of(branch(0, "body"))))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void maximumForkSharesItsImmutableMetadataAcrossBranchesAndProgress() {
        List<BranchActivation> selected = new ArrayList<>();
        for (int index = 255; index >= 0; index--) {
            selected.add(branch(index * 3, "branch" + index));
        }
        FrontierSnapshot root = FrontierSnapshot.root(ResumePoint.beforeElement("fork"), Map.of("value", 0), List.of());

        List<FrontierSnapshot> branches = ConcurrentFrontierOperations.fork(root, "fork", "join", selected);
        ConcurrentFork owner = ((ConcurrentBranchFrame) branches.get(0).branchFrames().get(0)).fork();

        assertThat(branches).hasSize(ContinuationSnapshot.MAX_FRONTIERS);
        for (int index = 0; index < branches.size(); index++) {
            ConcurrentBranchFrame frame = (ConcurrentBranchFrame) branches.get(index).branchFrames().get(0);
            assertThat(frame.fork()).isSameAs(owner);
            assertThat(frame.activation().ordinal()).isEqualTo(index * 3);
        }
        FrontierSnapshot progressed = ConcurrentFrontierOperations.progress(branches.get(0),
                ResumePoint.beforeElement("body"), Map.of("value", 1), List.of(), Set.of("value"));
        ConcurrentBranchFrame frame = (ConcurrentBranchFrame) progressed.branchFrames().get(0);
        assertThat(frame.fork()).isSameAs(owner);
        assertThat(frame.writtenVariables()).containsExactly("value");
        assertThat(owner.baselineVariables()).containsEntry("value", 0);
        assertThatThrownBy(() -> owner.baselineVariables().put("value", 2)).isInstanceOf(
                UnsupportedOperationException.class);
        assertThatThrownBy(() -> owner.selectedActivations().add(branch(999, "extra")))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThat(new ContinuationSnapshot(branches).frontiers()).hasSize(ContinuationSnapshot.MAX_FRONTIERS);
    }

    @Test
    void aSnapshotCannotMixIndependentOwnersForOneSplitCoordinate() {
        FrontierSnapshot root =
                FrontierSnapshot.root(ResumePoint.beforeElement("fork"), Map.of("value", new BusinessValue()), List.of());
        List<BranchActivation> selected = List.of(branch(0, "left"), branch(1, "right"));
        FrontierSnapshot left = ConcurrentFrontierOperations.fork(root, "fork", "join", selected).get(0);
        FrontierSnapshot right = ConcurrentFrontierOperations.fork(root, "fork", "join", selected).get(1);
        FrontierSnapshot parkedLeft =
                ConcurrentFrontierOperations.parkAtJoin(left, "join", left.variables(), List.of(), Set.of());
        FrontierSnapshot parkedRight =
                ConcurrentFrontierOperations.parkAtJoin(right, "join", right.variables(), List.of(), Set.of());

        assertThatThrownBy(() -> new ContinuationSnapshot(List.of(left, right)))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessageContaining("one shared fork owner");
        assertThatThrownBy(() -> ConcurrentFrontierOperations.completeJoin(List.of(parkedLeft, parkedRight), parkedLeft,
                "after", List.of()))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessageContaining("one shared fork owner");
    }

    @Test
    void nestedJoinComparesOnlyKernelAncestryAndNeverBusinessEquality() {
        BusinessValue value = new BusinessValue();
        FrontierSnapshot root =
                FrontierSnapshot.root(ResumePoint.beforeElement("outer"), Map.of("value", value), List.of());
        List<FrontierSnapshot> outer = ConcurrentFrontierOperations.fork(root, "outer", "outerJoin",
                List.of(branch(0, "left"), branch(1, "right")));
        List<FrontierSnapshot> inner = ConcurrentFrontierOperations.fork(outer.get(0), "inner", "innerJoin",
                List.of(branch(0, "innerLeft"), branch(1, "innerRight")));
        List<FrontierSnapshot> parked = new ArrayList<>();
        for (FrontierSnapshot child : inner) {
            List<BranchFrame> ancestry = new ArrayList<>(child.branchFrames());
            ConcurrentBranchFrame ancestor = (ConcurrentBranchFrame) ancestry.get(0);
            ancestry.set(0,
                    new ConcurrentBranchFrame(ancestor.fork(), ancestor.activation(), ancestor.writtenVariables()));
            parked.add(
                    new FrontierSnapshot(child.frontierId(), ResumePoint.atJoin("innerJoin"), child.variables(),
                            child.scopeFrames(), ancestry));
        }
        ContinuationSnapshot snapshot = new ContinuationSnapshot(List.of(outer.get(1), parked.get(0), parked.get(1)));

        MachineTurnResult completed =
                ConcurrentFrontierOperations.completeJoin(snapshot.frontiers(), parked.get(0), "afterInner", List.of());

        assertThat(completed.outcome()).isInstanceOf(FrontierStepResult.Advanced.class);
        List<FrontierSnapshot> remaining = completed.continuation().frontiers();
        assertThat(remaining)
            .extracting(FrontierSnapshot::frontierId)
            .containsExactly(outer.get(1).frontierId(), outer.get(0).frontierId());
        assertThat(remaining.get(1).variables().get("value")).isSameAs(value);
        FrontierSnapshot left = ConcurrentFrontierOperations.parkAtJoin(remaining.get(1), "outerJoin",
                remaining.get(1).variables(), List.of(), Set.of());
        FrontierSnapshot right = ConcurrentFrontierOperations.parkAtJoin(remaining.get(0), "outerJoin",
                remaining.get(0).variables(), List.of(), Set.of());
        FrontierSnapshot joined = ConcurrentFrontierOperations.join(List.of(left, right), "outerJoin", "after");
        assertThat(joined.variables().get("value")).isSameAs(value);
    }

    @Test
    void forkRejectsDuplicateActivationsBeforeSetConversionCanHideThem() {
        FrontierSnapshot root = FrontierSnapshot.root(ResumePoint.beforeElement("fork"), Map.of(), List.of());
        assertThatThrownBy(() -> ConcurrentFrontierOperations.fork(root, "fork", "join",
                List.of(branch(0, "left"), branch(0, "left"))))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessageContaining("distinct activation ordinals");
        assertThatThrownBy(() -> ConcurrentFrontierOperations.fork(root, "fork", "join",
                List.of(branch(0, "left"), branch(0, "right"))))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessageContaining("distinct activation ordinals");
    }

    private static final class BusinessValue {
        @Override
        public boolean equals(Object other) {
            throw new AssertionError("Kernel control must not compare business values");
        }

        @Override
        public int hashCode() {
            throw new AssertionError("Kernel control must not hash business values");
        }
    }

    private static BranchActivation branch(int ordinal, String target) {
        return new BranchActivation(ordinal, target);
    }
}
