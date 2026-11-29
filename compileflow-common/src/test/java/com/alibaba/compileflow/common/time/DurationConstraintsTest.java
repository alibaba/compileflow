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
package com.alibaba.compileflow.common.time;

import static org.assertj.core.api.Assertions.assertThat;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class DurationConstraintsTest {
    @Test
    void acceptsOnlyPositiveWholeMillisecondValuesWithinTheLongRange() {
        assertThat(DurationConstraints.isPositiveWholeMilliseconds(Duration.ofMillis(1))).isTrue();
        assertThat(DurationConstraints.isPositiveWholeMilliseconds(Duration.ofMillis(Long.MAX_VALUE))).isTrue();

        assertThat(DurationConstraints.isPositiveWholeMilliseconds(null)).isFalse();
        assertThat(DurationConstraints.isPositiveWholeMilliseconds(Duration.ZERO)).isFalse();
        assertThat(DurationConstraints.isPositiveWholeMilliseconds(Duration.ofMillis(-1))).isFalse();
        assertThat(DurationConstraints.isPositiveWholeMilliseconds(Duration.ofNanos(1_000_001))).isFalse();
        assertThat(DurationConstraints.isPositiveWholeMilliseconds(Duration.ofMillis(Long.MAX_VALUE).plusMillis(1))).isFalse();
        assertThat(DurationConstraints.isPositiveWholeMilliseconds(Duration.ofSeconds(Long.MAX_VALUE))).isFalse();
    }

    @Test
    void allowsZeroOnlyForNonNegativeWholeMillisecondValues() {
        assertThat(DurationConstraints.isNonNegativeWholeMilliseconds(Duration.ZERO)).isTrue();
        assertThat(DurationConstraints.isNonNegativeWholeMilliseconds(Duration.ofMillis(Long.MAX_VALUE))).isTrue();
        assertThat(DurationConstraints.isNonNegativeWholeMilliseconds(null)).isFalse();
        assertThat(DurationConstraints.isNonNegativeWholeMilliseconds(Duration.ofNanos(1))).isFalse();
        assertThat(DurationConstraints.isNonNegativeWholeMilliseconds(Duration.ofNanos(-1))).isFalse();
        assertThat(DurationConstraints.isNonNegativeWholeMilliseconds(Duration.ofMillis(-1))).isFalse();
        assertThat(DurationConstraints.isNonNegativeWholeMilliseconds(Duration.ofMillis(Long.MAX_VALUE).plusMillis(1)))
            .isFalse();
    }

    @Test
    void preservesWholeMillisecondsAndTheStricterNanosecondRange() {
        Duration largestWholeMilliseconds = Duration.ofMillis(Long.MAX_VALUE / 1_000_000);
        assertThat(DurationConstraints.isPositiveWholeMillisecondsRepresentableAsNanos(Duration.ofMillis(1))).isTrue();
        assertThat(DurationConstraints.isPositiveWholeMillisecondsRepresentableAsNanos(largestWholeMilliseconds)).isTrue();
        assertThat(DurationConstraints.isPositiveWholeMillisecondsRepresentableAsNanos(largestWholeMilliseconds.plusMillis(
                1)))
            .isFalse();
        assertThat(DurationConstraints.isPositiveWholeMillisecondsRepresentableAsNanos(Duration.ofNanos(Long.MAX_VALUE)))
            .isFalse();
        assertThat(DurationConstraints.isPositiveWholeMillisecondsRepresentableAsNanos(Duration.ofMillis(Long.MAX_VALUE)))
            .isFalse();
        assertThat(DurationConstraints.isPositiveWholeMillisecondsRepresentableAsNanos(null)).isFalse();
        assertThat(DurationConstraints.isPositiveWholeMillisecondsRepresentableAsNanos(Duration.ZERO)).isFalse();
    }
}
