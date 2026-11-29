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
package com.alibaba.compileflow.durable.spi.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ClaimSelectorTest {
    @Test
    void exactRegisteredAndUntaggedSetsNeverWidenToEachOther() {
        var a = new ExecutionRequirementRef("a".repeat(64));
        var b = new ExecutionRequirementRef("b".repeat(64));
        var selector = ClaimSelector.registered(Set.of(a));
        assertThat(selector.matches(Optional.of(a))).isTrue();
        assertThat(selector.matches(Optional.of(b))).isFalse();
        assertThat(selector.matches(Optional.empty())).isFalse();
        assertThat(ClaimSelector.untagged().matches(Optional.empty())).isTrue();
        assertThat(ClaimSelector.untagged().matches(Optional.of(a))).isFalse();
        assertThat(ClaimSelector.registered(Set.of())).isEqualTo(ClaimSelector.none());
        assertThat(ClaimSelector.none().matches(Optional.empty())).isFalse();
        assertThat(ClaimSelector.none().matches(Optional.of(a))).isFalse();
    }

    @Test
    void referencesAreNativeCanonicalDigestsAndBoundedRegistrationsAreImmutable() {
        for (String bad : List.of("A".repeat(64), "sha256:" + "a".repeat(64), "a".repeat(63), " " + "a".repeat(64))) {
            assertThatThrownBy(() -> new ExecutionRequirementRef(bad)).isInstanceOf(IllegalArgumentException.class);
        }
        Set<ExecutionRequirementRef> source = new HashSet<>();
        source.add(new ExecutionRequirementRef("a".repeat(64)));
        ClaimSelector selector = ClaimSelector.registered(source);
        source.clear();
        assertThat(selector.requirements()).hasSize(1);
        Set<ExecutionRequirementRef> max = IntStream
            .range(0, 1024)
            .mapToObj(i -> new ExecutionRequirementRef(String.format(Locale.ROOT, "%064x", i)))
            .collect(Collectors.toSet());
        assertThat(ClaimSelector.registered(max).requirements()).hasSize(1024);
        max.add(new ExecutionRequirementRef("f".repeat(64)));
        assertThatThrownBy(() -> ClaimSelector.registered(max)).isInstanceOf(IllegalArgumentException.class);
    }
}
