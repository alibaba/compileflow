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
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.api.Test;

class MultiInstanceStateTest {
    @Test
    void arbitraryCompletionOrdersMatchAnIndependentIndexLedgerIncludingNullResults() {
        Random random = new Random(731_129);
        for (boolean collect : List.of(false, true)) {
            for (int sample = 0; sample < 100; sample++) {
                int total = 1 + random.nextInt(100);
                int capacity = 1 + random.nextInt(64);
                MultiInstanceState state = new MultiInstanceState("loop", total, collect);
                Set<Integer> active = new HashSet<>();
                Set<Integer> completed = new HashSet<>();
                List<Object> expected = new ArrayList<>(Collections.nCopies(total, null));
                int issued = 0;
                while (completed.size() < total) {
                    if (issued < total && active.size() < capacity && (active.isEmpty() || random.nextBoolean())) {
                        state = state.issueNext(capacity);
                        active.add(issued++);
                    } else {
                        int index = new ArrayList<>(active).get(random.nextInt(active.size()));
                        Object result = index % 3 == 0 ? null : "result-" + index;
                        state = state.recordResult(index, result);
                        active.remove(index);
                        completed.add(index);
                        expected.set(index, result);
                    }
                    assertThat(state.activeIndices()).isEqualTo(active);
                    assertThat(state.completedCount()).isEqualTo(completed.size());
                    assertThat(state.nextIndex()).isEqualTo(issued);
                    MultiInstanceState restored = new MultiInstanceState("loop", total, state.resultsForEncoding(),
                            state.activeIndices(), state.completedCount(), state.nextIndex());
                    assertThat(restored).isEqualTo(state);
                    state = restored;
                }
                assertThat(state.complete()).isTrue();
                if (collect) {
                    assertThat(state.orderedResults()).isEqualTo(expected);
                } else {
                    assertThat(state.resultsForEncoding()).isEmpty();
                }
            }
        }
    }

    @Test
    void rejectsSingleFieldIssuanceCorruptionAndOutOfDomainCounts() {
        MultiInstanceState valid = new MultiInstanceState("loop", 6, List.of(), Set.of(4), 4, 5);
        assertThat(valid.completedCount()).isEqualTo(4);
        assertThatThrownBy(() -> new MultiInstanceState("loop", 6, List.of(), Set.of(4), 4, 6))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MultiInstanceState("loop", 6, List.of(), Set.of(5), 4, 5))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MultiInstanceState("loop", 6, List.of(), Set.of(4), -1, 5))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new MultiInstanceState("loop", 6, List.of(), Set.of(4), 6, 5))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> valid.recordResult(0, null)).isInstanceOf(IllegalArgumentException.class);
        MultiInstanceState completed = valid.recordResult(4, null);
        assertThatThrownBy(() -> completed.recordResult(4, null)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void controlStateDoesNotRetainOrTraverseCompletedHistory() {
        MultiInstanceState state = new MultiInstanceState("loop", Integer.MAX_VALUE, List.of(),
                Set.of(Integer.MAX_VALUE - 1), Integer.MAX_VALUE - 1, Integer.MAX_VALUE);
        assertThat(state.recordResult(Integer.MAX_VALUE - 1, null).complete()).isTrue();
    }
}
