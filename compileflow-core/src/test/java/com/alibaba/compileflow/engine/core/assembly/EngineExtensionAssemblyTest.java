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
package com.alibaba.compileflow.engine.core.assembly;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.core.EngineDependencies;
import com.alibaba.compileflow.engine.AliasRoutingOptions;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessAliasTarget;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessDataMapper;
import com.alibaba.compileflow.engine.ProcessExecutionOptions;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessObservabilityConfig;
import com.alibaba.compileflow.engine.core.mapping.JacksonProcessDataMapper;
import com.alibaba.compileflow.engine.core.routing.AliasAdmission;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompilerProvider;
import com.alibaba.compileflow.common.extension.Extension;
import com.alibaba.compileflow.common.extension.ExtensionException;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import com.alibaba.compileflow.common.extension.ExtensionResources;
import com.alibaba.compileflow.engine.spi.event.ProcessEvent;
import com.alibaba.compileflow.engine.spi.event.ProcessEventListener;
import com.alibaba.compileflow.engine.spi.execution.FailureContext;
import com.alibaba.compileflow.engine.spi.execution.FailureHandler;
import com.alibaba.compileflow.engine.spi.execution.FailureResolution;
import com.alibaba.compileflow.engine.spi.execution.RetryPolicy;
import com.alibaba.compileflow.engine.spi.observability.TraceIdProvider;
import com.alibaba.compileflow.engine.spi.routing.AliasTargeting;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasRoute;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasTargetingContext;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasTargetingPolicy;
import com.alibaba.compileflow.engine.spi.script.ScriptExecutor;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@Execution(ExecutionMode.SAME_THREAD)
public class EngineExtensionAssemblyTest {
    private static final List<String> DELIVERIES = new CopyOnWriteArrayList<>();
    private static final AtomicInteger REJECTED_POLICIES_CLOSED = new AtomicInteger();

    @BeforeEach
    void resetFixtures() {
        DELIVERIES.clear();
        REJECTED_POLICIES_CLOSED.set(0);
        CountingListener.INSTANCES.clear();
        CountingScriptExecutor.INSTANCES.clear();
        BlockingListener.entered = new CountDownLatch(1);
        BlockingListener.release = new CountDownLatch(1);
        BlockingListener.CLOSED.set(0);
        ReentrantCloseListener.ENGINE.set(null);
        ReentrantCloseListener.FAILURE.set(null);
        ReentrantCloseListener.CLOSED.set(0);
        ReentrantCloseListener.returned = new CountDownLatch(1);
    }

    @Test
    void ordinaryJavaCreationDiscoversListenersAndTraceProvider(@TempDir Path root) throws Exception {
        declare(root, LateListener.class, EarlyListener.class);
        declare(root, IndexedTraceProvider.class);
        try (URLClassLoader loader = loader(root);
                ProcessEngine engine = EngineAssembly.create(ProcessEngineConfig
            .builder()
            .classLoader(loader)
            .observability(ProcessObservabilityConfig.builder().eventsAsync(false).build())
            .build())) {
            var result =
                    engine.execute(ProcessRef.version("default", "absent", "v1"), Map.of(),
                            ProcessExecutionOptions.defaults());

            assertThat(result.getExecution().getTraceId()).isEqualTo("indexed-trace");
            assertThat(DELIVERIES).containsExactly("early", "late");
        }
    }

    @Test
    // Explicit closes verify idempotence while the second engine remains open.
    @SuppressWarnings("try")
    void reusingAConfigurationCreatesAndClosesIndependentOwnedExtensions(@TempDir Path root) throws Exception {
        declare(root, CountingListener.class);
        try (URLClassLoader loader = loader(root)) {
            ProcessEngineConfig config = ProcessEngineConfig.builder().classLoader(loader).build();
            assertThat(CountingListener.INSTANCES).isEmpty();
            try (ProcessEngine first = EngineAssembly.create(config);
                    ProcessEngine second = EngineAssembly.create(config)) {
                assertThat(second).isNotSameAs(first);
                assertThat(CountingListener.INSTANCES).hasSize(2);
                CountingListener firstListener = CountingListener.INSTANCES.get(0);
                CountingListener secondListener = CountingListener.INSTANCES.get(1);

                first.close();
                first.close();
                assertThat(firstListener.closed).hasValue(1);
                assertThat(secondListener.closed).hasValue(0);
            }
            assertThat(CountingListener.INSTANCES).allSatisfy(listener -> assertThat(listener.closed).hasValue(1));
        }
    }

