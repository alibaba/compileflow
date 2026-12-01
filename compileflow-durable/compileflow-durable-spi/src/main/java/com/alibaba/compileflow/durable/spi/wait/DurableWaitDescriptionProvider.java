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
package com.alibaba.compileflow.durable.spi.wait;

import com.alibaba.compileflow.common.extension.Extension;
import com.alibaba.compileflow.common.extension.ExtensionPoint;
import java.util.Map;
import java.util.Objects;

/**
 * Deterministic application-provided description of an outward-facing Durable Wait.
 *
 * <p>The public extension point is intentionally limited to Wait description.
 * Wait results contain exactly the source fields declared by that Wait's outputs,
 * with types derived from their target Process variables. The exact Process Definition
 * validates them before commit; they are not interpreted by an application
 * callback after becoming Durable facts. Action invocation is resolved
 * internally from the exact Process definition by the current deployment;
 * there is no second Action/Effect registry or application binding identity
 * in this SPI.</p>
 *
 * <p>Implementations must be thread-safe because different Turns may describe Waits concurrently.
 * A failure prevents the Wait from being committed and fails the current Turn. The engine creates
 * and owns declared implementations. Providers are checked in descending priority order against
 * the exact Wait context; the first supporting provider describes the Wait. If none supports it,
 * the runtime uses an empty attribute map.</p>
 *
 * @author yusu
 */
public interface DurableWaitDescriptionProvider extends Extension<DurableWaitDescriptionContext> {
    String EXT_CODE = "com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider.describeWait";

    /**
     * Returns the default deterministic provider with no application Wait attributes.
     *
     * @return default provider
     */
    static DurableWaitDescriptionProvider defaults() {
        return new DurableWaitDescriptionProvider() {
        };
    }

    /**
     * Describes one outward-facing Wait before the boundary is committed.
     *
     * <p>The mapping is part of replayable Turn execution: it must be
     * deterministic, bounded, non-blocking, side-effect free, and derived only from the supplied
     * context. It must not perform external integration or rely on mutable ambient state. The
     * returned attributes are persisted atomically with the Wait and delivered only through the
     * authenticated Outbox sink. The complete notification, including Kernel fields around these
     * attributes, must fit the portable payload and encoded JSON limits before commit. Exceeding
     * the encoded JSON limits terminates the Run with {@code ENCODING_LIMIT_EXCEEDED} without issuing
     * the Wait or notification. Provider exceptions and invalid portable description values remain
     * Turn faults and may retry after the provider is corrected. The default returns empty attributes.</p>
     *
     * @param context exact Process semantics, Wait identity, and detached state
     * @return bounded application attributes for this Wait
     * @throws Exception when the Wait cannot be described safely
     */
    @ExtensionPoint(code = EXT_CODE)
    default Map<String, Object> describeWait(DurableWaitDescriptionContext context) throws Exception {
        Objects.requireNonNull(context, "context");
        return Map.of();
    }
}
