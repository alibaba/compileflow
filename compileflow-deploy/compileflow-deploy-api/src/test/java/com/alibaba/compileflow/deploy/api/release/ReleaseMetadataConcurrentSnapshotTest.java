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
package com.alibaba.compileflow.deploy.api.release;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.api.command.PublishProcessVersionCommand;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import org.junit.jupiter.api.Test;

class ReleaseMetadataConcurrentSnapshotTest {
    @Test
    void boundsImmutableCopyWhenConcurrentMetadataGrowsAfterTheSizeObservation() throws InterruptedException {
        assertBoundedSnapshot(ReleaseMetadata::immutableCopy);
    }

    @Test
    void boundsPublicationCommandWhenConcurrentMetadataGrowsAfterTheSizeObservation() throws InterruptedException {
        assertBoundedSnapshot(metadata -> new PublishProcessVersionCommand(ProcessRef.version("default", "order.flow",
                        "v1"), ProcessDefinition.inline(ProcessModelType.TBBPM, "order.flow", "<bpm/>"),
                "release-service", metadata)
            .getMetadata());
    }

    private static void assertBoundedSnapshot(Function<Map<String, String>, Map<String, String>> snapshotter)
            throws InterruptedException {
        Map<String, String> maximumMetadata = new LinkedHashMap<>();
        for (int index = 0; index < ReleaseMetadata.MAX_ENTRIES; index++) {
            maximumMetadata.put("key-" + index, "value");
        }
        assertThat(snapshotter.apply(maximumMetadata)).hasSize(ReleaseMetadata.MAX_ENTRIES);

        ConcurrentGrowthMetadata metadata = new ConcurrentGrowthMetadata();
        metadata.putAll(maximumMetadata);
        AtomicReference<Throwable> writerFailure = new AtomicReference<>();
        Thread writer = new Thread(() -> {
            try {
                await(metadata.sizeObserved);
                metadata.put("added-after-size-observation", "value");
            } catch (Throwable failure) {
                writerFailure.set(failure);
            } finally {
                metadata.insertionComplete.countDown();
            }
        }, "release-metadata-concurrent-growth");
        writer.setDaemon(true);
        writer.start();
        try {
            assertThatIllegalArgumentException()
                .isThrownBy(() -> snapshotter.apply(metadata))
                .withMessageContaining("metadata must not contain more than 64 entries");
        } finally {
            metadata.sizeObserved.countDown();
            writer.join(10_000L);
            assertThat(writer.isAlive()).as("metadata writer terminated").isFalse();
            assertThat(writerFailure.get()).as("metadata writer failure").isNull();
            assertThat(metadata.observedSize).isEqualTo(ReleaseMetadata.MAX_ENTRIES);
            assertThat(metadata.mappingCount()).isEqualTo(ReleaseMetadata.MAX_ENTRIES + 1L);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out coordinating concurrent metadata growth");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    private static final class ConcurrentGrowthMetadata extends ConcurrentHashMap<String, String> {
        private static final long serialVersionUID = 1L;
        private final transient CountDownLatch sizeObserved = new CountDownLatch(1);
        private final transient CountDownLatch insertionComplete = new CountDownLatch(1);
        private volatile int observedSize;

        @Override
        public int size() {
            int observed = super.size();
            observedSize = observed;
            sizeObserved.countDown();
            // Return a real size observation while a concurrent writer completes before iteration.
            await(insertionComplete);
            return observed;
        }
    }
}
