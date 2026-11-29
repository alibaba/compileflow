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
package com.alibaba.compileflow.durable.spi.store;

import com.alibaba.compileflow.durable.api.validation.DurableIdentifiers;

/**
 * Immutable content-addressed execution requirements, not a permission or mutable deployment alias.
 *
 * @param digest canonical lowercase 64-character SHA-256 digest without a prefix
 */
public record ExecutionRequirementRef(String digest) {
    public ExecutionRequirementRef {
        digest = DurableIdentifiers.requireSha256(digest, "executionRequirement");
    }
}
