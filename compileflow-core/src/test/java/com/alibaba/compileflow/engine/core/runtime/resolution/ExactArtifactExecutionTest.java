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
package com.alibaba.compileflow.engine.core.runtime.resolution;

import com.alibaba.compileflow.engine.ProcessModelType;
import static com.alibaba.compileflow.engine.core.runtime.RuntimeTestFixtures.inline;
import static com.alibaba.compileflow.engine.core.runtime.RuntimeTestFixtures.runtimeIdentity;
import static com.alibaba.compileflow.engine.core.runtime.RuntimeTestFixtures.bindingKey;
import static com.alibaba.compileflow.engine.core.runtime.RuntimeTestFixtures.versioned;
import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.runtime.NoOpProcessRuntime;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntime;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeEntry;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeRequest;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeIdentity;
import com.alibaba.compileflow.engine.core.runtime.cache.DefaultProcessRuntimeCache;
import com.alibaba.compileflow.engine.core.runtime.cache.ProcessRuntimeCache.Installation;
import com.alibaba.compileflow.engine.core.runtime.loading.ProcessRuntimeLoader;
import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompiler.ProcessSemanticCompilation;
import com.alibaba.compileflow.engine.core.source.ProcessDefinitionSnapshot;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.ArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Verifies that explicit definitions reach exact resolution and published references
 * reuse their installed runtime.
 *
 * @author yusu
 */
class ExactArtifactExecutionTest {
    private static final ProcessRuntime TEST_RUNTIME = NoOpProcessRuntime.INSTANCE;
    private DefaultProcessRuntimeCache cache;
    private CountingProcessRuntimeLoader runtimeLoader;
    private LocalRoutingState localRoutingState;

    @BeforeEach
    void setUp() {
        cache = new DefaultProcessRuntimeCache(16);
        runtimeLoader = new CountingProcessRuntimeLoader();
        localRoutingState = new LocalRoutingState();
    }

    /**
     * An exact version reference with a cache hit must return the loaded runtime
     * directly without triggering compilation.
     */
    @Test
    void exactVersionHotPathMustReturnCachedRuntime() {
        ClassLoader cl = getClass().getClassLoader();
        ProcessRuntimeRequest cachedRequest = versioned("default", "order.process", "v1", "<flow/>");
        cache.installAndRetainBatch(List.of(
                        new Installation(bindingKey(cachedRequest),
                                new ProcessRuntimeEntry(TEST_RUNTIME, runtimeIdentity(cachedRequest, cl)))),
                "test-owner");
        localRoutingState.getInstalledVersionState().markInstalled("default", "order.process", "v1");

        ProcessRuntimeResolver resolver = new ProcessRuntimeResolver(cache, runtimeLoader, localRoutingState);

        ProcessRuntimeRequest requested =
                ProcessRuntimeRequest.from(ProcessRef.version("default", "order.process", "v1"));
        ProcessRuntime result = resolver.resolve(cl, requested).entry().getRuntime();
        // Must return the cached runtime, no compilation triggered
        assertThat(result).isSameAs(TEST_RUNTIME);
        assertThat(runtimeLoader.exactSyncCount).hasValue(0);
    }

    /**
     * Explicit definitions must cross the runtime loader so external sources are resolved before cache matching.
     * The runtime loader is responsible for returning an exact hit.
     */
    @Test
    void explicitDefinitionMustCrossExactResolutionBoundary() {
        ClassLoader cl = getClass().getClassLoader();
        String content = "<flow id=\"same\"/>";
        // Seed cache with a runtime whose identity matches what will be requested.
        ProcessRuntimeRequest cachedRequest = inline("order.process", content);
        cache.cacheExact(new ProcessRuntimeEntry(TEST_RUNTIME, runtimeIdentity(cachedRequest, cl)));

        ProcessRuntimeResolver resolver = new ProcessRuntimeResolver(cache, runtimeLoader, localRoutingState);

        ProcessRuntimeRequest requested = inline("order.process", content);
        ProcessRuntime result = resolver.resolve(cl, requested).entry().getRuntime();
        // The resolver does not compare unresolved external sources against local runtime keys.
        assertThat(result).isSameAs(TEST_RUNTIME);
        assertThat(runtimeLoader.exactSyncCount.get()).isEqualTo(1);
    }

