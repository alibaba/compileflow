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
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class DurableScheduleTimeTest {
    @Test
    void inclusiveStoredBoundariesAndTimerCeilingAreExact() {
        for (Instant boundary : List.of(DurableScheduleTime.MINIMUM, DurableScheduleTime.MAXIMUM, Instant.EPOCH)) {
            assertThat(DurableScheduleTime.requireWaitDeadlineAt(boundary, "deadline")).isEqualTo(boundary);
            assertThat(DurableScheduleTime.timerDueAt(boundary, "timer")).isEqualTo(boundary);
        }
        Instant requested = Instant.parse("2026-11-15T00:00:00.123000001Z");
        assertThat(DurableScheduleTime.requireTimerWakeAt(requested, "timer")).isEqualTo(requested);
        assertThat(DurableScheduleTime.timerDueAt(requested, "timer")).isEqualTo(Instant.parse(
                "2026-11-15T00:00:00.124Z"));
        assertThat(DurableScheduleTime.timerDueAt(DurableScheduleTime.MAXIMUM.minusNanos(1), "timer"))
            .isEqualTo(DurableScheduleTime.MAXIMUM);
    }

    @Test
    void invalidAbsoluteValuesCannotWrapOrCrossTheStoredRange() {
        Instant alias = Instant.EPOCH.plusSeconds(18446744073709551L).plusMillis(616);
        for (Instant invalid :
                List.of(DurableScheduleTime.MINIMUM.minusNanos(1), DurableScheduleTime.MAXIMUM.plusNanos(1), alias,
                        Instant.MIN, Instant.MAX)) {
            assertThatThrownBy(() -> DurableScheduleTime.requireWaitDeadlineAt(invalid, "deadline"))
                .isInstanceOf(DurableScheduleTime.InvalidValueException.class);
            assertThatThrownBy(() -> DurableScheduleTime.timerDueAt(invalid, "timer"))
                .isInstanceOf(DurableScheduleTime.InvalidValueException.class);
        }
        assertThatThrownBy(() -> DurableScheduleTime.requireWaitDeadlineAt(Instant.EPOCH.plusNanos(1), "deadline"))
            .isInstanceOf(DurableScheduleTime.InvalidValueException.class)
            .hasMessageContaining("whole-millisecond");
        assertThatThrownBy(() -> DurableScheduleTime.requireWaitDeadlineAt(null, "deadline"))
            .isInstanceOf(DurableScheduleTime.InvalidValueException.class);
    }

    @Test
    void relativeSchedulesUseTheSameRangeAfterAuthorityTimeIsKnown() {
        assertThat(DurableScheduleTime.after(DurableScheduleTime.MAXIMUM.minusMillis(1), Duration.ofMillis(1), "dueAt"))
            .isEqualTo(DurableScheduleTime.MAXIMUM);
        assertThatThrownBy(() -> DurableScheduleTime.after(DurableScheduleTime.MAXIMUM, Duration.ofMillis(1), "dueAt"))
            .isInstanceOf(DurableScheduleTime.InvalidValueException.class)
            .hasMessageContaining("dueAt");
        for (Duration delay :
                List.of(Duration.ofNanos(1), Duration.ofMillis(-1), Duration.ofDays(36501),
                        Duration.ofSeconds(Long.MAX_VALUE))) {
            assertThatThrownBy(() -> DurableScheduleTime.requireDelay(delay, "delay"))
                .isInstanceOf(DurableScheduleTime.InvalidValueException.class);
        }
        assertThatThrownBy(() -> DurableScheduleTime.requireDelay(null, "delay"))
            .isInstanceOf(DurableScheduleTime.InvalidValueException.class);
        assertThat(DurableScheduleTime.after(Instant.EPOCH, Duration.ZERO, "dueAt")).isEqualTo(Instant.EPOCH);
    }
}