    @Test
    @SuppressWarnings("try")
    void sameSpiClassUsesEachEnginesBorrowedResourcesBeforeExecution(@TempDir Path root) throws Exception {
        declare(root, ResourceTraceProvider.class);
        BorrowedTrace firstTrace = new BorrowedTrace("first-engine");
        BorrowedTrace secondTrace = new BorrowedTrace("second-engine");
        try (URLClassLoader loader = loader(root);
                ProcessEngine first = EngineAssembly.create(resourceConfig(loader, firstTrace));
                ProcessEngine second = EngineAssembly.create(resourceConfig(loader, secondTrace))) {
            assertThat(first
                .execute(ProcessRef.version("default", "absent", "v1"), Map.of(), ProcessExecutionOptions.defaults())
                .getExecution()
                .getTraceId())
                .isEqualTo("first-engine");
            first.close();
            assertThat(firstTrace.extensionCloses).hasValue(1);
            assertThat(secondTrace.extensionCloses).hasValue(0);
            assertThat(second
                .execute(ProcessRef.version("default", "absent", "v1"), Map.of(), ProcessExecutionOptions.defaults())
                .getExecution()
                .getTraceId())
                .isEqualTo("second-engine");
        }
        assertThat(firstTrace.initializations).hasValue(1);
        assertThat(secondTrace.initializations).hasValue(1);
        assertThat(secondTrace.extensionCloses).hasValue(1);
        assertThat(firstTrace.resourceCloses).hasValue(0);
        assertThat(secondTrace.resourceCloses).hasValue(0);
    }

    private static ProcessEngineConfig resourceConfig(ClassLoader loader, BorrowedTrace trace) {
        return ProcessEngineConfig
            .builder()
            .classLoader(loader)
            .extensionResources(ExtensionResources.builder().bind(BorrowedTrace.class, trace).build())
            .build();
    }

    private static final class BorrowedTrace implements AutoCloseable {
        final String traceId;
        final AtomicInteger initializations = new AtomicInteger();
        final AtomicInteger extensionCloses = new AtomicInteger();
        final AtomicInteger resourceCloses = new AtomicInteger();

        BorrowedTrace(String traceId) {
            this.traceId = traceId;
        }

        @Override
        public void close() {
            resourceCloses.incrementAndGet();
        }
    }

    @ExtensionRealization(priority = 900)
    public static final class ResourceTraceProvider implements TraceIdProvider, AutoCloseable {
        private BorrowedTrace trace;

        @Override
        public void initialize(ExtensionResources resources) {
            trace = resources.require(BorrowedTrace.class);
            trace.initializations.incrementAndGet();
        }

        @Override
        public String nextTraceId() {
            return trace.traceId;
        }

        @Override
        public void close() {
            trace.extensionCloses.incrementAndGet();
        }
    }

    @Test
    void unusedExtensionPointsStayLazyAndRepeatedQueriesReuseOneInstance(@TempDir Path root) throws Exception {
        declare(root, CountingListener.class);
        try (URLClassLoader loader = loader(root);
                EngineDependencies dependencies =
                EngineAssembly.assemble(ProcessEngineConfig.builder().classLoader(loader).build())) {
            assertThat(CountingListener.INSTANCES).isEmpty();
            var first =
                    dependencies.extensions().getExtensions(ProcessEventListener.EXT_CODE, ProcessEventListener.class);
            var second =
                    dependencies.extensions().getExtensions(ProcessEventListener.EXT_CODE, ProcessEventListener.class);
            assertThat(CountingListener.INSTANCES).hasSize(1);
            assertThat(first).singleElement().isSameAs(second.get(0));
        }
        assertThat(CountingListener.INSTANCES)
            .singleElement()
            .satisfies(listener -> assertThat(listener.closed).hasValue(1));
    }

