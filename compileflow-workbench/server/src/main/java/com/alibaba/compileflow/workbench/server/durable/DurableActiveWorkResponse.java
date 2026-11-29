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
package com.alibaba.compileflow.workbench.server.durable;

import com.alibaba.compileflow.durable.api.work.ActiveEffect;
import com.alibaba.compileflow.durable.api.work.ActiveTimer;
import com.alibaba.compileflow.durable.api.work.ActiveWait;
import com.alibaba.compileflow.durable.api.work.ActiveWork;
import com.alibaba.compileflow.durable.api.effect.EffectExecutionStatus;
import com.alibaba.compileflow.durable.api.effect.EffectReadinessCode;
import com.alibaba.compileflow.workbench.server.api.RequestValueParser;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.Objects;

/**
 * Explicit occurrence discriminator; no Wait capabilities or Effect payloads are exposed.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record DurableActiveWorkResponse(@JsonProperty(required = true) Kind kind, Wait waitOccurrence, Timer timer,
        Effect effect) {
    public DurableActiveWorkResponse {
        Objects.requireNonNull(kind, "kind");
        if ((kind == Kind.WAIT) != (waitOccurrence != null) || (kind == Kind.TIMER) != (timer != null)
                || (kind == Kind.EFFECT) != (effect != null)) {
            throw new IllegalArgumentException("Active work must contain exactly the occurrence identified by kind");
        }
    }

    public enum Kind {
        WAIT,
        TIMER,
        EFFECT
    }

    public static DurableActiveWorkResponse from(ActiveWork work) {
        if (work instanceof ActiveWait wait) {
            return new DurableActiveWorkResponse(Kind.WAIT,
                    new Wait(wait.frontierId(), wait.elementId(), wait.event(), Long.toString(wait.occurrenceSequence()),
                            wait.createdAt(), wait.dueAt()), null, null);
        }
        if (work instanceof ActiveTimer timer) {
            return new DurableActiveWorkResponse(Kind.TIMER, null,
                    new Timer(timer.frontierId(), timer.elementId(), Long.toString(timer.occurrenceSequence()),
                            timer.createdAt(), timer.dueAt()), null);
        }
        if (work instanceof ActiveEffect effect) {
            return new DurableActiveWorkResponse(Kind.EFFECT, null, null,
                    new Effect(effect.effectId(), effect.frontierId(), effect.elementId(), effect.status(),
                            Long.toString(effect.occurrenceSequence()), effect.dispatchAttempts(),
                            effect.reconcileAttempts(), effect.unknownSince(), effect.readinessCode(),
                            effect.nextAttemptAt(), effect.reviewRequiredAt(), effect.reviewReason(),
                            Long.toString(effect.reviewRevision())));
        }
        throw new IllegalArgumentException("Unsupported active work");
    }

    @Schema(name = "DurableActiveWait")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Wait(@JsonProperty(required = true) String frontierId, @JsonProperty(required = true) String elementId,
            String event,
            @JsonProperty(required = true) @Schema(
                    type = "string", pattern = RequestValueParser.POSITIVE_DECIMAL_LONG_PATTERN, maxLength = 19) String occurrenceSequence,
            @JsonProperty(required = true) Instant createdAt, Instant dueAt) {}

    @Schema(name = "DurableActiveTimer")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Timer(@JsonProperty(required = true) String frontierId,
            @JsonProperty(required = true) String elementId,
            @JsonProperty(required = true) @Schema(
                    type = "string", pattern = RequestValueParser.POSITIVE_DECIMAL_LONG_PATTERN, maxLength = 19) String occurrenceSequence,
            @JsonProperty(required = true) Instant createdAt, @JsonProperty(required = true) Instant dueAt) {}

    @Schema(name = "DurableActiveEffect")
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Effect(@JsonProperty(required = true) String effectId,
            @JsonProperty(required = true) String frontierId, @JsonProperty(required = true) String elementId,
            @JsonProperty(required = true) EffectExecutionStatus status,
            @JsonProperty(required = true) @Schema(
                    type = "string", pattern = RequestValueParser.POSITIVE_DECIMAL_LONG_PATTERN, maxLength = 19) String occurrenceSequence,
            @JsonProperty(required = true) int dispatchAttempts, @JsonProperty(required = true) int reconcileAttempts,
            Instant unknownSince, EffectReadinessCode readinessCode, Instant nextAttemptAt, Instant reviewRequiredAt,
            String reviewReason,
            @JsonProperty(required = true) @Schema(
                    type = "string", pattern = RequestValueParser.NON_NEGATIVE_DECIMAL_LONG_PATTERN, maxLength = 19) String reviewRevision) {}
}
