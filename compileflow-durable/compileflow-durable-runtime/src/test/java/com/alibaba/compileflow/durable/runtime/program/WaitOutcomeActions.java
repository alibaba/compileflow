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
package com.alibaba.compileflow.durable.runtime.program;

import com.alibaba.compileflow.durable.api.wait.WaitOutcome;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

/**
 * Ordinary application Action used to verify typed Wait outcome inputs.
 */
public final class WaitOutcomeActions {
    public WaitOutcomeActions() {
    }

    public static String apply(WaitOutcome outcome, String choice) {
        return outcome == WaitOutcome.TIMED_OUT ? "TIMED_OUT" : choice;
    }

    public static String identity(String choice) {
        return choice;
    }

    public static WaitOutcome copyOutcome(WaitOutcome outcome) {
        return outcome;
    }

    public static WaitOutcome completedOutcome() {
        return WaitOutcome.COMPLETED;
    }

    public static String timedOut() {
        return "TIMED_OUT";
    }

    public static Instant followupDeadline(Instant resolvedAt) {
        return resolvedAt.truncatedTo(ChronoUnit.MILLIS).plusSeconds(1800);
    }
}