    @Test
    void namedPolicyAndScriptBindingsUseDeclaredPriorities(@TempDir Path root) throws Exception {
        declare(root, IndexedRetryPolicy.class, PreferredRetryPolicy.class);
        declare(root, PreferredJavaExecutor.class);
        try (URLClassLoader loader = loader(root);
                EngineDependencies dependencies =
                EngineAssembly.assemble(ProcessEngineConfig.builder().classLoader(loader).build())) {
            assertThat(dependencies
                .extensions()
                .getNamedExtensions(RetryPolicy.EXT_CODE, RetryPolicy.class, policy -> RetryPolicy.requireCanonicalName(policy.name()))
                .get("transient-failure"))
                .isInstanceOf(PreferredRetryPolicy.class);
            assertThat(dependencies.scriptExecutors().getScriptExecutor("java"))
                .isInstanceOfSatisfying(PreferredJavaExecutor.class, executor -> assertThat(executor.languageReads)
                    .hasValue(1));
            assertThat(dependencies.scriptExecutors().getLanguageNames()).containsExactly("java");
            assertThat(dependencies.extensions().getExtension(ProcessDataMapper.EXT_CODE, ProcessDataMapper.class))
                .isInstanceOf(JacksonProcessDataMapper.class);
        }
    }

    @Test
    void declarationsDetermineListenerOrderAndSingleSelection(@TempDir Path root) throws Exception {
        declare(root, LateListener.class, MiddleListener.class, EarlyListener.class);
        declare(root, IndexedTraceProvider.class, PreferredTraceProvider.class);
        try (URLClassLoader loader = loader(root);
                ProcessEngine engine = EngineAssembly.create(ProcessEngineConfig
            .builder()
            .classLoader(loader)
            .observability(ProcessObservabilityConfig.builder().eventsAsync(false).build())
            .build())) {
            var result =
                    engine.execute(ProcessRef.version("default", "absent", "v1"), Map.of(),
                            ProcessExecutionOptions.defaults());

            assertThat(result.getExecution().getTraceId()).isEqualTo("preferred-trace");
            assertThat(DELIVERIES).containsExactly("early", "middle", "late");
        }
    }

    @Test
    void sharedAliasAdmissionUsesDiscoveredPoliciesAndRetainsItsAuthority(@TempDir Path root) throws Exception {
        declare(root, CandidateTargetingPolicy.class);
        ProcessRef.Alias alias = ProcessRef.alias("default", "order", "production");
        ProcessAliasRoute route =
                ProcessAliasRoute.canary(alias, "v1", "v2", 5_000, new AliasTargeting("test-targeting"), 4L);
        AtomicInteger authorityReads = new AtomicInteger();
        AliasAdmission shared = new AliasAdmission(requested -> {
            assertThat(requested).isEqualTo(alias);
            authorityReads.incrementAndGet();
            return Optional.of(route);
        });
        try (URLClassLoader loader = loader(root);
                EngineDependencies dependencies = EngineAssembly.assemble(ProcessEngineConfig
                            .builder()
                            .classLoader(loader)
                            .build(), new LocalRoutingState(), shared)) {
            var selection = dependencies.aliasAdmission().admit(alias, new AliasRoutingOptions("user-1"));

            assertThat(selection.target()).isEqualTo(ProcessAliasTarget.CANDIDATE);
            assertThat(selection.version().version()).isEqualTo("v2");
            assertThat(authorityReads).hasValue(1);
        }
    }

    @Test
    void invalidExtensionServiceDeclarationRetainsTheEngineConfigurationFailure(@TempDir Path root) throws Exception {
        Path service = root.resolve("META-INF/services/" + Extension.class.getName());
        Files.createDirectories(service.getParent());
        Files.writeString(service, "missing.extension.Provider\n", StandardCharsets.UTF_8);
        try (URLClassLoader loader = loader(root)) {
            ProcessEngineConfig config = ProcessEngineConfig.builder().classLoader(loader).build();
            assertThatThrownBy(() -> EngineAssembly.create(config))
                .isInstanceOfSatisfying(CompileFlowException.ConfigurationException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(ErrorCode.CF_CONFIG_001))
                .hasCauseInstanceOf(ExtensionException.class);
        }
    }

