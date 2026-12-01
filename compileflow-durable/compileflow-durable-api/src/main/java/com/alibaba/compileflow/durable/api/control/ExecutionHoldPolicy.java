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

import java.util.Map;

/**
 * Immutable hold authority and capacity selected at original Run admission.
 * A current adapter cannot backfill this policy onto an existing Run.
 *
 * @param authorityId trusted authority permitted to manage this Run's hold causes; uses the
 *        same identity syntax as {@link ExternalControlRef}
 * @param maxLifetimeCauses maximum distinct causes over the Run's lifetime, including
 *        closed causes; must be between 1 and 1024
 */
public record ExecutionHoldPolicy(String authorityId, int maxLifetimeCauses) {
    /**
     * Canonical schema identifier for the policy bytes.
     */
    public static final String SCHEMA = "cf.run-hold-policy/1";

    public ExecutionHoldPolicy {
        authorityId = HoldMaterials.identity(authorityId, "authorityId");
        if (maxLifetimeCauses < 1 || maxLifetimeCauses > 1024) {
            throw new IllegalArgumentException("Hold capacity must be 1..1024");
        }
    }

    /**
     * Encodes the complete policy as bounded, canonical UTF-8 JSON.
     *
     * @return a new byte array containing the canonical policy
     */
    public byte[] bytes() {
        return HoldMaterials.bytes(Map.of("schema", SCHEMA, "authorityId", authorityId, "maxLifetimeCauses",
                        Integer.toString(maxLifetimeCauses)), 16384);
    }

    /**
     * Identifies the exact immutable policy material.
     *
     * @return the typed SHA-256 reference of {@link #bytes()}
     */
    public String reference() {
        return HoldMaterials.digest(bytes());
    }
}
