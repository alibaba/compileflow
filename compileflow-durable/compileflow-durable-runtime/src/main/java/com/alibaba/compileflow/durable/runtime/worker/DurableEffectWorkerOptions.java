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
package com.alibaba.compileflow.durable.runtime.worker;

import com.alibaba.compileflow.durable.api.validation.DurableIdentifiers;
import com.alibaba.compileflow.durable.api.validation.DurableNumbers;
import com.alibaba.compileflow.durable.spi.store.ClaimSelector;
import java.time.Duration;
import java.util.Objects;

/**
 * Operational Effect readiness backoff; lease policy belongs to the shared coordinator.
 *
 * @author yusu
 */
public record DurableEffectWorkerOptions(String workerId, Duration readinessBackoff, ClaimSelector claimSelector) {
    public DurableEffectWorkerOptions(String workerId, Duration readinessBackoff) {
        this(workerId, readinessBackoff, ClaimSelector.untagged());
    }

    public DurableEffectWorkerOptions {
        Objects.requireNonNull(claimSelector, "claimSelector");
        workerId = DurableIdentifiers.requireIdentity(workerId, "workerId", 128);
        readinessBackoff = DurableNumbers.requirePositiveWholeMilliseconds(readinessBackoff, Duration.ofHours(1),
                "readinessBackoff");
    }
}
