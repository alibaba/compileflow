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
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class BranchActivationTest {
    private static final int MAX_ACTIVATIONS = 256;
    private static final String BOUND_MESSAGE = "selectedActivations must contain 1..256 flow activations";

    @Test
    void copiesAndSortsAnIndependentSnapshotAtBothBounds() {
        List<BranchActivation> source = activations(MAX_ACTIVATIONS);
        Collections.reverse(source);

        List<BranchActivation> snapshot =
                BranchActivation.immutableSorted(source, "selectedActivations", 1, MAX_ACTIVATIONS);
        source.clear();

        assertThat(snapshot).hasSize(MAX_ACTIVATIONS).isSorted();
        assertThat(snapshot.get(0).stableIdentity()).isEqualTo("0");
        assertThat(snapshot.get(MAX_ACTIVATIONS - 1).stableIdentity()).isEqualTo("255");
        assertThatThrownBy(() -> snapshot.add(new BranchActivation(MAX_ACTIVATIONS, "extra")))
            .isInstanceOf(UnsupportedOperationException.class);
        BranchActivation only = new BranchActivation(0, "single");
        assertThat(BranchActivation.immutableSorted(List.of(only), "selectedActivations", 1, MAX_ACTIVATIONS))
            .containsExactly(only);
    }

    @Test
    void rejectsStableCountsOutsideTheBounds() {
        assertThatThrownBy(() -> BranchActivation.immutableSorted(List.of(), "selectedActivations", 1, MAX_ACTIVATIONS))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessage(BOUND_MESSAGE);
        assertThatThrownBy(() -> BranchActivation.immutableSorted(activations(MAX_ACTIVATIONS + 1),
                "selectedActivations", 1, MAX_ACTIVATIONS))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessage(BOUND_MESSAGE);
    }

    @Test
    void preservesNullAndDuplicateOrdinalRejection() {
        assertThatThrownBy(() -> BranchActivation.immutableSorted(null, "selectedActivations", 1, MAX_ACTIVATIONS))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> BranchActivation.immutableSorted(Collections.singletonList(null), "selectedActivations",
                1, MAX_ACTIVATIONS))
            .isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> BranchActivation.immutableSorted(List.of(new BranchActivation(0, "first"),
                        new BranchActivation(0, "second")), "selectedActivations", 1, MAX_ACTIVATIONS))
            .isInstanceOf(InvalidDurableStateException.class)
            .hasMessage("selectedActivations must contain distinct activation ordinals");
    }

    @Test
    void rejectsConcurrentGrowthPastTheMaximumDuringCopy() throws Exception {
        assertRejectedAfterMutation(source -> source.add(new BranchActivation(MAX_ACTIVATIONS, "extra")));
    }

    @Test
    void rejectsConcurrentShrinkBelowTheMinimumDuringCopy() throws Exception {
        assertRejectedAfterMutation(List::clear);
    }

    private static void assertRejectedAfterMutation(Consumer<List<BranchActivation>> mutation) throws Exception {
        PausingList source = new PausingList(activations(MAX_ACTIVATIONS));
        FutureTask<Void> modification = new FutureTask<>(() -> {
            try {
                assertThat(source.copyStarted.await(5, TimeUnit.SECONDS)).isTrue();
                mutation.accept(source);
                return null;
            } finally {
                source.mutationFinished.countDown();
            }
        });
        Thread writer = new Thread(modification, "branch-activation-mutation");
        writer.setDaemon(true);
        writer.start();
        try {
            assertThatThrownBy(() -> BranchActivation.immutableSorted(source, "selectedActivations", 1, MAX_ACTIVATIONS))
                .isInstanceOf(InvalidDurableStateException.class)
                .hasMessage(BOUND_MESSAGE);
            modification.get(5, TimeUnit.SECONDS);
        } finally {
            source.copyStarted.countDown();
            source.mutationFinished.countDown();
            writer.interrupt();
            writer.join(5_000L);
            assertThat(writer.isAlive()).isFalse();
        }
    }

    private static List<BranchActivation> activations(int count) {
        List<BranchActivation> values = new ArrayList<>();
        for (int index = 0; index < count; index++) {
            values.add(new BranchActivation(index, "branch-" + index));
        }
        return values;
    }

    private static final class PausingList extends CopyOnWriteArrayList<BranchActivation> {
        private static final long serialVersionUID = 1L;
        private final transient CountDownLatch copyStarted = new CountDownLatch(1);
        private final transient CountDownLatch mutationFinished = new CountDownLatch(1);

        private PausingList(List<BranchActivation> values) {
            super(values);
        }

        @Override
        public Iterator<BranchActivation> iterator() {
            copyStarted.countDown();
            try {
                if (!mutationFinished.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("Timed out waiting for activation mutation");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
            return super.iterator();
        }
    }
}