    @Test
    void startupFailureBeforeExecutorCreationClosesOwnedExtensions(@TempDir Path root) throws Exception {
        declare(root, CountingScriptExecutor.class);
        Path service = root.resolve("META-INF/services/" + ProcessSemanticCompilerProvider.class.getName());
        Files.createDirectories(service.getParent());
        Files.writeString(service, "missing.semantic.Provider\n", StandardCharsets.UTF_8);
        try (URLClassLoader loader = loader(root)) {
            ProcessEngineConfig config = ProcessEngineConfig.builder().classLoader(loader).build();
            assertThatThrownBy(() -> EngineAssembly.create(config))
                .isInstanceOf(CompileFlowException.ConfigurationException.class)
                .hasMessageContaining("Failed to discover semantic compiler providers");
            assertThat(CountingScriptExecutor.INSTANCES)
                .singleElement()
                .satisfies(listener -> assertThat(listener.closed).hasValue(1));
        }
    }

    @Test
    void bindingFailureClosesAlreadyConstructedExtensions(@TempDir Path root) throws Exception {
        declare(root, CountingScriptExecutor.class, InvalidScriptExecutor.class);
        try (URLClassLoader loader = loader(root)) {
            ProcessEngineConfig config = ProcessEngineConfig.builder().classLoader(loader).build();
            assertThatThrownBy(() -> EngineAssembly.assemble(config))
                .isInstanceOf(CompileFlowException.ConfigurationException.class)
                .hasMessageContaining("Script language must use lowercase kebab-case");
            assertThat(CountingScriptExecutor.INSTANCES)
                .singleElement()
                .satisfies(executor -> assertThat(executor.closed).hasValue(1));
        }
    }

    @Test
    void discoveredRetryPolicyCannotClaimABuiltInName(@TempDir Path root) throws Exception {
        assertReservedPolicyRejected(root, ReservedRetryPolicy.class, "never");
    }

    @Test
    void discoveredFailureHandlerCannotClaimABuiltInName(@TempDir Path root) throws Exception {
        assertReservedPolicyRejected(root, ReservedFailureHandler.class, "continue");
    }

    private static void assertReservedPolicyRejected(Path root, Class<?> implementation, String reservedName)
            throws Exception {
        declare(root, CountingScriptExecutor.class);
        declare(root, implementation);
        try (URLClassLoader loader = loader(root)) {
            ProcessEngineConfig config = ProcessEngineConfig.builder().classLoader(loader).build();
            assertThatThrownBy(() -> EngineAssembly.create(config))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("name is reserved by CompileFlow: " + reservedName);
            assertThat(CountingScriptExecutor.INSTANCES)
                .singleElement()
                .satisfies(listener -> assertThat(listener.closed).hasValue(1));
            assertThat(REJECTED_POLICIES_CLOSED).hasValue(1);
        }
    }

