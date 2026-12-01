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
package com.alibaba.compileflow.durable.api.control;

import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import java.util.Map;
import java.util.Objects;

/**
 * One immutable ADD or RELEASE request. The audit principal never grants authority.
 * ADD uses the cause's original command identity; RELEASE uses a different command
 * identity in the same scope. Actor and reason are retained in the command intent;
 * changing either on replay changes that intent. Supply audit text without sensitive information.
 *
 * @param hold exact Run authority and cause being changed
 * @param command original scoped identity of this ADD or RELEASE request
 * @param operation requested cause transition
 * @param causeOriginRef typed SHA-256 reference to the immutable origin material shared
 *        by this cause's ADD and RELEASE commands
 * @param actor host-supplied principal recorded for audit, not an authority grant
 * @param reason audit explanation containing 1 to 512 Unicode scalar values
 */
public record RunHoldCommand(RunHoldRef hold, ExternalControlRef command, Operation operation, String causeOriginRef,
        AuditPrincipal actor, String reason) {
    /**
     * Canonical schema identifier for command intent bytes.
     */
    public static final String SCHEMA = "cf.run-hold-command/1";

    /**
     * Requested transition of one hold cause, independent of the Run lifecycle.
     */
    public enum Operation {
        /**
         * Records a cause that blocks new ordinary work admission.
         */
        ADD,
        /**
         * Closes this cause without reopening a terminal Run or releasing other causes.
         */
        RELEASE
    }

    public RunHoldCommand {
        hold = Objects.requireNonNull(hold, "hold");
        command = Objects.requireNonNull(command, "command");
        operation = Objects.requireNonNull(operation, "operation");
        causeOriginRef = HoldMaterials.reference(causeOriginRef);
        actor = Objects.requireNonNull(actor, "actor");
        HoldMaterials.scalar(actor.value());
        reason = HoldMaterials.reason(reason);
        if (!command.scope().equals(hold.cause().scope())
                || (operation == Operation.ADD) != command.equals(hold.cause())) {
            throw new IllegalArgumentException(
                    "ADD must use the cause command; RELEASE must use a different command in its scope");
        }
    }

    /**
     * Encodes the complete request, including audit material, as bounded canonical UTF-8 JSON.
     *
     * @return a new byte array containing the original command intent
     */
    public byte[] bytes() {
        return HoldMaterials.bytes(Map.of("schema", SCHEMA, "hold", HoldMaterials.hold(hold), "command",
                        HoldMaterials.ref(command), "operation", operation.name(), "causeOriginRef", causeOriginRef,
                        "actor", actor.value(), "reason", reason), 16384);
    }

    /**
     * Identifies the exact request used to distinguish a replay from conflicting intent.
     *
     * @return the typed SHA-256 reference of {@link #bytes()}
     */
    public String intentDigest() {
        return HoldMaterials.digest(bytes());
    }

    @Override
    public String toString() {
        return "RunHoldCommand{runId=" + hold.runId() + ", operation=" + operation + '}';
    }
}
