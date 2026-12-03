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

import java.time.Duration;

/**
 * Exact, bounded representations of non-negative durations.
 *
 * @author yusu
 */
public final class DurationConstraints {
    private static final Duration MAX_DURATION_FOR_LONG_MILLIS = Duration.ofMillis(Long.MAX_VALUE);
    private static final Duration MAX_DURATION_FOR_LONG_NANOS = Duration.ofNanos(Long.MAX_VALUE);

    private DurationConstraints() {
    }

    /**
     * Tests whether a value is positive and exactly representable as a long millisecond count.
     *
     * @param value duration to inspect, or {@code null}
     * @return {@code true} only for positive, whole-millisecond values within the long range
     */
    public static boolean isPositiveWholeMilliseconds(Duration value) {
        return isNonNegativeWholeMilliseconds(value) && !value.isZero();
    }

    /**
     * Tests whether a value is non-negative and exactly representable as a long millisecond count.
     *
     * @param value duration to inspect, or {@code null}
     * @return {@code true} only for non-negative, whole-millisecond values within the long range
     */
    public static boolean isNonNegativeWholeMilliseconds(Duration value) {
        return value != null && !value.isNegative() && value.compareTo(MAX_DURATION_FOR_LONG_MILLIS) <= 0
                && value.getNano() % 1_000_000 == 0;
    }

    /**
     * Tests whether a positive whole-millisecond value also fits in a long nanosecond count.
     *
     * @param value duration to inspect, or {@code null}
     * @return {@code true} only when both exact representations are available
     */
    public static boolean isPositiveWholeMillisecondsRepresentableAsNanos(Duration value) {
        return isPositiveWholeMilliseconds(value) && value.compareTo(MAX_DURATION_FOR_LONG_NANOS) <= 0;
    }
}
