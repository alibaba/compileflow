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
package com.alibaba.compileflow.durable.api.validation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.AbstractList;
import java.util.AbstractMap;
import java.util.AbstractSet;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntFunction;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class DurablePayloadTest {
    @Test
    void rootEntryBudgetCountsEntriesActuallyTraversed() {
        Map<String, Integer> source = mapReportingOneEntry(DurablePayload.MAX_INPUT_ENTRIES + 1);
        assertThatThrownBy(() -> DurablePayload.immutablePayload(source, "payload"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("must not contain more than " + DurablePayload.MAX_INPUT_ENTRIES + " entries");
    }

    @Test
    void nestedBudgetCountsEntriesActuallyTraversedAcrossContainerTypes() {
        // The iterator can observe more values than a weakly consistent size observation.
        List<Integer> list = new AbstractList<>() {
            @Override
            public Integer get(int index) {
                return index;
            }

            @Override
            public int size() {
                return 1;
            }

            @Override
            public Iterator<Integer> iterator() {
                return IntStream.range(0, 100_000).boxed().iterator();
            }
        };
        Set<Integer> set = setReportingOneEntry(100_000, index -> index);
        Map<String, Integer> map = mapReportingOneEntry(100_000);
        for (Object container : List.of(list, set, map)) {
            assertThatThrownBy(() -> DurablePayload.immutablePayload(Map.of("values", container), "payload"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("total nested collection entries exceed 100000 entries");
        }
    }

    @Test
    void exactAggregateBudgetIsAcceptedAndNextEntryIsRejected() {
        Map<String, Object> accepted =
                DurablePayload.immutablePayload(Map.of("values", Collections.nCopies(99_999, 1)), "payload");
        assertThat((List<?>) accepted.get("values")).hasSize(99_999);
        assertThatThrownBy(() -> DurablePayload.immutablePayload(Map.of("values", Collections.nCopies(100_000, 1)),
                "payload"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("total nested collection entries exceed 100000 entries");
    }

    private static Map<String, Integer> mapReportingOneEntry(int count) {
        return new AbstractMap<>() {
            @Override
            public Set<Entry<String, Integer>> entrySet() {
                return setReportingOneEntry(count, index -> Map.entry("key" + index, index));
            }
        };
    }

    private static <T> Set<T> setReportingOneEntry(int count, IntFunction<T> element) {
        return new AbstractSet<>() {
            @Override
            public Iterator<T> iterator() {
                return IntStream.range(0, count).mapToObj(element).iterator();
            }

            @Override
            public int size() {
                return 1;
            }
        };
    }

    @Test
    void nestedSetSnapshotRejectsLossyValueEqualityConversion() {
        Set<String> source = Collections.newSetFromMap(new IdentityHashMap<>());
        source.add(new String("same"));
        source.add(new String("same"));
        assertThat(source).hasSize(2);

        assertThatThrownBy(() -> DurablePayload.immutablePayload(Map.of("values", source), "payload"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("duplicate nested set element");
        assertThat(DurablePayload.immutablePayload(Map.of("values", Set.of("a", "b")), "payload"))
            .containsEntry("values", Set.of("a", "b"));
    }
}
