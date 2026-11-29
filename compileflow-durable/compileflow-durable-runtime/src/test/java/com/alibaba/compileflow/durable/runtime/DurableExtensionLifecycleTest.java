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
import static org.mockito.Mockito.mock;
import com.alibaba.compileflow.durable.api.DurableProcessEngine.WorkerState;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.spi.outbox.DurableOutboxSink;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.common.extension.Extension;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class DurableExtensionLifecycleTest {
    @TempDir
    Path directory;

    @BeforeEach
    void clearInstances() {
        DiscoveredWait.INSTANCES.clear();
    }

    @Test
    void configurationRejectsDirectExtensionInstances() {
        assertThat(Arrays
            .stream(DurableProcessEngineConfig.Builder.class.getMethods())
            .filter(method -> Arrays.stream(method.getParameterTypes()).anyMatch(Extension.class::isAssignableFrom)))
            .as("Durable extensions must be discovered and owned by ExtensionManager")
            .isEmpty();
    }

    @Test
    // Close one engine early to verify isolation; automatic close also verifies idempotent cleanup.
    @SuppressWarnings("try")
    void reusedConfigurationCreatesAndClosesIndependentDiscoveredInstances() throws Exception {
        try (URLClassLoader loader = DurableExtensionTestLoader.create(directory, DiscoveredWait.class)) {
            DurableProcessEngineConfig config = builder(loader).build();
            assertThat(DiscoveredWait.INSTANCES).isEmpty();
            try (DurableProcessEngine first = DurableProcessEngineFactory.create(config);
                    DurableProcessEngine second = DurableProcessEngineFactory.create(config)) {
                assertThat(DiscoveredWait.INSTANCES).hasSize(2);
                DiscoveredWait firstInstance = DiscoveredWait.INSTANCES.get(0);
                DiscoveredWait secondInstance = DiscoveredWait.INSTANCES.get(1);
                assertThat(firstInstance).isNotSameAs(secondInstance);
                first.close();
                assertThat(firstInstance.closed).hasValue(1);
                assertThat(secondInstance.closed).hasValue(0);
                assertThat(second.workerState()).isIn(WorkerState.DISABLED, WorkerState.STOPPED);
            }
            assertThat(DiscoveredWait.INSTANCES).allSatisfy(instance -> assertThat(instance.closed).hasValue(1));
        }
    }

    @Test
    void repeatedServiceEntriesConstructAndCloseOneInstance() throws Exception {
        try (URLClassLoader loader =
                DurableExtensionTestLoader.create(directory, DiscoveredWait.class, DiscoveredWait.class)) {
            try (DurableProcessEngine engine = DurableProcessEngineFactory.create(builder(loader).build())) {
                assertThat(engine.workerState()).isIn(WorkerState.DISABLED, WorkerState.STOPPED);
                assertThat(DiscoveredWait.INSTANCES).hasSize(1);
            }
            assertThat(DiscoveredWait.INSTANCES)
                .singleElement()
                .satisfies(instance -> assertThat(instance.closed).hasValue(1));
        }
    }

    @Test
    void rejectsReentrantCloseFromDiscoveredExtensionCleanup() throws Exception {
        ExecutorService closer = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "durable-extension-close-test");
            thread.setDaemon(true);
            return thread;
        });
        try (URLClassLoader loader = DurableExtensionTestLoader.create(directory, DiscoveredWait.class)) {
            DurableProcessEngine engine = DurableProcessEngineFactory.create(builder(loader).build());
            assertThat(DiscoveredWait.INSTANCES).hasSize(1);
            DiscoveredWait extension = DiscoveredWait.INSTANCES.get(0);
            extension.onClose = () -> assertThatThrownBy(engine::close)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("resource cleanup callback");
            // Bound the outer close as well: a regression otherwise waits for its own cleanup forever.
            closer.submit(engine::close).get(5, TimeUnit.SECONDS);
            assertThat(extension.closed).hasValue(1);
            // Reuse the cleanup thread to verify that the guard is cleared after resource release.
            closer.submit(engine::close).get(5, TimeUnit.SECONDS);
            assertThat(extension.closed).hasValue(1);
        } finally {
            // Closing the engine here could block cleanup on an uninterruptible reentrant self-wait.
            closer.shutdownNow();
        }
    }

    @Test
    void failedAssemblyClosesPreviouslyConstructedExtensions() throws Exception {
        try (URLClassLoader loader =
                DurableExtensionTestLoader.create(directory, DiscoveredWait.class, FailingOutbox.class)) {
            DurableProcessEngineConfig config = builder(loader).build();
            assertThatThrownBy(() -> DurableProcessEngineFactory.create(config))
                .isInstanceOfSatisfying(CompileFlowException.ConfigurationException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(ErrorCode.CF_CONFIG_001));
            assertThat(DiscoveredWait.INSTANCES)
                .singleElement()
                .satisfies(instance -> assertThat(instance.closed).hasValue(1));
        }
    }

    private DurableProcessEngineConfig.Builder builder(ClassLoader loader) {
        DurableProcessEngineConfig.Worker worker = DurableProcessEngineConfig.Worker.defaults();
        return DurableProcessEngineConfig
            .builder(mock(DurableStore.class))
            .classLoader(loader)
            .worker(
                    new DurableProcessEngineConfig.Worker(false, null, worker.leaseDuration(), worker.idlePollDelay(),
                            worker.turnFaultBackoff(), worker.turnMaxSteps(), worker.maxActiveIterations(), 1, 1, 1));
    }

    @ExtensionRealization
    public static final class DiscoveredWait implements DurableWaitDescriptionProvider, AutoCloseable {
        static final List<DiscoveredWait> INSTANCES = new CopyOnWriteArrayList<>();
        final AtomicInteger closed = new AtomicInteger();
        Runnable onClose = () -> {};

        public DiscoveredWait() {
            INSTANCES.add(this);
        }

        @Override
        public void close() {
            closed.incrementAndGet();
            onClose.run();
        }
    }

    @ExtensionRealization
    public static final class FailingOutbox implements DurableOutboxSink {
        public FailingOutbox() {
            throw new IllegalStateException("outbox construction failed");
        }

        @Override
        public void deliver(OutboundEvent event) {
            throw new AssertionError("An unconstructed sink cannot deliver");
        }
    }
}
