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
package com.alibaba.compileflow.engine.core.semantic.plan;

import com.alibaba.compileflow.engine.core.semantic.rules.ProtocolDuration;
import com.alibaba.compileflow.engine.core.semantic.rules.SemanticText;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;

/**
 * The deadline of one externally completed Wait. A relative duration starts when the Store
 * creates the Wait, while an absolute instant is independent of that time.
 *
 * @author yusu
 */
public sealed interface WaitDeadline permits WaitDeadline.None, WaitDeadline.Relative, WaitDeadline.Absolute {
    /**
     * An externally completed Wait without a time limit.
     */
    enum None implements WaitDeadline {
        INSTANCE
    }

    /**
     * A duration measured from creation of the Wait.
     */
    sealed interface Relative extends WaitDeadline permits After, AfterExpression {
    }

    /**
     * An absolute cutoff instant.
     */
    sealed interface Absolute extends WaitDeadline permits At, AtExpression {
    }

    /**
     * A deadline whose duration or instant is computed on entering the Wait.
     */
    sealed interface Expression permits AfterExpression, AtExpression {
        String expression();
    }

    /**
     * A fixed relative duration at whole-millisecond precision.
     *
     * @param value duration measured from Wait creation
     */
    record After(Duration value) implements Relative {
        public After {
            if (ProtocolDuration.requireNonNegativeMillis(value, "timeout") > Duration.ofDays(36500).toMillis()) {
                throw new IllegalArgumentException("Wait timeout must be in [PT0S, P36500D]");
            }
        }
    }

    /**
     * A relative deadline expression with a Duration result.
     *
     * @param expression exact source of the duration expression
     */
    record AfterExpression(String expression) implements Relative, Expression {
        public AfterExpression {
            expression = SemanticText.requireReadOnlyExpression(expression, "Wait timeoutExpression");
        }
    }

    /**
     * A fixed absolute instant. The original spelling is part of the semantic fingerprint.
     */
    final class At implements Absolute {
        private final String text;
        private final Instant value;

        /**
         * Parses an absolute Wait deadline and retains its fingerprint representation.
         *
         * @param text exact ISO-8601 instant literal
         */
        public At(String text) {
            this.text = SemanticText.requireIdentity(text, "Wait deadlineAt");
            try {
                value = Instant.parse(this.text);
            } catch (DateTimeParseException invalid) {
                throw new IllegalArgumentException("Wait deadlineAt must be an ISO-8601 Instant", invalid);
            }
            if (value.getNano() % 1_000_000 != 0) {
                throw new IllegalArgumentException("Wait deadlineAt must use whole milliseconds");
            }
        }

        public Instant value() {
            return value;
        }

        public String text() {
            return text;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof At at && text.equals(at.text);
        }

        @Override
        public int hashCode() {
            return text.hashCode();
        }

        @Override
        public String toString() {
            return text;
        }
    }

    /**
     * An absolute deadline expression with an Instant result.
     *
     * @param expression exact source of the instant expression
     */
    record AtExpression(String expression) implements Absolute, Expression {
        public AtExpression {
            expression = SemanticText.requireReadOnlyExpression(expression, "Wait deadlineAtExpression");
        }
    }

    /**
     * Decodes the mutually exclusive XML spellings used by both Process formats.
     *
     * @param timeout relative duration literal or null
     * @param timeoutExpression duration expression or null
     * @param deadlineAt absolute instant literal or null
     * @param deadlineAtExpression instant expression or null
     * @return the selected deadline, or {@link None#INSTANCE} if every attribute was absent
     */
    static WaitDeadline from(String timeout, String timeoutExpression, String deadlineAt, String deadlineAtExpression) {
        int count = (timeout == null ? 0 : 1) + (timeoutExpression == null ? 0 : 1) + (deadlineAt == null ? 0 : 1)
                + (deadlineAtExpression == null ? 0 : 1);
        if (count > 1) {
            throw new IllegalArgumentException(
                    "Wait accepts at most one timeout, timeoutExpression, deadlineAt, or deadlineAtExpression");
        }
        if (timeout != null) {
            return new After(Duration.ofMillis(ProtocolDuration.parseNonNegativeMillis(timeout, "Wait timeout")));
        }
        if (timeoutExpression != null) {
            return new AfterExpression(timeoutExpression);
        }
        if (deadlineAt != null) {
            return new At(deadlineAt);
        }
        return deadlineAtExpression == null ? None.INSTANCE : new AtExpression(deadlineAtExpression);
    }
}
