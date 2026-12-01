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

import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;

/**
 * One portable time domain for Durable scheduling and its persisted authority timestamps.
 *
 * <p>The inclusive portable range is {@link #MINIMUM} through {@link #MAXIMUM}. Stored authority
 * timestamps retain their precision; absolute Wait deadlines require whole milliseconds, while
 * absolute Timer thresholds round upward to a whole millisecond. This range does not restrict
 * Instant values in ordinary business payloads.</p>
 *
 * @author yusu
 */
public final class DurableScheduleTime {
    public static final Instant MINIMUM = Instant.parse("1000-01-01T00:00:00Z");
    public static final Instant MAXIMUM = Instant.parse("9999-12-31T23:59:59.499Z");
    public static final Duration MAX_DELAY = Duration.ofDays(36500);
    public static final String FAILURE_CODE = "INVALID_TIME_VALUE";

    private DurableScheduleTime() {
    }

    /**
     * Requires a timestamp in the portable stored range without changing its precision.
     *
     * @param value timestamp to validate
     * @param name field name used in failures
     * @return the unchanged timestamp
     */
    public static Instant requireTimestamp(Instant value, String name) {
        if (value == null) {
            throw new InvalidValueException(name + " must not be null", null);
        }
        if (value.isBefore(MINIMUM) || value.isAfter(MAXIMUM)) {
            throw new InvalidValueException(name + " must be in [" + MINIMUM + ", " + MAXIMUM + "]", null);
        }
        return value;
    }

    /**
     * Requires an absolute Wait deadline with exactly representable millisecond precision.
     *
     * @param value requested absolute deadline
     * @param name field name used in failures
     * @return the unchanged millisecond deadline
     */
    public static Instant requireWaitDeadlineAt(Instant value, String name) {
        Instant deadline = requireTimestamp(value, name);
        if (deadline.getNano() % 1_000_000 != 0) {
            throw new InvalidValueException(name + " must use whole-millisecond precision", null);
        }
        return deadline;
    }

    /**
     * Validates an absolute Timer request, including the range of its effective stored threshold.
     * The original requested instant is retained until the Store materializes the boundary.
     *
     * @param value requested absolute wake time
     * @param name field name used in failures
     * @return the unchanged requested instant
     */
    public static Instant requireTimerWakeAt(Instant value, String name) {
        timerDueAt(value, name);
        return value;
    }

    /**
     * Rounds an absolute Timer upward by less than one millisecond, never firing it early.
     *
     * @param value requested absolute wake time
     * @param name field name used in failures
     * @return the effective millisecond threshold
     */
    public static Instant timerDueAt(Instant value, String name) {
        Instant requested = requireTimestamp(value, name);
        int remainder = requested.getNano() % 1_000_000;
        Instant effective = remainder == 0 ? requested : requested.plusNanos(1_000_000 - remainder);
        return requireTimestamp(effective, name);
    }

    /**
     * Requires a nonnegative whole-millisecond scheduling delay of at most 36500 days.
     *
     * @param value requested relative delay
     * @param name field name used in failures
     * @return the unchanged validated delay
     */
    public static Duration requireDelay(Duration value, String name) {
        try {
            return DurableNumbers.requireNonNegativeWholeMilliseconds(value, MAX_DELAY, name);
        } catch (IllegalArgumentException | NullPointerException invalid) {
            throw new InvalidValueException(invalid.getMessage(), invalid);
        }
    }

    /**
     * Materializes a relative schedule from the Store's locked authority time.
     *
     * @param authorityTime current time read while holding the Store lock
     * @param delay nonnegative whole-millisecond delay
     * @param name field name used in failures
     * @return the effective scheduled instant
     */
    public static Instant after(Instant authorityTime, Duration delay, String name) {
        Instant authority = requireTimestamp(authorityTime, "authorityTime");
        Duration interval = requireDelay(delay, name + " delay");
        try {
            return requireTimestamp(authority.plus(interval), name);
        } catch (DateTimeException | ArithmeticException overflow) {
            throw new InvalidValueException(name + " exceeds the Durable scheduling time range", overflow);
        }
    }

    /**
     * A deterministic invalid scheduling value, distinct from application or Store availability failures.
     * Only the owned scheduling validators can construct this classification.
     */
    public static final class InvalidValueException extends IllegalArgumentException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;

        private InvalidValueException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
