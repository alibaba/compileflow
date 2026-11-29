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
package com.alibaba.compileflow.examples.durable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.spi.outbox.DurableOutboxSink;
import com.alibaba.compileflow.durable.spi.outbox.DurableOutboxSink.OutboundEvent;
import com.alibaba.compileflow.common.extension.ExtensionManager;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DurableOutboxExtensionTest {
    @BeforeEach
    void clearNotifications() {
        DurableSampleApplication.DemoWaitNotifications.reset();
    }

    @Test
    void serviceDeclarationCreatesTheDeclaredSinkWithoutSpring() throws Exception {
        ProcessRunId runId = ProcessRunId.random();
        try (ExtensionManager extensions = new ExtensionManager(getClass().getClassLoader())) {
            DurableOutboxSink sink = sink(extensions);
            assertThat(sink).isInstanceOf(DurableSampleApplication.RecordingOutboxSink.class);
            sink.deliver(waitEvent(runId, UUID.randomUUID(), Map.of("waitToken", "opaque-first-token")));
            assertThat(DurableSampleApplication.DemoWaitNotifications.awaitWaitToken(runId, Duration.ZERO))
                .isEqualTo("opaque-first-token");
        }
    }

    @Test
    void separateEngineInstancesShareOnlyNotificationDataAndDeduplicateEvents() throws Exception {
        ProcessRunId firstRun = ProcessRunId.random();
        ProcessRunId secondRun = ProcessRunId.random();
        OutboundEvent firstEvent = waitEvent(firstRun, UUID.randomUUID(), Map.of("waitToken", "first-run-token"));
        try (ExtensionManager first = new ExtensionManager(getClass().getClassLoader());
                ExtensionManager second = new ExtensionManager(getClass().getClassLoader())) {
            DurableOutboxSink firstSink = sink(first);
            DurableOutboxSink secondSink = sink(second);
            assertThat(firstSink).isNotSameAs(secondSink);
            firstSink.deliver(waitEvent(secondRun, UUID.randomUUID(), Map.of("waitToken", "second-run-token")));
            firstSink.deliver(firstEvent);
            secondSink.deliver(firstEvent);
            assertThat(DurableSampleApplication.DemoWaitNotifications.awaitWaitToken(firstRun, Duration.ZERO))
                .isEqualTo("first-run-token");
            assertThat(DurableSampleApplication.DemoWaitNotifications.awaitWaitToken(secondRun, Duration.ZERO))
                .isEqualTo("second-run-token");
            assertThatThrownBy(() -> DurableSampleApplication.DemoWaitNotifications.awaitWaitToken(firstRun,
                    Duration.ZERO))
                .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void malformedWaitNotificationFailsWithoutRecordingAReceipt() throws Exception {
        ProcessRunId runId = ProcessRunId.random();
        UUID eventId = UUID.randomUUID();
        try (ExtensionManager extensions = new ExtensionManager(getClass().getClassLoader())) {
            DurableOutboxSink sink = sink(extensions);
            assertThatThrownBy(() -> sink.deliver(waitEvent(runId, eventId, Map.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("waitToken");
            assertThatThrownBy(() -> DurableSampleApplication.DemoWaitNotifications.awaitWaitToken(runId, Duration.ZERO))
                .isInstanceOf(IllegalStateException.class);
        }
    }

    private static DurableOutboxSink sink(ExtensionManager extensions) {
        return extensions.getExtension(DurableOutboxSink.EXT_CODE, DurableOutboxSink.class);
    }

    private static OutboundEvent waitEvent(ProcessRunId runId, UUID eventId, Map<String, Object> payload) {
        var process = DurableSampleApplication.PROCESS;
        return new OutboundEvent(eventId, runId, process.namespace(), process.code(), process, "WAIT_COMMITTED",
                UUID.randomUUID(), payload);
    }
}
