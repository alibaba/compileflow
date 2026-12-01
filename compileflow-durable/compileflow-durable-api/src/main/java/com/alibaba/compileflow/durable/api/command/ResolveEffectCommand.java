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
package com.alibaba.compileflow.durable.api.command;

import com.alibaba.compileflow.durable.api.validation.DurableIdentifiers;
import com.alibaba.compileflow.durable.api.validation.DurableNumbers;
import com.alibaba.compileflow.durable.api.validation.DurablePayload;
import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Audited, revision-fenced resolution of one uncertain or known-not-executed gated Effect occurrence.
 *
 * <p>An UNKNOWN occurrence can be resolved before automatic recovery opens a review gate.
 * The revision is the observed occurrence authority generation: every new DISPATCH lease
 * and every new review gate advances it. Readiness releases never roll it back.</p>
 *
 * <p>The result map is copied at the top level only, accepts at most 1,024 entries with distinct
 * identity keys of at most 256 Unicode code points, and treats null as an empty map. Nested values
 * are not detached until typed serialization; callers must keep them stable through submission.
 * Only {@link EffectResolutionDecision#CONFIRM_SUCCEEDED} accepts a nonempty result.</p>
 *
 * @param runId owning Run identity
 * @param effectId exact Effect occurrence identity
 * @param expectedReviewRevision nonnegative current authority revision from the observed Effect
 * @param decision operator resolution decision
 * @param result confirmed typed business values, retained until synchronous submission; only for successful resolution
 * @param actor authenticated operator
 * @param reason bounded audit reason
 * @param auditContextId optional external audit correlation
 *
 * @author yusu
 */
public record ResolveEffectCommand(ProcessRunId runId, String effectId, long expectedReviewRevision,
        EffectResolutionDecision decision, Map<String, ?> result, AuditPrincipal actor, String reason,
        String auditContextId) {
    public ResolveEffectCommand {
        runId = Objects.requireNonNull(runId, "runId");
        effectId = DurableIdentifiers.requireCanonicalUuid(effectId, "effectId");
        expectedReviewRevision = DurableNumbers.requireNonNegative(expectedReviewRevision, "expectedReviewRevision");
        decision = Objects.requireNonNull(decision, "decision");
        Map<String, Object> resultSnapshot = new LinkedHashMap<>();
        if (result != null) {
            if (result.size() > DurablePayload.MAX_INPUT_ENTRIES) {
                throw new IllegalArgumentException(
                        "result must not contain more than " + DurablePayload.MAX_INPUT_ENTRIES + " entries");
            }
            result.forEach((key, value) -> {
                if (resultSnapshot.size() >= DurablePayload.MAX_INPUT_ENTRIES) {
                    throw new IllegalArgumentException(
                            "result must not contain more than " + DurablePayload.MAX_INPUT_ENTRIES + " entries");
                }
                String validated =
                        DurableIdentifiers.requireIdentity(key, "result key", DurablePayload.MAX_KEY_CHARACTERS);
                if (resultSnapshot.containsKey(validated)) {
                    throw new IllegalArgumentException("result keys must be distinct under value equality");
                }
                resultSnapshot.put(validated, value);
            });
        }
        result = Collections.unmodifiableMap(resultSnapshot);
        if (decision != EffectResolutionDecision.CONFIRM_SUCCEEDED && !result.isEmpty()) {
            throw new IllegalArgumentException("result is allowed only for CONFIRM_SUCCEEDED");
        }
        actor = Objects.requireNonNull(actor, "actor");
        reason = DurableIdentifiers.requireHumanText(reason, "reason", DurableIdentifiers.MAX_REASON_CHARACTERS);
        auditContextId = DurableIdentifiers.optionalIdentity(auditContextId, "auditContextId",
                DurableIdentifiers.MAX_AUDIT_CONTEXT_ID_CHARACTERS);
    }

    @Override
    public String toString() {
        return "ResolveEffectCommand{runId=" + runId + ", effectId=" + effectId + ", expectedReviewRevision="
                + expectedReviewRevision + ", decision=" + decision + '}';
    }
}
