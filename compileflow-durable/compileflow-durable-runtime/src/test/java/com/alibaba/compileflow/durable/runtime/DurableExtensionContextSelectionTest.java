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
package com.alibaba.compileflow.durable.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.spi.outbox.DurableOutboxSink;
import com.alibaba.compileflow.durable.spi.outbox.DurableOutboxSink.OutboundEvent;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionContext;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.common.extension.ExtensionManager;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class DurableExtensionContextSelectionTest {
    @TempDir
    Path directory;

    @BeforeEach
    void clearCalls() {
        LowerWait.CALLS.set(0);
        ScopedSink.CALLS.set(0);
        LowerSink.CALLS.set(0);
    }

    @Test
    void waitContextSelectsTheFirstSupportingProvider() throws Exception {
        try (URLClassLoader loader =
                DurableExtensionTestLoader.create(directory, LowerWait.class, ScopedWait.class, RejectedWait.class);
                ExtensionManager extensions = new ExtensionManager(loader)) {
            DurableWaitDescriptionProvider waits = waits(extensions);
            assertThat(waits.describeWait(waitContext("review"))).isEqualTo(Map.of("provider", "scoped"));
            assertThat(waits.describeWait(waitContext("other"))).isEqualTo(Map.of("provider", "lower"));
        }
    }

    @Test
    void unsupportedWaitRetainsTheEmptyApplicationDescription() throws Exception {
        try (URLClassLoader loader = DurableExtensionTestLoader.create(directory, ScopedWait.class);
                ExtensionManager extensions = new ExtensionManager(loader)) {
            assertThat(waits(extensions).describeWait(waitContext("other"))).isEmpty();
        }
    }

    @Test
    void selectedWaitFailureDoesNotInvokeAnotherProvider() throws Exception {
        try (URLClassLoader loader = DurableExtensionTestLoader.create(directory, ScopedWait.class, LowerWait.class);
                ExtensionManager extensions = new ExtensionManager(loader)) {
            DurableWaitDescriptionProvider waits = waits(extensions);
            assertThatThrownBy(() -> waits.describeWait(waitContext("fail"))).isSameAs(ScopedWait.FAILURE);
            assertThat(LowerWait.CALLS).hasValue(0);
        }
    }

    @Test
    void eventContextSelectsTheFirstSupportingSink() throws Exception {
        try (URLClassLoader loader =
                DurableExtensionTestLoader.create(directory, LowerSink.class, ScopedSink.class, RejectedSink.class);
                ExtensionManager extensions = new ExtensionManager(loader)) {
            DurableOutboxSink sink = sink(extensions);
            sink.deliver(event("orders"));
            sink.deliver(event("other"));
            assertThat(ScopedSink.CALLS).hasValue(1);
            assertThat(LowerSink.CALLS).hasValue(1);
        }
    }

    @Test
    void unsupportedEventIsNotAcknowledgedAsDelivered() throws Exception {
        try (URLClassLoader loader = DurableExtensionTestLoader.create(directory, ScopedSink.class);
                ExtensionManager extensions = new ExtensionManager(loader)) {
            DurableOutboxSink sink = sink(extensions);
            assertThatThrownBy(() -> sink.deliver(event("other")))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No DurableOutboxSink supports");
            assertThat(ScopedSink.CALLS).hasValue(0);
        }
    }

    @Test
    void selectedSinkFailurePropagatesWithoutTryingAnotherSink() throws Exception {
        try (URLClassLoader loader = DurableExtensionTestLoader.create(directory, ScopedSink.class, LowerSink.class);
                ExtensionManager extensions = new ExtensionManager(loader)) {
            DurableOutboxSink sink = sink(extensions);
            assertThatThrownBy(() -> sink.deliver(event("fail"))).isSameAs(ScopedSink.FAILURE);
            assertThat(LowerSink.CALLS).hasValue(0);
        }
    }

    private static DurableWaitDescriptionProvider waits(ExtensionManager extensions) {
        return DurableProcessEngineFactory.waitDescriptions(extensions.getExtensions(DurableWaitDescriptionProvider.EXT_CODE,
                DurableWaitDescriptionProvider.class));
    }

    private static DurableOutboxSink sink(ExtensionManager extensions) {
        return DurableProcessEngineFactory.outboxSink(extensions.getExtensions(DurableOutboxSink.EXT_CODE,
                DurableOutboxSink.class));
    }

    private static DurableWaitDescriptionContext waitContext(String nodeId) {
        return new DurableWaitDescriptionContext("orders", "a".repeat(64), nodeId, Map.of(), Map.of());
    }

    private static OutboundEvent event(String processCode) {
        return new OutboundEvent(UUID.randomUUID(), ProcessRunId.random(), "sales", processCode, null, "RUN_SUCCEEDED",
                null, Map.of());
    }

    @ExtensionRealization(priority = 700)
    public static final class RejectedWait implements DurableWaitDescriptionProvider {
        @Override
        public boolean support(DurableWaitDescriptionContext context) {
            return false;
        }

        @Override
        public Map<String, Object> describeWait(DurableWaitDescriptionContext context) {
            throw new AssertionError("Unsupported provider must not describe a Wait");
        }
    }

    @ExtensionRealization(priority = 600)
    public static final class ScopedWait implements DurableWaitDescriptionProvider {
        static final RuntimeException FAILURE = new IllegalStateException("Wait description failed");

        @Override
        public boolean support(DurableWaitDescriptionContext context) {
            return "review".equals(context.nodeId()) || "fail".equals(context.nodeId());
        }

        @Override
        public Map<String, Object> describeWait(DurableWaitDescriptionContext context) {
            if ("fail".equals(context.nodeId())) {
                throw FAILURE;
            }
            return Map.of("provider", "scoped");
        }
    }

    @ExtensionRealization(priority = 400)
    public static final class LowerWait implements DurableWaitDescriptionProvider {
        static final AtomicInteger CALLS = new AtomicInteger();

        @Override
        public Map<String, Object> describeWait(DurableWaitDescriptionContext context) {
            CALLS.incrementAndGet();
            return Map.of("provider", "lower");
        }
    }

    @ExtensionRealization(priority = 700)
    public static final class RejectedSink implements DurableOutboxSink {
        @Override
        public boolean support(OutboundEvent event) {
            return false;
        }

        @Override
        public void deliver(OutboundEvent event) {
            throw new AssertionError("Unsupported sink must not deliver an event");
        }
    }

    @ExtensionRealization(priority = 600)
    public static final class ScopedSink implements DurableOutboxSink {
        static final RuntimeException FAILURE = new IllegalStateException("Delivery failed");
        static final AtomicInteger CALLS = new AtomicInteger();

        @Override
        public boolean support(OutboundEvent event) {
            return "orders".equals(event.processCode()) || "fail".equals(event.processCode());
        }

        @Override
        public void deliver(OutboundEvent event) {
            if ("fail".equals(event.processCode())) {
                throw FAILURE;
            }
            CALLS.incrementAndGet();
        }
    }

    @ExtensionRealization(priority = 400)
    public static final class LowerSink implements DurableOutboxSink {
        static final AtomicInteger CALLS = new AtomicInteger();

        @Override
        public void deliver(OutboundEvent event) {
            CALLS.incrementAndGet();
        }
    }
}
