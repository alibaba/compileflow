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
import org.junit.jupiter.api.Test;

class ContinuationSnapshotTest {
    private static final WhileFrame PARENT_SCOPE = new WhileFrame("parent", 1);
    private static final ParallelForEachFrame ITERATION_SCOPE = new ParallelForEachFrame("loop", 0, "A");

    @Test
    void singleRootPreservesImmutableFrontierOrder() {
        FrontierSnapshot root = FrontierSnapshot.root(ResumePoint.beforeElement("task"), Map.of(), List.of());
        List<FrontierSnapshot> source = new ArrayList<>(List.of(root));
        ContinuationSnapshot snapshot = new ContinuationSnapshot(source);
        source.clear();

        assertThat(snapshot.frontiers()).containsExactly(root);
        assertThatThrownBy(() -> snapshot.frontiers().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void singleConcurrentFrontierStillRequiresCompleteForkCoverage() {
        FrontierSnapshot root = FrontierSnapshot.root(ResumePoint.beforeElement("fork"), Map.of(), List.of());
        List<FrontierSnapshot> single =
                ConcurrentFrontierOperations.fork(root, "fork", "join", List.of(new BranchActivation(0, "left")));
        assertThat(new ContinuationSnapshot(single).frontiers()).containsExactlyElementsOf(single);

        List<FrontierSnapshot> multiple = ConcurrentFrontierOperations.fork(root, "fork", "join",
                List.of(new BranchActivation(0, "left"), new BranchActivation(1, "right")));
        assertThatThrownBy(() -> new ContinuationSnapshot(List.of(multiple.get(0))))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessageContaining("missing a selected branch");
    }

    @Test
    void concurrentForkReplacesItsParentFrontier() {
        FrontierSnapshot root = FrontierSnapshot.root(ResumePoint.beforeElement("fork"), Map.of(), List.of());
        FrontierSnapshot child =
                ConcurrentFrontierOperations
            .fork(root, "fork", "join", List.of(new BranchActivation(0, "left")))
            .get(0);
        assertThatThrownBy(() -> new ContinuationSnapshot(List.of(root, child)))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessageContaining("replace its parent frontier");
    }

    @Test
    void parentFrontierCannotOwnDifferentConcurrentSplitsAtOnce() {
        FrontierSnapshot root = FrontierSnapshot.root(ResumePoint.beforeElement("fork"), Map.of(), List.of());
        FrontierSnapshot first =
                ConcurrentFrontierOperations
            .fork(root, "fork", "join", List.of(new BranchActivation(0, "left")))
            .get(0);
        FrontierSnapshot second = ConcurrentFrontierOperations
            .fork(root, "otherFork", "otherJoin", List.of(new BranchActivation(0, "right")))
            .get(0);
        assertThatThrownBy(() -> new ContinuationSnapshot(List.of(first, second)))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessageContaining("one shared fork owner");
    }

    @Test
    void parallelIterationMayCheckpointInsideSequentialScopes() {
        FrontierSnapshot iteration = iteration(List.of(PARENT_SCOPE, ITERATION_SCOPE, new WhileFrame("innerWhile", 0),
                new ForEachFrame("innerEach", 0, List.of("B"))));

        assertThat(new ContinuationSnapshot(List.of(controller(), iteration)).frontiers())
            .containsExactly(controller(), iteration);
    }

    @Test
    void iterationMustKeepItsControllersParentScopeCoordinates() {
        assertInvalidScopes(new WhileFrame("differentParent", 1), ITERATION_SCOPE);
        assertInvalidScopes(new WhileFrame("parent", 0), ITERATION_SCOPE);
        assertInvalidScopes(new ForEachFrame("parent", 1, List.of("A", "B")), ITERATION_SCOPE);
    }

    @Test
    void iterationFrameMustMatchItsControllerLoopAndIndex() {
        assertInvalidScopes(PARENT_SCOPE, new ParallelForEachFrame("differentLoop", 0, "A"));
        assertInvalidScopes(PARENT_SCOPE, new ParallelForEachFrame("loop", 1, "A"));
    }

    @Test
    void iterationFrameMustFollowItsControllersParentScopes() {
        assertInvalidScopes(ITERATION_SCOPE, PARENT_SCOPE);
        assertInvalidScopes(PARENT_SCOPE, new WhileFrame("inner", 0), ITERATION_SCOPE);
        assertInvalidScopes(PARENT_SCOPE, new WhileFrame("inner", 0));
    }

    @Test
    void sequentialSuffixCannotIntroduceAnUnownedParallelFrame() {
        assertInvalidScopes(PARENT_SCOPE, ITERATION_SCOPE, new ParallelForEachFrame("unowned", 0, "B"));
    }

    @Test
    void scopePathStillRejectsDuplicateLoopIdentities() {
        assertThatThrownBy(() -> iteration(List.of(PARENT_SCOPE, ITERATION_SCOPE, new WhileFrame("loop", 0))))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessageContaining("distinct non-null loops");
    }

    @Test
    void iterationStillRequiresItsActiveController() {
        FrontierSnapshot iteration = iteration(List.of(PARENT_SCOPE, ITERATION_SCOPE));
        List<FrontierSnapshot> invalidControllers = List.of(new FrontierSnapshot(FrontierId.ROOT,
                        ResumePoint.beforeElement("loop"), Map.of(), List.of(PARENT_SCOPE), List.of()),
                new FrontierSnapshot(FrontierId.ROOT, ResumePoint.beforeElement("differentLoop"), Map.of(),
                        List.of(PARENT_SCOPE), List.of(), new MultiInstanceState("differentLoop", 1, false)
                            .issueNext(1)),
                new FrontierSnapshot(FrontierId.ROOT, ResumePoint.beforeElement("loop"), Map.of(), List.of(PARENT_SCOPE),
                        List.of(), new MultiInstanceState("loop", 1, false)));
        for (FrontierSnapshot invalid : invalidControllers) {
            assertThatThrownBy(() -> new ContinuationSnapshot(List.of(invalid, iteration)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("active controller");
        }
    }

    @Test
    void activeIterationsCannotBeMissingOrDuplicated() {
        assertThatThrownBy(() -> new ContinuationSnapshot(List.of(controller())))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("active indices");
        FrontierSnapshot iteration = iteration(List.of(PARENT_SCOPE, ITERATION_SCOPE));
        assertThatThrownBy(() -> new ContinuationSnapshot(List.of(controller(), iteration, iteration)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("identities must be unique");
    }

    private static void assertInvalidScopes(ScopeFrame... frames) {
        FrontierSnapshot iteration = iteration(List.of(frames));
        assertThatThrownBy(() -> new ContinuationSnapshot(List.of(controller(), iteration)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("does not match its controller");
    }

    private static FrontierSnapshot controller() {
        return new FrontierSnapshot(FrontierId.ROOT, ResumePoint.beforeElement("loop"), Map.of(), List.of(PARENT_SCOPE),
                List.of(), new MultiInstanceState("loop", 1, false).issueNext(1));
    }

    private static FrontierSnapshot iteration(List<ScopeFrame> frames) {
        MultiInstanceBranchFrame branch = new MultiInstanceBranchFrame(FrontierId.ROOT, "loop", 0);
        return new FrontierSnapshot(branch.frontierId(), ResumePoint.afterElement("approval"), Map.of(), frames,
                List.of(branch));
    }
}