    @Test
    void locatorCacheHitMustResolveContentBeforeReturningRuntime() {
        ClassLoader cl = getClass().getClassLoader();
        ProcessRuntimeRequest locatorRequest = ProcessRuntimeRequest.from(ProcessDefinition.classpath(ProcessModelType.TBBPM,
                "order.process", "flows/order.bpm"));
        cache.cacheExact(
                new ProcessRuntimeEntry(TEST_RUNTIME, runtimeIdentity(inline("order.process", "<cached/>"), cl)));
        ProcessRuntimeResolver resolver = new ProcessRuntimeResolver(cache, runtimeLoader, localRoutingState);

        resolver.resolve(cl, locatorRequest);

        assertThat(runtimeLoader.exactSyncCount).hasValue(1);
    }

    @Test
    void concurrentExplicitDefinitionsAllReachTheRuntimeLoader() throws Exception {
        ClassLoader cl = getClass().getClassLoader();
        String content = "<flow id=\"concurrent\"/>";
        // Every explicit definition must cross exact source resolution.
        ProcessRuntimeResolver resolver = new ProcessRuntimeResolver(cache, runtimeLoader, localRoutingState);

        int threads = 8;
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch enteredCompile = new CountDownLatch(threads);
        runtimeLoader.blockUntilAllEnter(enteredCompile, release);

        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> tasks = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                tasks.add(pool.submit(() -> {
                    ProcessRuntimeRequest requested = inline("order.process", content);
                    assertThat(resolver.resolve(cl, requested).entry().getRuntime()).isSameAs(TEST_RUNTIME);
                }));
            }
            assertThat(enteredCompile.await(2, TimeUnit.SECONDS)).isTrue();
            release.countDown();
            for (Future<?> task : tasks) {
                task.get(5, TimeUnit.SECONDS);
            }
            assertThat(runtimeLoader.exactSyncCount).hasValue(threads);
        } finally {
            release.countDown();
            pool.shutdownNow();
            assertThat(pool.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    /**
     * Counts exact loads and blocks callers to verify concurrent resolution boundaries.
     */
    private static final class CountingProcessRuntimeLoader implements ProcessRuntimeLoader {
        private static final ProcessRuntimeIdentity.PipelineIdentity PIPELINE_IDENTITY =
                ProcessRuntimeIdentity.newPipelineIdentity();
        final AtomicInteger exactSyncCount = new AtomicInteger();
        private volatile CountDownLatch enteredCompileLatch;
        private volatile CountDownLatch releaseLatch;

        private static ProcessRuntimeEntry entry(ProcessDefinitionSnapshot definition, ClassLoader classLoader) {
            return new ProcessRuntimeEntry(TEST_RUNTIME, runtimeIdentity(definition, PIPELINE_IDENTITY, classLoader));
        }

        @Override
        public ProcessRuntimeEntry loadExactSync(ProcessRuntimeRequest request, ClassLoader cl) {
            exactSyncCount.incrementAndGet();
            return compile(request, cl);
        }

        private ProcessRuntimeEntry compile(ProcessRuntimeRequest request, ClassLoader cl) {
            CountDownLatch entered = this.enteredCompileLatch;
            if (entered != null) {
                entered.countDown();
            }
            CountDownLatch latch = this.releaseLatch;
            if (latch != null) {
                try {
                    assertThat(latch.await(5, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("Runtime load interrupted", failure);
                }
            }
            return entry(resolveDefinition(request, cl), cl);
        }

        @Override
        public ProcessDefinitionSnapshot resolveDefinition(ProcessRuntimeRequest request, ClassLoader cl) {
            String source = null;
            ProcessDefinition definition = request.getDefinition();
            if (definition instanceof ProcessDefinition.Inline inline) {
                source = inline.content();
            } else if (definition instanceof ProcessDefinition.Classpath classpath) {
                source = classpath.resourcePath();
            }
            if (source == null) {
                source = "<flow/>";
            }
            return ProcessDefinitionSnapshot.of(ProcessModelType.TBBPM, request.getNamespace(), request.getCode(),
                    request.getVersion(), source.getBytes(StandardCharsets.UTF_8), "test");
        }

        @Override
        public ProcessRuntimeEntry prepareForPreflight(ProcessDefinitionSnapshot definition, ClassLoader cl,
                ProcessSemanticCompilation preparedCompilation) {
            return entry(definition, cl);
        }

        @Override
        public void loadBatch(String ownerId, ClassLoader cl, ProcessRuntimeRequest... requests) {}

        @Override
        public void loadExactBatch(ClassLoader cl, ProcessRuntimeRequest... requests) {}

        @Override
        public void close() {}

        void blockUntilAllEnter(CountDownLatch entered, CountDownLatch release) {
            this.enteredCompileLatch = entered;
            this.releaseLatch = release;
        }
    }
}