    @Test
    void ownedListenersCloseOnlyAfterAsynchronousDeliveryDrains(@TempDir Path root) throws Exception {
        declare(root, BlockingListener.class);
        ExecutorService closer = Executors.newSingleThreadExecutor();
        try (URLClassLoader loader = loader(root);
                ProcessEngine engine = EngineAssembly.create(ProcessEngineConfig
            .builder()
            .classLoader(loader)
            .observability(ProcessObservabilityConfig.builder().eventsAsync(true).build())
            .shutdownTimeout(Duration.ofSeconds(5))
            .build())) {
            engine.execute(ProcessRef.version("default", "absent", "v1"), Map.of(), ProcessExecutionOptions.defaults());
            assertThat(BlockingListener.entered.await(5, TimeUnit.SECONDS)).isTrue();
            Future<?> close = closer.submit(engine::close);
            try {
                assertThatThrownBy(() -> close.get(100, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                assertThat(BlockingListener.CLOSED).hasValue(0);
            } finally {
                BlockingListener.release.countDown();
            }
            close.get(5, TimeUnit.SECONDS);
            assertThat(BlockingListener.CLOSED).hasValue(1);
        } finally {
            BlockingListener.release.countDown();
            closer.shutdownNow();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void extensionCloseCannotWaitOnItsOwnEngineCleanup(boolean ownerBarrier, @TempDir Path root) throws Exception {
        declare(root, ReentrantCloseListener.class);
        try (URLClassLoader loader = loader(root)) {
            var engine = EngineAssembly.create(ProcessEngineConfig
                .builder()
                .classLoader(loader)
                .shutdownTimeout(Duration.ofSeconds(1))
                .build());
            ReentrantCloseListener.ENGINE.set(ownerBarrier ? engine::closeAndAwaitTermination : engine::close);
            AtomicReference<Throwable> outerFailure = new AtomicReference<>();
            Thread shutdown = new Thread(() -> {
                try {
                    engine.close();
                } catch (Throwable failure) {
                    outerFailure.set(failure);
                }
            }, "extension-close-reentry-test");
            shutdown.setDaemon(true);
            shutdown.start();

            assertThat(ReentrantCloseListener.returned.await(5, TimeUnit.SECONDS)).isTrue();
            shutdown.join(TimeUnit.SECONDS.toMillis(5));
            assertThat(shutdown.isAlive()).isFalse();
            assertThat(ReentrantCloseListener.FAILURE.get())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("ProcessEngine cannot be closed from an active operation or engine callback");
            assertThat(outerFailure.get()).isNull();
            assertThat(ReentrantCloseListener.CLOSED).hasValue(1);
            engine.close();
            assertThat(ReentrantCloseListener.CLOSED).hasValue(1);
        }
    }

    private static URLClassLoader loader(Path root) throws Exception {
        return new URLClassLoader(new URL[] {root.toUri().toURL()}, EngineExtensionAssemblyTest.class.getClassLoader());
    }

    private static void declare(Path root, Class<?>... implementations) throws Exception {
        Path service = root.resolve("META-INF/services/" + Extension.class.getName());
        Files.createDirectories(service.getParent());
        StringBuilder content = new StringBuilder();
        for (Class<?> implementation : implementations) {
            content.append(implementation.getName()).append('\n');
        }
        Files.writeString(service, content, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    @ExtensionRealization(priority = 900)
    public static final class EarlyListener implements ProcessEventListener {
        @Override
        public boolean support(ProcessEvent event) {
            return event instanceof ProcessEvent.ExecutionStarted;
        }

        @Override
        public void onEvent(ProcessEvent event) {
            DELIVERIES.add("early");
        }
    }

    @ExtensionRealization(priority = 500)
    public static final class MiddleListener implements ProcessEventListener {
        @Override
        public boolean support(ProcessEvent event) {
            return event instanceof ProcessEvent.ExecutionStarted;
        }

        @Override
        public void onEvent(ProcessEvent event) {
            DELIVERIES.add("middle");
        }
    }

    @ExtensionRealization(priority = 10)
    public static final class LateListener implements ProcessEventListener {
        @Override
        public boolean support(ProcessEvent event) {
            return event instanceof ProcessEvent.ExecutionStarted;
        }

        @Override
        public void onEvent(ProcessEvent event) {
            DELIVERIES.add("late");
        }
    }

    @ExtensionRealization
    public static final class IndexedTraceProvider implements TraceIdProvider {
        @Override
        public String nextTraceId() {
            return "indexed-trace";
        }
    }

    @ExtensionRealization(priority = 900)
    public static final class PreferredTraceProvider implements TraceIdProvider {
        @Override
        public String nextTraceId() {
            return "preferred-trace";
        }
    }

    @ExtensionRealization
    public static final class CountingListener implements ProcessEventListener, AutoCloseable {
        private static final List<CountingListener> INSTANCES = new CopyOnWriteArrayList<>();
        private final AtomicInteger closed = new AtomicInteger();

        public CountingListener() {
            INSTANCES.add(this);
        }

        @Override
        public void onEvent(ProcessEvent event) {}

        @Override
        public void close() {
            closed.incrementAndGet();
        }
    }

    @ExtensionRealization
    public static final class IndexedRetryPolicy implements RetryPolicy {
        @Override
        public String name() {
            return "transient-failure";
        }

        @Override
        public boolean shouldRetryOn(Throwable failure) {
            return true;
        }
    }

    @ExtensionRealization(priority = 900)
    public static final class PreferredRetryPolicy implements RetryPolicy {
        @Override
        public String name() {
            return "transient-failure";
        }

        @Override
        public boolean shouldRetryOn(Throwable failure) {
            return false;
        }
    }

    @ExtensionRealization
    public static final class ReservedRetryPolicy implements RetryPolicy, AutoCloseable {
        @Override
        public String name() {
            return "never";
        }

        @Override
        public boolean shouldRetryOn(Throwable failure) {
            return false;
        }

        @Override
        public void close() {
            REJECTED_POLICIES_CLOSED.incrementAndGet();
        }
    }

    @ExtensionRealization
    public static final class ReservedFailureHandler implements FailureHandler, AutoCloseable {
        @Override
        public String name() {
            return "continue";
        }

        @Override
        public FailureResolution handle(FailureContext context) {
            return FailureResolution.CONTINUE_PROCESS;
        }

        @Override
        public void close() {
            REJECTED_POLICIES_CLOSED.incrementAndGet();
        }
    }

    @ExtensionRealization
    public static final class CandidateTargetingPolicy implements ProcessAliasTargetingPolicy {
        @Override
        public String name() {
            return "test-targeting";
        }

        @Override
        public Optional<ProcessAliasTarget> target(ProcessAliasTargetingContext context) {
            return Optional.of(ProcessAliasTarget.CANDIDATE);
        }
    }

    @ExtensionRealization(priority = 100)
    public static final class PreferredJavaExecutor implements ScriptExecutor {
        private final AtomicInteger languageReads = new AtomicInteger();

        @Override
        public String language() {
            languageReads.incrementAndGet();
            return "java";
        }

        @Override
        public void validate(ScriptProgramSpec spec) {}

        @Override
        public ScriptProgram compile(ScriptProgramSpec spec) {
            return this::language;
        }

        @Override
        public Object evaluate(ScriptProgram script, Map<String, ?> context) {
            return null;
        }
    }

    @ExtensionRealization
    public static final class CountingScriptExecutor implements ScriptExecutor, AutoCloseable {
        private static final List<CountingScriptExecutor> INSTANCES = new CopyOnWriteArrayList<>();
        private final AtomicInteger closed = new AtomicInteger();

        public CountingScriptExecutor() {
            INSTANCES.add(this);
        }

        @Override
        public String language() {
            return "counted";
        }

        @Override
        public void validate(ScriptProgramSpec spec) {}

        @Override
        public ScriptProgram compile(ScriptProgramSpec spec) {
            return this::language;
        }

        @Override
        public Object evaluate(ScriptProgram script, Map<String, ?> context) {
            return null;
        }

        @Override
        public void close() {
            closed.incrementAndGet();
        }
    }

    @ExtensionRealization
    public static final class InvalidScriptExecutor implements ScriptExecutor {
        @Override
        public String language() {
            return "invalid language";
        }

        @Override
        public void validate(ScriptProgramSpec spec) {}

        @Override
        public ScriptProgram compile(ScriptProgramSpec spec) {
            return this::language;
        }

        @Override
        public Object evaluate(ScriptProgram script, Map<String, ?> context) {
            return null;
        }
    }

    @ExtensionRealization
    public static final class BlockingListener implements ProcessEventListener, AutoCloseable {
        private static CountDownLatch entered;
        private static CountDownLatch release;
        private static final AtomicInteger CLOSED = new AtomicInteger();

        @Override
        public boolean support(ProcessEvent event) {
            return event instanceof ProcessEvent.ExecutionStarted;
        }

        @Override
        public void onEvent(ProcessEvent event) {
            entered.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Test listener was not released");
                }
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Test listener was interrupted", failure);
            }
        }

        @Override
        public void close() {
            CLOSED.incrementAndGet();
        }
    }

    @ExtensionRealization
    public static final class ReentrantCloseListener implements ProcessEventListener, AutoCloseable {
        private static final AtomicReference<Runnable> ENGINE = new AtomicReference<>();
        private static final AtomicReference<Throwable> FAILURE = new AtomicReference<>();
        private static final AtomicInteger CLOSED = new AtomicInteger();
        private static CountDownLatch returned;

        @Override
        public void onEvent(ProcessEvent event) {}

        @Override
        public void close() {
            CLOSED.incrementAndGet();
            try {
                ENGINE.get().run();
            } catch (Throwable failure) {
                FAILURE.set(failure);
            } finally {
                returned.countDown();
            }
        }
    }
}
