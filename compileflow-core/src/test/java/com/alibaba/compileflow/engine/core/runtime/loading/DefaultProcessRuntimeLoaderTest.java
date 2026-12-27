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
package com.alibaba.compileflow.engine.core.runtime.loading;

import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallGraphResolver;
import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallGraphPreparer;
import static com.alibaba.compileflow.engine.core.runtime.RuntimeTestFixtures.bindingKey;
import static com.alibaba.compileflow.engine.core.runtime.RuntimeTestFixtures.inline;
import static com.alibaba.compileflow.engine.core.runtime.RuntimeTestFixtures.resolved;
import static com.alibaba.compileflow.engine.core.runtime.RuntimeTestFixtures.versioned;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.core.preflight.ProcessPreflightService;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import com.alibaba.compileflow.engine.config.ProcessExecutorConfig;
import com.alibaba.compileflow.engine.core.concurrent.ProcessEngineExecutors;
import com.alibaba.compileflow.engine.core.runtime.NoOpProcessRuntime;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntime;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeEntry;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeIdentity;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeFactory;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeRequest;
import com.alibaba.compileflow.engine.core.runtime.cache.DefaultProcessRuntimeCache;
import com.alibaba.compileflow.engine.core.runtime.cache.ProcessRuntimeCache.ReleaseResult;
import com.alibaba.compileflow.engine.core.controlflow.StructuredControlFlowAnalyzer;
import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompiler.ProcessSemanticCompilation;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.source.ProcessDefinitionSnapshot;
import java.util.function.Function;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.HashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class DefaultProcessRuntimeLoaderTest {
    private static final ProcessCallGraphResolver CALLS =
            new ProcessCallGraphResolver(new ProcessCallGraphPreparer.Limits(8, 64), version -> null);
    private static final ProcessRuntime TEST_RUNTIME = NoOpProcessRuntime.INSTANCE;
    private static final Duration TEST_TIMEOUT = Duration.ofSeconds(2);
    private final ExecutorService callers = Executors.newCachedThreadPool();

    @AfterEach
    void stopCallers() throws InterruptedException {
        callers.shutdownNow();
        assertThat(callers.awaitTermination(5, TimeUnit.SECONDS))
            .as("test callers must terminate after every success or failure")
            .isTrue();
    }

    private static ProcessRuntimeRequest source(String namespace) {
        return versioned(namespace, "order.checkout", "1", "<process/>");
    }

    private static ProcessSemanticCompilation compilation(ProcessDefinitionSnapshot source) {
        ProcessSemanticPlan plan = new ProcessSemanticPlan(source.getCode(),
                TEST_RUNTIME.getSemanticPlan().getVariables(), TEST_RUNTIME.getSemanticPlan().getNodes());
        return new ProcessSemanticCompilation(plan, new StructuredControlFlowAnalyzer().analyze(plan));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void preflightPreparesRuntimeOnceWithoutInstallingIt(boolean lintEnabled) {
        AtomicInteger frontendCalls = new AtomicInteger();
        AtomicInteger backendCalls = new AtomicInteger();
        AtomicReference<ProcessSemanticCompilation> prepared = new AtomicReference<>();
        Function<ProcessDefinitionSnapshot, ProcessSemanticCompilation> frontend =
                source -> {
            frontendCalls.incrementAndGet();
            prepared.set(compilation(source));
            return prepared.get();
        };
        ProcessRuntimeFactory backend =
                (compiled, classLoader) -> {
            assertThat(compiled).isSameAs(prepared.get());
            backendCalls.incrementAndGet();
            return TEST_RUNTIME;
        };

        try (TestHarness harness = TestHarness.create(frontend, backend, TEST_TIMEOUT, 1)) {
            ProcessPreflightService preflight =
                    new ProcessPreflightService(harness.service, frontend, harness.executors.preflight(), CALLS);
            ProcessPreflightReport report = preflight.preflight(getClass().getClassLoader(),
                    ProcessDefinition.inline(ProcessModelType.TBBPM, "order.checkout", "<process/>"),
                    ProcessPreflightOptions.builder().lintEnabled(lintEnabled).runtimeCheckEnabled(true).build());

            assertThat(report.getOverallStatus()).isEqualTo(ProcessPreflightReport.OverallStatus.PASS);
            assertThat(report.getItems()).hasSize(lintEnabled ? 2 : 1);
            assertThat(frontendCalls).hasValue(1);
            assertThat(backendCalls).hasValue(1);
            assertThat(harness.cache.size()).isZero();
        }
    }

    @Test
    void backendFailurePreservesSuccessfulLintAndItsDiagnostic() {
        AtomicInteger frontendCalls = new AtomicInteger();
        AtomicInteger backendCalls = new AtomicInteger();
        Function<ProcessDefinitionSnapshot, ProcessSemanticCompilation> frontend =
                source -> {
            frontendCalls.incrementAndGet();
            return compilation(source);
        };
        ProcessRuntimeFactory backend =
                (compiled, classLoader) -> {
            backendCalls.incrementAndGet();
            throw new CompileFlowException(ErrorCode.CF_COMPILE_001, "Backend preparation rejected");
        };

        try (TestHarness harness = TestHarness.create(frontend, backend, TEST_TIMEOUT, 1)) {
            ProcessPreflightService preflight =
                    new ProcessPreflightService(harness.service, frontend, harness.executors.preflight(), CALLS);
            ProcessPreflightReport report = preflight.preflight(getClass().getClassLoader(),
                    ProcessDefinition.inline(ProcessModelType.TBBPM, "order.checkout", "<process/>"),
                    ProcessPreflightOptions.strict());

            assertThat(report.getOverallStatus()).isEqualTo(ProcessPreflightReport.OverallStatus.FAIL);
            assertThat(report.getItems())
                .extracting(ProcessPreflightReport.Item::getStatus)
                .containsExactly(ProcessPreflightReport.ItemStatus.PASS, ProcessPreflightReport.ItemStatus.FAIL);
            assertThat(report.getItems().get(1).getType()).isEqualTo(ProcessPreflightReport.ItemType.RUNTIME_CHECK);
            assertThat(report.getItems().get(1).getMessage()).isEqualTo("Backend preparation rejected");
            assertThat(frontendCalls).hasValue(1);
            assertThat(backendCalls).hasValue(1);
            assertThat(harness.cache.size()).isZero();
        }
    }

    @Test
    void preflightAndVersionLoadShareThePreparedRuntimeInFlight() throws Exception {
        AtomicInteger frontendCalls = new AtomicInteger();
        AtomicInteger backendCalls = new AtomicInteger();
        CountDownLatch runtimeStarted = new CountDownLatch(1);
        CountDownLatch releaseRuntime = new CountDownLatch(1);
        Function<ProcessDefinitionSnapshot, ProcessSemanticCompilation> frontend =
                source -> {
            frontendCalls.incrementAndGet();
            return compilation(source);
        };
        ProcessRuntimeFactory backend =
                (compiled, classLoader) -> {
            backendCalls.incrementAndGet();
            runtimeStarted.countDown();
            await(releaseRuntime);
            return TEST_RUNTIME;
        };
        AtomicReference<ProcessPreflightReport> report = new AtomicReference<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();

        try (TestHarness harness = TestHarness.create(frontend, backend, TEST_TIMEOUT, 2)) {
            ClassLoader classLoader = getClass().getClassLoader();
            CountDownLatch registrations = observeLoadRegistrations(harness.service, 2);
            ProcessPreflightService preflight =
                    new ProcessPreflightService(harness.service, frontend, harness.executors.preflight(), CALLS);
            Thread caller = new Thread(() -> {
                try {
                    report.set(preflight.preflight(classLoader,
                            ProcessDefinition.inline(ProcessModelType.TBBPM, "order.checkout", "<process/>"),
                            ProcessPreflightOptions.strict()));
                } catch (Throwable thrown) {
                    failure.set(thrown);
                }
            });
            caller.start();
            try {
                assertThat(runtimeStarted.await(2, TimeUnit.SECONDS)).isTrue();
                ProcessRuntimeRequest request = source("tenant");
                CompletableFuture<ProcessRuntimeEntry> follower = callAsync(() -> {
                    harness.service.loadBatch("batch-owner", classLoader, request);
                    return harness.cache.getIfPresent(bindingKey(request));
                });
                assertThat(registrations.await(1, TimeUnit.SECONDS)).isTrue();
                releaseRuntime.countDown();

                ProcessRuntimeEntry installed = follower.get(2, TimeUnit.SECONDS);
                caller.join(2_000L);
                assertThat(caller.isAlive()).isFalse();
                assertThat(failure.get()).isNull();
                assertThat(report.get().getOverallStatus()).isEqualTo(ProcessPreflightReport.OverallStatus.PASS);
                assertThat(frontendCalls).hasValue(1);
                assertThat(backendCalls).hasValue(1);
                assertThat(harness.cache.getIfPresent(bindingKey(request))).isSameAs(installed);
            } finally {
                releaseRuntime.countDown();
                caller.join(2_000L);
            }
        } finally {
            releaseRuntime.countDown();
        }
    }

    @ParameterizedTest
    @EnumSource(FailureStage.class)
    void scopesBothStagesAndRestoresWorkerClassLoader(FailureStage stage) throws Exception {
        ClassLoader compilationLoader = new ClassLoader(getClass().getClassLoader()) {
        };
        AtomicInteger frontendCalls = new AtomicInteger();
        AtomicInteger backendCalls = new AtomicInteger();
        AtomicReference<ProcessSemanticCompilation> compiled = new AtomicReference<>();
        RuntimeException expected = new IllegalArgumentException("failed " + stage);
        Function<ProcessDefinitionSnapshot, ProcessSemanticCompilation> frontend =
                source -> {
            assertThat(Thread.currentThread().getContextClassLoader()).isSameAs(compilationLoader);
            frontendCalls.incrementAndGet();
            if (stage == FailureStage.FRONTEND) {
                throw expected;
            }
            compiled.set(compilation(source));
            return compiled.get();
        };
        ProcessRuntimeFactory backend =
                (compilation, loader) -> {
            assertThat(Thread.currentThread().getContextClassLoader()).isSameAs(compilationLoader);
            assertThat(loader).isSameAs(compilationLoader);
            assertThat(compilation).isSameAs(compiled.get());
            backendCalls.incrementAndGet();
            if (stage == FailureStage.BACKEND) {
                throw expected;
            }
            return TEST_RUNTIME;
        };
        try (TestHarness harness = TestHarness.create(frontend, backend, TEST_TIMEOUT, 1)) {
            ClassLoader original = harness.executors
                .runtimeLoad()
                .submit(() -> Thread.currentThread().getContextClassLoader())
                .get(1, TimeUnit.SECONDS);
            if (stage == FailureStage.NONE) {
                ProcessRuntimeEntry first =
                        harness.service.loadExactSync(inline("order.checkout", "<process/>"), compilationLoader);
                assertThat(harness.service.loadExactSync(inline("order.checkout", "<process/>"), compilationLoader)).isSameAs(
                        first);
            } else {
                assertThatThrownBy(() -> harness.service.loadExactSync(inline("order.checkout", "<process/>"),
                        compilationLoader))
                    .isInstanceOf(CompileFlowException.class)
                    .hasCause(expected);
                assertThat(harness.cache.size()).isZero();
            }
            assertThat(frontendCalls).hasValue(1);
            assertThat(backendCalls).hasValue(stage == FailureStage.FRONTEND ? 0 : 1);
            assertThat(harness.executors
                .runtimeLoad()
                .submit(() -> Thread.currentThread().getContextClassLoader())
                .get(1, TimeUnit.SECONDS))
                .isSameAs(original);
        }
    }

    private enum FailureStage {
        NONE,
        FRONTEND,
        BACKEND
    }

    private <T> CompletableFuture<T> callAsync(Callable<T> call) {
        CompletableFuture<T> result = new CompletableFuture<>();
        callers.execute(() -> {
            try {
                result.complete(call.call());
            } catch (Throwable failure) {
                result.completeExceptionally(failure);
            }
        });
        return result;
    }

    private static CountDownLatch observeLoadRegistrations(DefaultProcessRuntimeLoader loader, int expected)
            throws ReflectiveOperationException {
        Field registryField = DefaultProcessRuntimeLoader.class.getDeclaredField("inflightRuntimeLoadRegistry");
        registryField.setAccessible(true);
        InflightRuntimeLoadRegistry registry = (InflightRuntimeLoadRegistry) registryField.get(loader);
        assertThat(registry.size()).as("observation must be installed before any runtime load").isZero();
        CountDownLatch registrations = new CountDownLatch(expected);
        Field inflightField = InflightRuntimeLoadRegistry.class.getDeclaredField("inflight");
        inflightField.setAccessible(true);
        inflightField.set(registry, new HashMap<ProcessRuntimeIdentity, InflightRuntimeLoadRegistry.Slot>() {
            @Override
            public InflightRuntimeLoadRegistry.Slot putIfAbsent(ProcessRuntimeIdentity key,
                    InflightRuntimeLoadRegistry.Slot value) {
                InflightRuntimeLoadRegistry.Slot existing = super.putIfAbsent(key, value);
                registrations.countDown();
                return existing;
            }
        });
        return registrations;
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Test compilation interrupted", interrupted);
        }
    }

    private static void awaitUninterruptibly(CountDownLatch latch) {
        boolean interrupted = false;
        while (latch.getCount() > 0L) {
            try {
                latch.await();
            } catch (InterruptedException ignored) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    @SuppressWarnings("try")
    void cachedExactRuntimeDoesNotReinstallAfterLoaderClose() throws Exception {
        AtomicBoolean pauseCacheHit = new AtomicBoolean();
        CountDownLatch cacheHit = new CountDownLatch(1);
        CountDownLatch releaseCacheHit = new CountDownLatch(1);
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(16) {
            @Override
            public ProcessRuntimeEntry getIfPresent(ProcessRuntimeIdentity identity) {
                ProcessRuntimeEntry entry = super.getIfPresent(identity);
                if (entry != null && pauseCacheHit.compareAndSet(true, false)) {
                    cacheHit.countDown();
                    awaitUninterruptibly(releaseCacheHit);
                }
                return entry;
            }
        };
        try (ProcessEngineExecutors executors = ProcessEngineExecutors.create(ProcessExecutorConfig.defaults());
                DefaultProcessRuntimeLoader loader = new DefaultProcessRuntimeLoader(cache,
                        (definition, binding, classLoader) -> resolved(definition, binding),
                        DefaultProcessRuntimeLoaderTest::compilation, (compiled, classLoader) -> TEST_RUNTIME,
                        executors.runtimeLoad(), TEST_TIMEOUT)) {
            ClassLoader classLoader = getClass().getClassLoader();
            loader.loadExactSync(inline("order.checkout", "<process/>"), classLoader);
            ProcessRuntimeRequest request = source("default");
            AtomicReference<Throwable> failure = new AtomicReference<>();
            pauseCacheHit.set(true);
            Thread caller = new Thread(() -> {
                try {
                    loader.loadBatch("batch-owner", classLoader, request);
                } catch (Throwable thrown) {
                    failure.set(thrown);
                }
            });
            caller.start();
            try {
                assertThat(cacheHit.await(2, TimeUnit.SECONDS)).isTrue();
                loader.close();
                cache.invalidateAll();
                releaseCacheHit.countDown();
                caller.join(2_000L);
                assertThat(caller.isAlive()).isFalse();
                assertThat(failure.get()).isInstanceOf(IllegalStateException.class).hasMessage(
                        "Runtime loader is closed");
                assertThat(cache.getIfPresent(bindingKey(request))).isNull();
                assertThat(cache.size()).isZero();
            } finally {
                releaseCacheHit.countDown();
                caller.join(2_000L);
            }
        }
    }

    @Test
    void finishedCompilationRemainsSharedUntilItsFirstCallerPublishes() throws Exception {
        AtomicInteger compilations = new AtomicInteger();
        CountDownLatch publishing = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(16) {
            @Override
            public ProcessRuntimeEntry cacheExact(ProcessRuntimeEntry entry) {
                publishing.countDown();
                awaitUninterruptibly(release);
                return super.cacheExact(entry);
            }
        };
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try (DefaultProcessRuntimeLoader loader = new DefaultProcessRuntimeLoader(cache,
                (definition, binding, classLoader) -> resolved(definition, binding),
                DefaultProcessRuntimeLoaderTest::compilation,
                (compiled, classLoader) -> {
                    compilations.incrementAndGet();
                    return TEST_RUNTIME;
                }, worker, TEST_TIMEOUT)) {
            ProcessRuntimeRequest request = inline("order.checkout", "<process/>");
            ClassLoader classLoader = getClass().getClassLoader();
            CompletableFuture<ProcessRuntimeEntry> first = callAsync(() -> loader.loadExactSync(request, classLoader));
            try {
                assertThat(publishing.await(2, TimeUnit.SECONDS)).isTrue();
                // Ensure the compiling worker has returned before a second caller arrives.
                worker.submit(() -> {}).get(2, TimeUnit.SECONDS);
                ProcessRuntimeEntry prepared = loader.prepareForPreflight(resolved(request), classLoader, null);
                assertThat(compilations).hasValue(1);
                assertThat(cache.getIfPresent(prepared.getRuntimeIdentity())).isNull();
                release.countDown();
                assertThat(first.get(2, TimeUnit.SECONDS)).isSameAs(prepared);
            } finally {
                release.countDown();
            }
        } finally {
            worker.shutdownNow();
            assertThat(worker.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void queuedLoadReusesRuntimePublishedBeforeExecution() throws Exception {
        AtomicInteger compilations = new AtomicInteger();
        ProcessRuntimeFactory factory =
                (source, classLoader) -> {
            compilations.incrementAndGet();
            return TEST_RUNTIME;
        };
        CountDownLatch workerBlocked = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        try (TestHarness harness = TestHarness.create(factory, TEST_TIMEOUT, 1)) {
            ProcessRuntimeRequest request = source("tenant");
            ClassLoader classLoader = getClass().getClassLoader();
            CountDownLatch registrations = observeLoadRegistrations(harness.service, 2);
            ProcessRuntimeEntry prepared = harness.service.prepareForPreflight(resolved(request), classLoader, null);
            harness.executors.runtimeLoad().submit(() -> {
                workerBlocked.countDown();
                await(releaseWorker);
            });
            try {
                assertThat(workerBlocked.await(2, TimeUnit.SECONDS)).isTrue();
                CompletableFuture<ProcessRuntimeEntry> queued = callAsync(() -> {
                    harness.service.loadBatch("batch-owner", classLoader, request);
                    return harness.cache.getIfPresent(bindingKey(request));
                });
                assertThat(registrations.await(1, TimeUnit.SECONDS)).isTrue();
                harness.cache.cacheExact(prepared);
                releaseWorker.countDown();

                assertThat(queued.get(2, TimeUnit.SECONDS)).isSameAs(prepared);
                assertThat(harness.cache.getIfPresent(bindingKey(request))).isSameAs(prepared);
                assertThat(compilations).hasValue(1);
            } finally {
                releaseWorker.countDown();
            }
        }
    }

    @Test
    void sharesCompilationAcrossNamespacesAndInstallsEveryCacheKey() throws Exception {
        AtomicInteger compilations = new AtomicInteger();
        CountDownLatch compilationStarted = new CountDownLatch(1);
        CountDownLatch releaseCompilation = new CountDownLatch(1);
        ProcessRuntimeFactory factory =
                (source, classLoader) -> {
            compilations.incrementAndGet();
            compilationStarted.countDown();
            await(releaseCompilation);
            return TEST_RUNTIME;
        };

        try (TestHarness harness = TestHarness.create(factory, TEST_TIMEOUT, 2)) {
            ProcessRuntimeRequest alpha = source("tenant-alpha");
            ProcessRuntimeRequest beta = source("tenant-beta");
            ClassLoader classLoader = getClass().getClassLoader();
            CountDownLatch registrations = observeLoadRegistrations(harness.service, 2);

            CompletableFuture<Void> batch = callAsync(() -> {
                harness.service.loadBatch("batch-owner", classLoader, alpha, beta);
                return null;
            });
            assertThat(compilationStarted.await(1, TimeUnit.SECONDS)).isTrue();
            assertThat(registrations.await(1, TimeUnit.SECONDS)).isTrue();
            releaseCompilation.countDown();
            batch.get(1, TimeUnit.SECONDS);

            ProcessRuntimeEntry alphaEntry = harness.cache.getIfPresent(bindingKey(alpha));
            ProcessRuntimeEntry betaEntry = harness.cache.getIfPresent(bindingKey(beta));

            assertThat(compilations).hasValue(1);
            assertThat(alphaEntry).isNotNull();
            assertThat(betaEntry).isSameAs(alphaEntry);
            assertThat(harness.cache.getIfPresent(bindingKey(alpha))).isSameAs(alphaEntry);
            assertThat(harness.cache.getIfPresent(bindingKey(beta))).isSameAs(betaEntry);
        } finally {
            releaseCompilation.countDown();
        }
    }

    @Test
    void equalButDistinctClassLoadersCompileIndependently() throws Exception {
        AtomicInteger compilations = new AtomicInteger();
        CountDownLatch compilationsStarted = new CountDownLatch(2);
        CountDownLatch releaseCompilations = new CountDownLatch(1);
        ProcessRuntimeFactory factory =
                (source, classLoader) -> {
            compilations.incrementAndGet();
            compilationsStarted.countDown();
            await(releaseCompilations);
            return TEST_RUNTIME;
        };

        try (TestHarness harness = TestHarness.create(factory, TEST_TIMEOUT, 2)) {
            ClassLoader parent = getClass().getClassLoader();
            ClassLoader first = new EqualClassLoader(parent);
            ClassLoader second = new EqualClassLoader(parent);

            ProcessRuntimeRequest request = inline("order.checkout", "<process/>");
            CompletableFuture<ProcessRuntimeEntry> firstFuture =
                    callAsync(() -> harness.service.loadExactSync(request, first));
            CompletableFuture<ProcessRuntimeEntry> secondFuture =
                    callAsync(() -> harness.service.loadExactSync(request, second));

            assertThat(compilationsStarted.await(1, TimeUnit.SECONDS)).isTrue();
            releaseCompilations.countDown();
            firstFuture.get(1, TimeUnit.SECONDS);
            secondFuture.get(1, TimeUnit.SECONDS);

            assertThat(compilations).hasValue(2);
        } finally {
            releaseCompilations.countDown();
        }
    }

    @Test
    void abandonedWarmUpSkipsUnstartedWorkAndDoesNotPublishLateResults() throws Exception {
        AtomicInteger compilations = new AtomicInteger();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ProcessRuntimeFactory factory =
                (source, classLoader) -> {
            compilations.incrementAndGet();
            started.countDown();
            await(release);
            return TEST_RUNTIME;
        };
        try (TestHarness harness = TestHarness.create(factory, Duration.ofSeconds(1), 1)) {
            ClassLoader loader = getClass().getClassLoader();
            ProcessRuntimeRequest first = inline("first", "<process/>");
            ProcessRuntimeRequest second = inline("second", "<process/>");
            var batch = callers.submit(() -> harness.service.loadExactBatch(loader, first, second));
            try {
                assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> batch.get(5, TimeUnit.SECONDS))
                    .cause()
                    .isInstanceOfSatisfying(CompileFlowException.class, failure -> assertThat(failure.getContext())
                        .containsEntry("cause", "TIMEOUT"));
            } finally {
                release.countDown();
            }
            // The single worker must finish draining the abandoned batch before this barrier.
            harness.executors
                .runtimeLoad()
                .submit(() -> {})
                .get(5, TimeUnit.SECONDS);
            assertThat(compilations).hasValue(1);
            assertThat(harness.cache.size()).isZero();
            harness.service.loadExactBatch(loader, first, second);
            assertThat(compilations).hasValue(3);
            assertThat(harness.cache.size()).isEqualTo(2);
        }
    }

    @Test
    void synchronousWaitTimeoutDoesNotCancelSharedCompilation() throws Exception {
        AtomicInteger compilations = new AtomicInteger();
        CountDownLatch releaseCompilation = new CountDownLatch(1);
        ProcessRuntimeFactory factory =
                (source, classLoader) -> {
            compilations.incrementAndGet();
            await(releaseCompilation);
            return TEST_RUNTIME;
        };

        try (TestHarness harness = TestHarness.create(factory, Duration.ofMillis(50), 1)) {
            ProcessRuntimeRequest request = inline("order.checkout", "<process/>");
            ClassLoader classLoader = getClass().getClassLoader();
            CountDownLatch registrations = observeLoadRegistrations(harness.service, 2);
            assertThatThrownBy(() -> harness.service.loadExactSync(request, classLoader))
                .isInstanceOfSatisfying(CompileFlowException.class, failure -> {
                    assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.CF_RUNTIME_001);
                    assertThat(failure.getContext())
                        .containsEntry("operation", "LOAD")
                        .containsEntry("cause", "TIMEOUT")
                        .containsEntry("processCode", request.getCode())
                        .containsEntry("timeoutMs", 50L);
                });

            CompletableFuture<ProcessRuntimeEntry> follower =
                    callAsync(() -> harness.service.loadExactSync(request, classLoader));
            assertThat(registrations.await(1, TimeUnit.SECONDS)).isTrue();
            releaseCompilation.countDown();

            ProcessRuntimeEntry compiled = follower.get(1, TimeUnit.SECONDS);
            assertThat(compilations).hasValue(1);
            assertThat(harness.cache.getIfPresent(compiled.getRuntimeIdentity())).isSameAs(compiled);
            assertThat(harness.cache.getIfPresent(bindingKey(request))).isNull();
        } finally {
            releaseCompilation.countDown();
        }
    }

    @Test
    void batchTimeoutDoesNotCancelSharedSingleFlightCompilation() throws Exception {
        AtomicInteger compilations = new AtomicInteger();
        CountDownLatch compilationStarted = new CountDownLatch(1);
        CountDownLatch releaseCompilation = new CountDownLatch(1);
        ProcessRuntimeFactory factory =
                (source, classLoader) -> {
            compilations.incrementAndGet();
            compilationStarted.countDown();
            awaitUninterruptibly(releaseCompilation);
            return TEST_RUNTIME;
        };
        ProcessRuntimeRequest request = source("default");
        AtomicReference<Throwable> batchFailure = new AtomicReference<>();

        try (TestHarness harness = TestHarness.create(factory, Duration.ofMillis(50), 1)) {
            CountDownLatch registrations = observeLoadRegistrations(harness.service, 2);
            Thread batchCaller = new Thread(() -> {
                try {
                    harness.service.loadBatch("batch-owner", getClass().getClassLoader(), request);
                } catch (Throwable failure) {
                    batchFailure.set(failure);
                }
            });
            batchCaller.start();
            assertThat(compilationStarted.await(1, TimeUnit.SECONDS)).isTrue();
            batchCaller.join(1_000L);

            CompletableFuture<ProcessRuntimeEntry> follower = callAsync(() -> {
                harness.service.loadBatch("follower-owner", getClass().getClassLoader(), request);
                return harness.cache.getIfPresent(bindingKey(request));
            });
            assertThat(registrations.await(1, TimeUnit.SECONDS)).isTrue();
            releaseCompilation.countDown();

            assertThat(batchCaller.isAlive()).isFalse();
            assertThat(batchFailure.get()).isInstanceOfSatisfying(CompileFlowException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.CF_RUNTIME_001);
                assertThat(failure.getContext())
                    .containsEntry("operation", "LOAD")
                    .containsEntry("cause", "TIMEOUT")
                    .containsEntry("timeoutMs", 50L)
                    .containsEntry("batchSize", 1)
                    .containsEntry("unfinished", 1L);
            });

            assertThat(follower.get(1, TimeUnit.SECONDS)).isNotNull();
            assertThat(compilations).hasValue(1);
        } finally {
            releaseCompilation.countDown();
        }
    }

    @Test
    void closeCancelsInflightWorkAndRejectsNewCalls() throws Exception {
        CountDownLatch compilationStarted = new CountDownLatch(1);
        CountDownLatch releaseCompilation = new CountDownLatch(1);
        ProcessRuntimeFactory factory =
                (source, classLoader) -> {
            compilationStarted.countDown();
            await(releaseCompilation);
            return TEST_RUNTIME;
        };

        try (TestHarness harness = TestHarness.create(factory, TEST_TIMEOUT, 1)) {
            ProcessRuntimeRequest request = inline("order.checkout", "<process/>");
            CompletableFuture<ProcessRuntimeEntry> future =
                    callAsync(() -> harness.service.loadExactSync(request, getClass().getClassLoader()));
            assertThat(compilationStarted.await(1, TimeUnit.SECONDS)).isTrue();

            harness.service.close();
            harness.service.close();

            assertThatThrownBy(() -> future.get(1, TimeUnit.SECONDS))
                .hasCauseInstanceOf(CompileFlowException.class)
                .hasRootCauseInstanceOf(CancellationException.class);
            assertThat(future).isCompletedExceptionally();
            assertThat(harness.cache.size()).isZero();
            assertThatThrownBy(() -> harness.service.loadExactSync(request, getClass().getClassLoader()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Runtime loader is closed");
        } finally {
            releaseCompilation.countDown();
        }
    }

    @Test
    void fatalErrorsAreNotConvertedIntoCompilationFailures() {
        AssertionError fatal = new AssertionError("fatal compiler failure");
        ProcessRuntimeFactory factory = (source, classLoader) -> {
            throw fatal;
        };

        try (TestHarness harness = TestHarness.create(factory, TEST_TIMEOUT, 1)) {
            assertThatThrownBy(() -> harness.service.loadExactSync(inline("order.checkout", "<process/>"),
                    getClass().getClassLoader()))
                .isSameAs(fatal);
        }
    }

    @Test
    void oneRequestAttemptsCompilationOnceAndLaterCallsMayTryAgain() {
        AtomicInteger compilations = new AtomicInteger();
        ProcessRuntimeFactory factory =
                (source, classLoader) -> {
            if (compilations.incrementAndGet() == 1) {
                throw new IllegalStateException("compiler environment unavailable");
            }
            return TEST_RUNTIME;
        };

        try (TestHarness harness = TestHarness.create(factory, TEST_TIMEOUT, 1)) {
            ProcessRuntimeRequest request = inline("order.checkout", "<process/>");
            ClassLoader classLoader = getClass().getClassLoader();

            assertThatThrownBy(() -> harness.service.loadExactSync(request, classLoader))
                .isInstanceOfSatisfying(CompileFlowException.class, failure -> {
                    assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.CF_COMPILE_001);
                    assertThat(failure.getContext()).containsEntry("processCode", "order.checkout").containsKey(
                            "digest");
                    assertThat(failure.getContext().get("durationMs"))
                        .isInstanceOfSatisfying(Long.class, durationMs -> assertThat(durationMs).isNotNegative());
                })
                .hasCauseInstanceOf(IllegalStateException.class);
            assertThat(compilations).hasValue(1);

            assertThat(harness.service.loadExactSync(request, classLoader)).isNotNull();
            assertThat(compilations).hasValue(2);
        }
    }

    @Test
    void diagnosticLoggingDoesNotTraverseApplicationFailureCauses() {
        RuntimeException failure = new RuntimeException("compiler environment unavailable") {
            @Override
            public synchronized Throwable getCause() {
                throw new AssertionError("diagnostic logging must not inspect application cause chains");
            }
        };
        ProcessRuntimeFactory factory = (source, classLoader) -> {
            throw failure;
        };

        try (TestHarness harness = TestHarness.create(factory, TEST_TIMEOUT, 1)) {
            assertThatThrownBy(() -> harness.service.loadExactSync(inline("order.checkout", "<process/>"),
                    getClass().getClassLoader()))
                .isInstanceOf(CompileFlowException.class)
                .hasCause(failure);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failedWorkerCreationReleasesSingleFlightBeforeWaitersRetry(boolean failWithError) throws Exception {
        Throwable submissionFailure = failWithError
                ? new AssertionError("worker creation failed")
                : new IllegalStateException("worker creation failed");
        CountDownLatch firstSubmissionEntered = new CountDownLatch(1);
        CountDownLatch failFirstSubmission = new CountDownLatch(1);
        AtomicInteger threadCreations = new AtomicInteger();
        AtomicInteger compilations = new AtomicInteger();
        ExecutorService executor =
                new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>(), task -> {
            if (threadCreations.incrementAndGet() == 1) {
                firstSubmissionEntered.countDown();
                await(failFirstSubmission);
                if (submissionFailure instanceof Error fatal) {
                    throw fatal;
                }
                throw (RuntimeException) submissionFailure;
            }
            return Executors.defaultThreadFactory().newThread(task);
        });
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(16);
        DefaultProcessRuntimeLoader loader = new DefaultProcessRuntimeLoader(cache,
                (definition, binding, classLoader) -> resolved(definition, binding),
                DefaultProcessRuntimeLoaderTest::compilation,
                (source, classLoader) -> {
                    compilations.incrementAndGet();
                    return TEST_RUNTIME;
                }, executor, TEST_TIMEOUT);
        ProcessRuntimeRequest request = inline("order.checkout", "<process/>");
        ClassLoader classLoader = getClass().getClassLoader();
        CountDownLatch registrations = observeLoadRegistrations(loader, 2);

        try {
            CompletableFuture<ProcessRuntimeEntry> owner = callAsync(() -> loader.loadExactSync(request, classLoader));
            assertThat(firstSubmissionEntered.await(1, TimeUnit.SECONDS)).isTrue();
            CompletableFuture<ProcessRuntimeEntry> waiter = callAsync(() -> loader.loadExactSync(request, classLoader));
            CompletableFuture<ProcessRuntimeEntry> retry =
                    waiter.handle((entry, failure) -> loader.loadExactSync(request, classLoader));
            assertThat(registrations.await(1, TimeUnit.SECONDS)).isTrue();
            failFirstSubmission.countDown();

            for (CompletableFuture<ProcessRuntimeEntry> failed : List.of(owner, waiter)) {
                assertThatThrownBy(failed::join).isInstanceOfSatisfying(CompletionException.class, failure -> {
                    if (failWithError) {
                        assertThat(failure.getCause()).isSameAs(submissionFailure);
                    } else {
                        assertThat(failure.getCause()).isInstanceOf(CompileFlowException.class).hasCause(
                                submissionFailure);
                    }
                });
            }
            ProcessRuntimeEntry installed = retry.get(2, TimeUnit.SECONDS);
            assertThat(installed).isNotNull();
            assertThat(cache.getIfPresent(installed.getRuntimeIdentity())).isSameAs(installed);
            assertThat(threadCreations).hasValue(2);
            assertThat(compilations).hasValue(1);
        } finally {
            failFirstSubmission.countDown();
            loader.close();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void rejectedOwnerIsEvictedBeforeFailedWaitersRetry() throws Exception {
        BlockingRejectOnceExecutor executor = new BlockingRejectOnceExecutor();
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(2048);
        DefaultProcessRuntimeLoader loader = new DefaultProcessRuntimeLoader(cache,
                (definition, binding, classLoader) -> resolved(definition, binding),
                DefaultProcessRuntimeLoaderTest::compilation, (source, classLoader) -> TEST_RUNTIME, executor,
                TEST_TIMEOUT);
        ProcessRuntimeRequest request = inline("order.checkout", "<process/>");
        ClassLoader classLoader = getClass().getClassLoader();
        CountDownLatch registrations = observeLoadRegistrations(loader, 2);

        try {
            CompletableFuture<ProcessRuntimeEntry> owner = callAsync(() -> loader.loadExactSync(request, classLoader));
            assertThat(executor.firstSubmissionEntered.await(1, TimeUnit.SECONDS)).isTrue();

            CompletableFuture<ProcessRuntimeEntry> waiter = callAsync(() -> loader.loadExactSync(request, classLoader));
            CompletableFuture<ProcessRuntimeEntry> retry =
                    waiter.handle((entry, failure) -> loader.loadExactSync(request, classLoader));
            assertThat(registrations.await(1, TimeUnit.SECONDS)).isTrue();
            executor.rejectFirstSubmission.countDown();

            assertThatThrownBy(owner::join).hasRootCauseInstanceOf(RejectedExecutionException.class);
            assertThatThrownBy(waiter::join).hasRootCauseInstanceOf(RejectedExecutionException.class);
            assertThat(retry.get(1, TimeUnit.SECONDS)).isNotNull();
            assertThat(executor.submissions).hasValue(2);
        } finally {
            executor.rejectFirstSubmission.countDown();
            loader.close();
            executor.shutdownNow();
        }
    }

    @Test
    void rejectsDifferentContentForAnInstalledVersion() {
        AtomicInteger compilations = new AtomicInteger();
        ProcessRuntimeFactory factory =
                (source, classLoader) -> {
            compilations.incrementAndGet();
            return TEST_RUNTIME;
        };
        ProcessRuntimeRequest first = versioned("default", "order.checkout", "7", "<process id='first'/>");
        ProcessRuntimeRequest second = versioned("default", "order.checkout", "7", "<process id='second'/>");

        try (TestHarness harness = TestHarness.create(factory, TEST_TIMEOUT, 1)) {
            harness.service.loadBatch("batch-owner", getClass().getClassLoader(), first);
            ProcessRuntimeEntry installed = harness.cache.getIfPresent(bindingKey(first));

            assertThatThrownBy(() -> harness.service.loadBatch("batch-owner", getClass().getClassLoader(), second))
                .isInstanceOf(CompileFlowException.ValidationException.class)
                .hasMessageContaining("already bound to a different runtime identity")
                .hasMessageContaining("version=7");
            assertThat(harness.cache.getIfPresent(bindingKey(first))).isSameAs(installed);
            harness.service.loadBatch("batch-owner", getClass().getClassLoader(), first);
            assertThat(harness.cache.getIfPresent(bindingKey(first))).isSameAs(installed);
        }

        assertThat(compilations).hasValue(1);
    }

    @Test
    void sharesOneCompiledRuntimeAcrossVersionsWithIdenticalInputs() {
        AtomicInteger compilations = new AtomicInteger();
        ProcessRuntimeFactory factory =
                (source, classLoader) -> {
            compilations.incrementAndGet();
            return TEST_RUNTIME;
        };
        ProcessRuntimeRequest versionOne = versioned("default", "order.checkout", "1", "<process/>");
        ProcessRuntimeRequest versionTwo = versioned("default", "order.checkout", "2", "<process/>");

        try (TestHarness harness = TestHarness.create(factory, TEST_TIMEOUT, 1)) {
            harness.service.loadBatch("batch-owner", getClass().getClassLoader(), versionOne, versionTwo);
            ProcessRuntimeEntry first = harness.cache.getIfPresent(bindingKey(versionOne));
            ProcessRuntimeEntry second = harness.cache.getIfPresent(bindingKey(versionTwo));

            assertThat(first).isNotNull();
            assertThat(second).isSameAs(first);
            assertThat(harness.cache.getIfPresent(bindingKey(versionOne))).isSameAs(first);
            assertThat(harness.cache.getIfPresent(bindingKey(versionTwo))).isSameAs(first);
        }

        assertThat(compilations).hasValue(1);
    }

    @Test
    void reusesExactRuntimeWhenDirectContentReturns() {
        AtomicInteger compilations = new AtomicInteger();
        ProcessRuntimeFactory factory =
                (source, classLoader) -> {
            compilations.incrementAndGet();
            return TEST_RUNTIME;
        };
        ProcessRuntimeRequest first = inline("order.checkout", "<process id='first'/>");
        ProcessRuntimeRequest second = inline("order.checkout", "<process id='second'/>");

        try (TestHarness harness = TestHarness.create(factory, TEST_TIMEOUT, 1)) {
            ProcessRuntimeEntry firstRuntime = harness.service.loadExactSync(first, getClass().getClassLoader());
            ProcessRuntimeEntry secondRuntime = harness.service.loadExactSync(second, getClass().getClassLoader());
            ProcessRuntimeEntry firstAgain = harness.service.loadExactSync(first, getClass().getClassLoader());

            assertThat(secondRuntime).isNotSameAs(firstRuntime);
            assertThat(firstAgain).isSameAs(firstRuntime);
            assertThat(harness.cache.getIfPresent(bindingKey(first))).isNull();
        }

        assertThat(compilations).hasValue(2);
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void exactBatchDoesNotQueueOneTaskPerDefinition(int concurrency) throws Exception {
        CountDownLatch active = new CountDownLatch(concurrency);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger compilations = new AtomicInteger();
        ProcessRuntimeFactory factory =
                (compiled, loader) -> {
            compilations.incrementAndGet();
            active.countDown();
            await(release);
            return TEST_RUNTIME;
        };
        try (TestHarness harness = TestHarness.create(DefaultProcessRuntimeLoaderTest::compilation, factory,
                Duration.ofSeconds(10), concurrency, 0)) {
            ProcessRuntimeRequest first = inline("first", "<process/>");
            ProcessRuntimeRequest second = inline("second", "<process/>");
            ProcessRuntimeRequest third = inline("third", "<process/>");
            ClassLoader loader = getClass().getClassLoader();
            var batch = callers.submit(() -> harness.service.loadExactBatch(loader, first, second, first, third));
            try {
                assertThat(active.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(compilations).hasValue(concurrency);
            } finally {
                release.countDown();
            }
            batch.get(5, TimeUnit.SECONDS);
            assertThat(harness.executors.runtimeLoadMetrics().rejectedCount()).isZero();
            assertThat(harness.cache.size()).isEqualTo(3);
            assertThat(compilations).hasValue(3);
        }
    }

    @Test
    void saturatedRuntimeExecutorReportsCapacityInsteadOfInvalidSource() {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (TestHarness harness = TestHarness.create(DefaultProcessRuntimeLoaderTest::compilation,
                (compiled, loader) -> TEST_RUNTIME, TEST_TIMEOUT, 1, 0)) {
            harness.executors.runtimeLoad().execute(() -> {
                started.countDown();
                await(release);
            });
            try {
                await(started);
                ClassLoader loader = getClass().getClassLoader();
                ProcessRuntimeRequest first = inline("first", "<process/>");
                ProcessRuntimeRequest second = inline("second", "<process/>");
                assertThatThrownBy(() -> harness.service.loadExactBatch(loader, first, second))
                    .isInstanceOfSatisfying(CompileFlowException.class, failure -> assertThat(failure.getErrorCode())
                        .isEqualTo(ErrorCode.CF_EXEC_005));
                assertThatThrownBy(() -> harness.service.loadExactSync(first, loader))
                    .isInstanceOfSatisfying(CompileFlowException.class, failure -> assertThat(failure.getErrorCode())
                        .isEqualTo(ErrorCode.CF_EXEC_005));
                assertThat(harness.cache.size()).isZero();
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void rejectedWarmUpDoesNotWaitForOrCancelJoinedCompilation() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ProcessRuntimeFactory factory =
                (compiled, loader) -> {
            started.countDown();
            await(release);
            return TEST_RUNTIME;
        };
        try (TestHarness harness =
                TestHarness.create(DefaultProcessRuntimeLoaderTest::compilation, factory, Duration.ofSeconds(30), 1, 0)) {
            ClassLoader loader = getClass().getClassLoader();
            ProcessRuntimeRequest shared = inline("shared", "<process/>");
            ProcessRuntimeRequest rejected = inline("rejected", "<process/>");
            var original = callers.submit(() -> harness.service.loadExactSync(shared, loader));
            try {
                assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                var batch = callers.submit(() -> harness.service.loadExactBatch(loader, shared, rejected));
                assertThatThrownBy(() -> batch.get(5, TimeUnit.SECONDS))
                    .cause()
                    .isInstanceOfSatisfying(CompileFlowException.class, failure -> {
                        assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.CF_EXEC_005);
                        assertThat(failure).hasMessageContaining("[rejected]");
                        assertThat(failure.getSuppressed()).singleElement().isInstanceOf(
                                RejectedExecutionException.class);
                    });
                assertThat(original.isDone()).isFalse();
            } finally {
                release.countDown();
            }
            ProcessRuntimeEntry compiled = original.get(5, TimeUnit.SECONDS);
            assertThat(harness.cache.getIfPresent(compiled.getRuntimeIdentity())).isSameAs(compiled);
            assertThat(harness.cache.size()).isOne();
        }
    }

    @Test
    void exactBatchWarmsRuntimesWithoutCreatingBindings() {
        ProcessRuntimeRequest first = inline("order.checkout", "<process id='first'/>");
        ProcessRuntimeRequest second = inline("invoice.create", "<process id='second'/>");

        try (TestHarness harness = TestHarness.create((source, classLoader) -> TEST_RUNTIME, TEST_TIMEOUT, 2)) {
            harness.service.loadExactBatch(getClass().getClassLoader(), first, second);

            assertThat(harness.cache.getIfPresent(bindingKey(first))).isNull();
            assertThat(harness.cache.getIfPresent(bindingKey(second))).isNull();
            assertThat(harness.cache.size()).isEqualTo(2);
        }
    }

    @Test
    void failedBatchDoesNotExposeSuccessfullyCompiledItems() {
        ProcessRuntimeFactory factory =
                (source, classLoader) -> {
            if ("invoice.create".equals(source.semanticPlan().getProcessCode())) {
                throw new IllegalStateException("invalid invoice process");
            }
            return TEST_RUNTIME;
        };
        ProcessRuntimeRequest successful = versioned("default", "order.checkout", "1", "<process/>");
        ProcessRuntimeRequest failing = versioned("default", "invoice.create", "1", "<process/>");

        try (TestHarness harness = TestHarness.create(factory, TEST_TIMEOUT, 2)) {
            assertThatThrownBy(() -> harness.service.loadBatch("batch-owner", getClass().getClassLoader(), successful,
                    failing))
                .isInstanceOf(CompileFlowException.class)
                .hasMessageContaining("invoice.create");

            assertThat(harness.cache.getIfPresent(bindingKey(successful))).isNull();
            assertThat(harness.cache.getIfPresent(bindingKey(failing))).isNull();
            assertThat(harness.cache.size()).isZero();
        }
    }

    @Test
    void successfulBatchInstallsAndRetainsEveryItem() {
        ProcessRuntimeRequest first = versioned("default", "order.checkout", "1", "<process/>");
        ProcessRuntimeRequest second = versioned("default", "invoice.create", "1", "<process/>");

        try (TestHarness harness = TestHarness.create((source, classLoader) -> TEST_RUNTIME, TEST_TIMEOUT, 2)) {
            harness.service.loadBatch("batch-owner", getClass().getClassLoader(), first, second);

            assertThat(harness.cache.getIfPresent(bindingKey(first))).isNotNull();
            assertThat(harness.cache.getIfPresent(bindingKey(second))).isNotNull();
            assertThat(harness.cache.release(bindingKey(first), "batch-owner")).isEqualTo(ReleaseResult.INVALIDATED);
            assertThat(harness.cache.release(bindingKey(second), "batch-owner")).isEqualTo(ReleaseResult.INVALIDATED);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void batchCommitsAgainstTheCurrentBindingAfterAnotherOwnerReleasesIt(boolean conflictingBinding) throws Exception {
        ProcessRuntimeRequest first = versioned("default", "order.checkout", "1", "<process/>");
        ProcessRuntimeRequest second = versioned("default", "invoice.create", "1", "<process/>");
        CountDownLatch compiling = new CountDownLatch(1);
        CountDownLatch finishCompilation = new CountDownLatch(1);
        ProcessRuntimeFactory factory =
                (source, classLoader) -> {
            if ("invoice.create".equals(source.semanticPlan().getProcessCode())) {
                compiling.countDown();
                await(finishCompilation);
            }
            return TEST_RUNTIME;
        };

        try (TestHarness harness = TestHarness.create(factory, Duration.ofSeconds(10), 2)) {
            ClassLoader classLoader = getClass().getClassLoader();
            harness.service.loadBatch("original-owner", classLoader, first);
            ProcessRuntimeEntry original = harness.cache.getIfPresent(bindingKey(first));
            ProcessRuntimeRequest competing = versioned("default", "order.checkout", "1", "<process id='different'/>");

            var batch = callers.submit(() -> harness.service.loadBatch("batch-owner", classLoader, first, second));
            try {
                assertThat(compiling.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(harness.cache.release(bindingKey(first), "original-owner")).isEqualTo(
                        ReleaseResult.INVALIDATED);
                assertThat(harness.cache.getIfPresent(bindingKey(first))).isNull();
                if (conflictingBinding) {
                    harness.service.loadBatch("competing-owner", classLoader, competing);
                }
            } finally {
                finishCompilation.countDown();
            }
            if (conflictingBinding) {
                assertThatThrownBy(() -> batch.get(5, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(CompileFlowException.ValidationException.class);
                assertThat(harness.cache.getIfPresent(bindingKey(first))).isNotSameAs(original).isNotNull();
                assertThat(harness.cache.getIfPresent(bindingKey(second))).isNull();
                assertThat(harness.cache.release(bindingKey(first), "batch-owner")).isEqualTo(
                        ReleaseResult.NOT_RETAINED);
                assertThat(harness.cache.release(bindingKey(first), "competing-owner")).isEqualTo(
                        ReleaseResult.INVALIDATED);
                return;
            }
            batch.get(5, TimeUnit.SECONDS);

            assertThat(harness.cache.getIfPresent(bindingKey(first))).isSameAs(original);
            assertThat(harness.cache.getIfPresent(bindingKey(second))).isNotNull();
            assertThat(harness.cache.release(bindingKey(first), "batch-owner")).isEqualTo(ReleaseResult.INVALIDATED);
            assertThat(harness.cache.release(bindingKey(second), "batch-owner")).isEqualTo(ReleaseResult.INVALIDATED);
        }
    }

    @Test
    void duplicateBatchBindingIsRejectedBeforeCompilationStarts() {
        AtomicInteger compilations = new AtomicInteger();
        ProcessRuntimeRequest request = versioned("default", "order.checkout", "1", "<process/>");

        try (TestHarness harness = TestHarness.create((source, classLoader) -> {
            compilations.incrementAndGet();
            return TEST_RUNTIME;
        }, TEST_TIMEOUT, 2)) {
            assertThatThrownBy(() -> harness.service.loadBatch("batch-owner", getClass().getClassLoader(), request,
                    request))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("duplicate process binding");
            assertThat(compilations).hasValue(0);
        }
    }

    private static final class TestHarness implements AutoCloseable {
        private final DefaultProcessRuntimeCache cache;
        private final ProcessEngineExecutors executors;
        private final DefaultProcessRuntimeLoader service;

        private TestHarness(DefaultProcessRuntimeCache cache, ProcessEngineExecutors executors,
                DefaultProcessRuntimeLoader service) {
            this.cache = cache;
            this.executors = executors;
            this.service = service;
        }

        private static TestHarness create(ProcessRuntimeFactory runtimeFactory, Duration timeout,
                int runtimeLoadMaxConcurrency) {
            return create(DefaultProcessRuntimeLoaderTest::compilation, runtimeFactory, timeout,
                    runtimeLoadMaxConcurrency);
        }

        private static TestHarness create(Function<ProcessDefinitionSnapshot, ProcessSemanticCompilation> frontend,
                ProcessRuntimeFactory runtimeFactory, Duration timeout, int runtimeLoadMaxConcurrency) {
            return create(frontend, runtimeFactory, timeout, runtimeLoadMaxConcurrency, 4);
        }

        private static TestHarness create(Function<ProcessDefinitionSnapshot, ProcessSemanticCompilation> frontend,
                ProcessRuntimeFactory runtimeFactory, Duration timeout, int runtimeLoadMaxConcurrency, int maxPending) {
            DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(2048);
            ProcessEngineExecutors executors = ProcessEngineExecutors.create("compilation-service-test",
                    ProcessExecutorConfig
                        .builder()
                        .runtimeLoadMaxConcurrency(runtimeLoadMaxConcurrency)
                        .runtimeLoadMaxPending(maxPending)
                        .actionTimeoutMaxConcurrency(1)
                        .build());
            DefaultProcessRuntimeLoader service = new DefaultProcessRuntimeLoader(cache,
                    (definition, binding, classLoader) -> resolved(definition, binding), frontend, runtimeFactory,
                    executors.runtimeLoad(), timeout);
            return new TestHarness(cache, executors, service);
        }

        @Override
        public void close() {
            service.close();
            executors.close();
        }
    }

    private static final class EqualClassLoader extends ClassLoader {
        private EqualClassLoader(ClassLoader parent) {
            super(parent);
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof EqualClassLoader;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    private static final class BlockingRejectOnceExecutor extends AbstractExecutorService {
        private final CountDownLatch firstSubmissionEntered = new CountDownLatch(1);
        private final CountDownLatch rejectFirstSubmission = new CountDownLatch(1);
        private final AtomicInteger submissions = new AtomicInteger();
        private final AtomicBoolean shutdown = new AtomicBoolean();

        @Override
        public void execute(Runnable command) {
            if (shutdown.get()) {
                throw new RejectedExecutionException("executor is shut down");
            }
            if (submissions.incrementAndGet() == 1) {
                firstSubmissionEntered.countDown();
                await(rejectFirstSubmission);
                throw new RejectedExecutionException("first submission rejected");
            }
            command.run();
        }

        @Override
        public void shutdown() {
            shutdown.set(true);
            rejectFirstSubmission.countDown();
        }

        @Override
        public List<Runnable> shutdownNow() {
            shutdown();
            return List.of();
        }

        @Override
        public boolean isShutdown() {
            return shutdown.get();
        }

        @Override
        public boolean isTerminated() {
            return shutdown.get();
        }

        @Override
        public boolean awaitTermination(long timeout, TimeUnit unit) {
            return shutdown.get();
        }
    }
}
