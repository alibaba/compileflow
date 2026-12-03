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
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MachineTurnSchedulerTest {
    @Test
    void selectsInPersistedOrderAndPreservesTheRemainingOrder() {
        ConcurrentFork fork = fork("first", "second");
        FrontierSnapshot first = branch(fork, "first", ResumePoint.beforeElement("left"));
        FrontierSnapshot second = branch(fork, "second", ResumePoint.beforeElement("right"));

        MachineTurnScheduler.Selection selection =
                MachineTurnScheduler.select(new ContinuationSnapshot(List.of(first, second)), List.of(), 8);

        assertThat(selection.frontier()).isEqualTo(first);
        assertThat(selection.occurrenceResult()).isNull();
        assertThat(selection.remainingFrontiers()).containsExactly(second);
    }

    @Test
    void selectsTheWaitingFrontierWhoseCommittedResultWasOffered() {
        ConcurrentFork fork = fork("waiting", "parked");
        FrontierSnapshot waiting = branch(fork, "waiting", ResumePoint.afterElement("approval"));
        FrontierSnapshot parked = branch(fork, "parked", ResumePoint.atJoin("join"));
        OccurrenceResult result = resolved(waiting.frontierId(), "approval");

        MachineTurnScheduler.Selection selection =
                MachineTurnScheduler.select(new ContinuationSnapshot(List.of(parked, waiting)), List.of(result), 8);

        assertThat(selection.frontier()).isEqualTo(waiting);
        assertThat(selection.occurrenceResult()).isSameAs(result);
        assertThat(selection.remainingFrontiers()).containsExactly(parked);
    }

    @Test
    void rejectsAmbiguousOrUnmatchedOccurrenceResults() {
        FrontierSnapshot waiting = branch(fork("waiting"), "waiting", ResumePoint.afterElement("approval"));
        OccurrenceResult result = resolved(waiting.frontierId(), "approval");
        ContinuationSnapshot continuation = new ContinuationSnapshot(List.of(waiting));

        assertThatThrownBy(() -> MachineTurnScheduler.select(continuation, List.of(result, result), 8))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("multiple occurrence results");
        assertThatThrownBy(() -> MachineTurnScheduler.select(continuation,
                List.of(resolved(FrontierId.branch(FrontierId.ROOT, "split", "other"), "approval")), 8))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("unknown frontier");
    }

    @Test
    void schedulingUsesFrontierOwnershipWithoutComparingBusinessValues() {
        BusinessComparisons comparisons = new BusinessComparisons();
        BusinessValue initialLeft = new BusinessValue(0, comparisons);
        BusinessValue initialRight = new BusinessValue(0, comparisons);
        FrontierSnapshot root = FrontierSnapshot.root(ResumePoint.beforeElement("split"),
                Map.of("left", initialLeft, "right", initialRight), List.of());
        List<FrontierSnapshot> branches = ConcurrentFrontierOperations.fork(root, "split", "join",
                List.of(new BranchActivation(0, "left"), new BranchActivation(1, "right")));
        FrontierSnapshot parked = ConcurrentFrontierOperations.parkAtJoin(branches.get(0), "join",
                Map.of("left", new BusinessValue(1, comparisons), "right", initialRight), List.of(), Set.of("left"));
        FrontierSnapshot waiting = ConcurrentFrontierOperations.progress(branches.get(1),
                ResumePoint.afterElement("approval"),
                Map.of("left", initialLeft, "right", new BusinessValue(2, comparisons)), List.of(), Set.of("right"));
        OccurrenceResult result = resolved(waiting.frontierId(), "approval");

        MachineTurnScheduler.Selection selection =
                MachineTurnScheduler.select(new ContinuationSnapshot(List.of(parked, waiting)), List.of(result), 2);

        assertThat(selection.frontier()).isSameAs(waiting);
        assertThat(selection.occurrenceResult()).isSameAs(result);
        assertThat(selection.remainingFrontiers()).hasSize(1);
        assertThat(selection.remainingFrontiers().get(0)).isSameAs(parked);
        assertThat(waiting.variables().get("left")).isSameAs(initialLeft);
        assertThat(parked.variables().get("right")).isSameAs(initialRight);
        comparisons.assertUnused();
    }

    @Test
    void issuesAfterAnExistingWaitingIterationWithoutComparingBusinessValues() {
        ControllerFixture fixture = controllerWithWaitingIteration();

        List<FrontierSnapshot> issued = MultiInstanceFrontierOperations.issueAvailable(fixture
                    .continuation()
                    .frontiers(), fixture.controller(), "body", "items", null, "output",
                () -> new BusinessValue(0, fixture.comparisons()), 2);
        ContinuationSnapshot next = new ContinuationSnapshot(issued);

        FrontierId issuedId = new MultiInstanceBranchFrame(FrontierId.ROOT, "loop", 2).frontierId();
        assertThat(next.frontiers()).hasSize(3);
        assertThat(issued.get(0)).isSameAs(fixture.waitingIteration());
        assertThat(issued.get(1).frontierId()).isEqualTo(FrontierId.ROOT);
        MultiInstanceState controller = issued.get(1).multiInstanceController();
        assertThat(controller.nextIndex()).isEqualTo(3);
        assertThat(controller.completedCount()).isEqualTo(1);
        assertThat(controller.activeIndices()).containsExactly(1, 2);
        assertThat(controller.resultsForEncoding().get(0))
            .isSameAs(fixture.controller().multiInstanceController().resultsForEncoding().get(0));
        assertThat(issued.get(2).frontierId()).isEqualTo(issuedId);
        assertThat(issued.get(2).resumePoint()).isEqualTo(ResumePoint.beforeElement("body"));
        ParallelForEachFrame iteration = (ParallelForEachFrame) issued.get(2).scopeFrames().get(0);
        assertThat(iteration.position()).isEqualTo(2);
        assertThat(iteration.currentValue()).isEqualTo(30);
        fixture.comparisons().assertUnused();
    }

    @Test
    void rejectsAControllerThatIsNotTheCurrentContinuationOwner() {
        ControllerFixture fixture = controllerWithWaitingIteration();
        FrontierSnapshot owner = fixture.controller();
        FrontierSnapshot reconstructed = new FrontierSnapshot(owner.frontierId(), owner.resumePoint(), owner.variables(),
                owner.scopeFrames(), owner.branchFrames(), owner.multiInstanceController());

        assertThatThrownBy(() -> MultiInstanceFrontierOperations.issueAvailable(fixture.continuation().frontiers(),
                reconstructed, "body", "items", null, "output", () -> new BusinessValue(0, fixture.comparisons()), 2))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("controller is absent");
        fixture.comparisons().assertUnused();
    }

    private static ControllerFixture controllerWithWaitingIteration() {
        BusinessComparisons comparisons = new BusinessComparisons();
        // One ordinary parallel foreach, last advanced at limit 1 and now allowed to issue at limit 2.
        MultiInstanceState state = new MultiInstanceState("loop", 3,
                Arrays.asList(new BusinessValue(1, comparisons), null, null), Set.of(1), 1, 2);
        FrontierSnapshot controller = new FrontierSnapshot(FrontierId.ROOT, ResumePoint.beforeElement("loop"),
                Map.of("items", List.of(10, 20, 30), "output", new BusinessValue(0, comparisons)), List.of(), List.of(),
                state);
        MultiInstanceBranchFrame branch = new MultiInstanceBranchFrame(FrontierId.ROOT, "loop", 1);
        FrontierSnapshot waiting = new FrontierSnapshot(branch.frontierId(), ResumePoint.afterElement("approval"),
                controller.variables(), List.of(new ParallelForEachFrame("loop", 1, 20)), List.of(branch));
        return new ControllerFixture(new ContinuationSnapshot(List.of(waiting, controller)), controller, waiting,
                comparisons);
    }

    private record ControllerFixture(ContinuationSnapshot continuation, FrontierSnapshot controller,
            FrontierSnapshot waitingIteration, BusinessComparisons comparisons) {}

    private static final class BusinessComparisons {
        private int equalsCalls;
        private int hashCalls;

        private void assertUnused() {
            assertThat(equalsCalls).as("business equals calls during kernel control").isZero();
            assertThat(hashCalls).as("business hashCode calls during kernel control").isZero();
        }
    }

    private static final class BusinessValue {
        private final int value;
        private final BusinessComparisons comparisons;

        private BusinessValue(int value, BusinessComparisons comparisons) {
            this.value = value;
            this.comparisons = comparisons;
        }

        @Override
        public boolean equals(Object other) {
            comparisons.equalsCalls++;
            return other instanceof BusinessValue candidate && value == candidate.value;
        }

        @Override
        public int hashCode() {
            comparisons.hashCalls++;
            return Integer.hashCode(value);
        }
    }

    private static ConcurrentFork fork(String... branchIds) {
        Set<BranchActivation> selected = new LinkedHashSet<>();
        for (int index = 0; index < branchIds.length; index++) {
            selected.add(new BranchActivation(index, branchIds[index]));
        }
        return new ConcurrentFork(FrontierId.ROOT, "split", "join", Map.of(), selected);
    }

    private static FrontierSnapshot branch(ConcurrentFork fork, String branchId, ResumePoint resumePoint) {
        BranchActivation activation = fork
            .selectedActivations()
            .stream()
            .filter(value -> value.branchStartId().equals(branchId))
            .findFirst()
            .orElseThrow();
        ConcurrentBranchFrame frame = new ConcurrentBranchFrame(fork, activation);
        return new FrontierSnapshot(frame.frontierId(), resumePoint, Map.of(), List.of(), List.of(frame));
    }

    private static OccurrenceResult resolved(FrontierId frontierId, String boundaryId) {
        BoundaryCompletion completion =
                new BoundaryCompletion.WaitCompleted(1, boundaryId, "approved", Map.of(), Instant.EPOCH);
        return new OccurrenceResult(new OccurrenceKey(BoundaryKind.WAIT, UUID.randomUUID()), frontierId, completion);
    }
}
