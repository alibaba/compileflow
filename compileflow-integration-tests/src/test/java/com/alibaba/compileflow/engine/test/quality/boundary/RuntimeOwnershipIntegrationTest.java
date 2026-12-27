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
package com.alibaba.compileflow.engine.test.quality.boundary;

import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.DefaultProcessEngine;
import com.alibaba.compileflow.engine.core.runtime.cache.ProcessRuntimeCache;
import com.alibaba.compileflow.engine.core.runtime.cache.RuntimeCacheKeys;
import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallGraphPreparer;
import com.alibaba.compileflow.engine.core.runtime.ownership.ProcessRuntimeOwnership;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import com.alibaba.compileflow.engine.ProcessModelType;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.core.assembly.EngineAssembly;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.runtime.routing.LocalRoutingReconciler;
import com.alibaba.compileflow.deploy.runtime.version.ProcessArtifactRuntimeLoader;
import com.alibaba.compileflow.deploy.runtime.artifact.ProcessArtifactResolver;
import com.alibaba.compileflow.deploy.runtime.version.VersionRuntimeManager;
import com.alibaba.compileflow.deploy.runtime.routing.DesiredRoutingState;
import com.alibaba.compileflow.engine.test.support.helpers.ProcessEngineTestFactory;
import java.time.Duration;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class RuntimeOwnershipIntegrationTest {
    private static final String CODE = "test.runtime-ownership";
    private static final String FLOW =
            """
        <?xml version="1.0" encoding="UTF-8" ?>
        <bpm code="test.runtime-ownership" name="Runtime Ownership">
            <start id="start" name="Start" g="50,50,32,32">
                <transition to="end"/>
            </start>
            <end id="end" name="End" g="140,50,32,32"/>
        </bpm>
        """;

    private static DesiredRoutingState aliasState(String stableVersion, boolean deleted, long revision) {
        return DesiredRoutingState
            .builder()
            .namespace("default")
            .code(CODE)
            .alias("production")
            .stableVersion(stableVersion)
            .deleted(deleted)
            .actor("test")
            .updatedAt(revision)
            .revision(revision)
            .build();
    }

    @Test
    void unloadValidatesEveryReferenceBeforeReleasingOwnership() {
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().build();
        LocalRoutingState localRoutingState = new LocalRoutingState();
        ProcessRef.Version ref = ProcessRef.version("default", CODE, "v1");
        ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE, FLOW);

        try (ProcessEngine engine = EngineAssembly.create(config, EngineAssembly.assemble(config, localRoutingState))) {
            engine.runtime().load(ref, definition);

            assertThatThrownBy(() -> engine.runtime().unload(ref, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("refs[1]");

            assertThat(localRoutingState.getInstalledVersionState().contains("default", CODE, "v1")).isTrue();
            assertThat(engine.execute(ref, Map.of()).isSuccess()).isTrue();
        }
    }

    @Test
    void unloadRejectsNullArrayAndKeepsEmptyBatchesWithinTheEngineLifecycle() {
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().build();
        LocalRoutingState localRoutingState = new LocalRoutingState();
        ProcessRef.Version ref = ProcessRef.version("default", CODE, "v1");
        ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE, FLOW);
        ProcessEngine engine = EngineAssembly.create(config, EngineAssembly.assemble(config, localRoutingState));

        try (engine) {
            engine.runtime().load(ref, definition);

            assertThatThrownBy(() -> engine.runtime().unload((ProcessRef.Version[]) null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("refs");
            engine.runtime().unload();

            assertThat(localRoutingState.getInstalledVersionState().contains("default", CODE, "v1")).isTrue();
            assertThat(engine.execute(ref, Map.of()).isSuccess()).isTrue();
        }

        assertThatThrownBy(() -> engine.runtime().unload()).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void everyOwnerMustMatchTheExactImmutableDefinition(ProcessRuntimeMode mode) {
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().runtimeMode(mode).build();
        LocalRoutingState routing = new LocalRoutingState();
        ProcessRef.Version ref = ProcessRef.version("default", CODE, "v1");
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE, FLOW);
        ProcessDefinition different = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE,
                FLOW.replace("Runtime Ownership", "Conflicting Definition"));

        try (ProcessEngine engine = EngineAssembly.create(config, EngineAssembly.assemble(config, routing))) {
            ProcessRuntimeOwnership ownership = ProcessRuntimeOwnership.require(engine);
            ownership.loadOwned("owner-a", ref, definition);
            ProcessCallGraphPreparer preparer = ProcessCallGraphPreparer.require(engine);
            var graph = preparer.prepareExact(ref);

            assertThatThrownBy(() -> ownership.loadOwned("owner-b", ref, different))
                .isInstanceOf(com.alibaba.compileflow.engine.CompileFlowException.ValidationException.class)
                .hasMessageContaining("different runtime identity");
            assertThat(ownership.releaseOwned("owner-b", ref)).isEqualTo(
                    ProcessRuntimeOwnership.ReleaseOutcome.NOT_OWNED);

            ownership.loadOwned("owner-b", ref, definition);
            assertThat(ownership.releaseOwned("owner-a", ref)).isEqualTo(
                    ProcessRuntimeOwnership.ReleaseOutcome.RETAINED);
            assertThat(preparer.prepareExact(ref)).isSameAs(graph);
            assertThat(ownership.releaseOwned("owner-b", ref)).isEqualTo(ProcessRuntimeOwnership.ReleaseOutcome.REMOVED);
            ownership.loadOwned("owner-c", ref, definition);
            assertThat(preparer.prepareExact(ref)).isNotSameAs(graph);
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void successfulCloseMakesEveryOwnerReleaseIdempotent(ProcessRuntimeMode mode) throws Exception {
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().runtimeMode(mode).build();
        LocalRoutingState routing = new LocalRoutingState();
        ProcessRef.Version ref = ProcessRef.version("default", CODE, "v1");
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE, FLOW);

        ProcessEngine engine = EngineAssembly.create(config, EngineAssembly.assemble(config, routing));
        try {
            ProcessRuntimeOwnership ownership = ProcessRuntimeOwnership.require(engine);
            ownership.loadOwned("owner-a", ref, definition);
            ownership.loadOwned("owner-b", ref, definition);
            ProcessRuntimeCache cache = observeCache(engine, (method, arguments, result) -> {});

            engine.close();

            assertThat(cache.size()).isZero();
            assertThat(cache.getIfPresent(RuntimeCacheKeys.forProcess("default", CODE, "v1"))).isNull();
            for (String owner : new String[] {"owner-a", "owner-b", "unknown-owner", "owner-a", "owner-b"}) {
                assertThat(ownership.releaseOwned(owner, ref)).isEqualTo(
                        ProcessRuntimeOwnership.ReleaseOutcome.NOT_OWNED);
            }
            assertThatThrownBy(() -> ownership.releaseOwned("owner-a", null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("ref");
            for (String owner : new String[] {null, "", " ", " owner-a"}) {
                assertThatThrownBy(() -> ownership.releaseOwned(owner, ref)).isInstanceOf(
                        IllegalArgumentException.class);
            }
            assertThatThrownBy(() -> ownership.loadOwned("owner-a", ref, definition)).isInstanceOf(
                    IllegalStateException.class);
            assertThatThrownBy(() -> engine.execute(ref, Map.of())).isInstanceOf(IllegalStateException.class);
        } finally {
            engine.close();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void timedOutCloseRejectsOwnerReleaseUntilCleanupSucceeds(ProcessRuntimeMode mode) throws Exception {
        ProcessEngineConfig config =
                ProcessEngineTestFactory.builder().runtimeMode(mode).shutdownTimeout(Duration.ofMillis(150)).build();
        LocalRoutingState routing = new LocalRoutingState();
        ProcessRef.Version ref = ProcessRef.version("default", CODE, "v1");
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE, FLOW);
        CountDownLatch cacheInvalidated = new CountDownLatch(1);
        CountDownLatch finishInvalidation = new CountDownLatch(1);

        ProcessEngine engine = EngineAssembly.create(config, EngineAssembly.assemble(config, routing));
        try {
            ProcessRuntimeOwnership ownership = ProcessRuntimeOwnership.require(engine);
            ownership.loadOwned("owner", ref, definition);
            ProcessRuntimeCache cache = observeCache(engine, (method, arguments, result) -> {
                if (method.equals("invalidateAll")) {
                    cacheInvalidated.countDown();
                    assertThat(finishInvalidation.await(10, TimeUnit.SECONDS)).isTrue();
                }
            });
            try {
                assertThatThrownBy(engine::close).isInstanceOf(IllegalStateException.class).hasCauseInstanceOf(
                        TimeoutException.class);
                assertThat(cacheInvalidated.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(cache.size()).isZero();
                assertThatThrownBy(() -> ownership.releaseOwned("owner", ref)).isInstanceOf(IllegalStateException.class);
            } finally {
                finishInvalidation.countDown();
            }

            engine.close();
            assertThat(ownership.releaseOwned("owner", ref)).isEqualTo(ProcessRuntimeOwnership.ReleaseOutcome.NOT_OWNED);
        } finally {
            finishInvalidation.countDown();
            engine.close();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void failedCleanupNeverReportsAnOwnerAsSuccessfullyReleased(ProcessRuntimeMode mode) throws Exception {
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().runtimeMode(mode).build();
        LocalRoutingState routing = new LocalRoutingState();
        ProcessRef.Version ref = ProcessRef.version("default", CODE, "v1");
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE, FLOW);
        IllegalStateException cleanupFailure = new IllegalStateException("Test runtime cache cleanup failure");
        ProcessEngine engine = EngineAssembly.create(config, EngineAssembly.assemble(config, routing));
        ProcessRuntimeOwnership ownership = ProcessRuntimeOwnership.require(engine);
        ProcessRuntimeCache cache = observeCache(engine, (method, arguments, result) -> {
            if (method.equals("invalidateAll")) {
                throw cleanupFailure;
            }
        });
        try {
            ownership.loadOwned("owner", ref, definition);

            assertThatThrownBy(engine::close)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("ProcessEngine shutdown failed")
                .rootCause()
                .isSameAs(cleanupFailure);
            assertThat(cache.size()).isZero();
            assertThatThrownBy(() -> ownership.releaseOwned("owner", ref)).isInstanceOf(IllegalStateException.class);
        } finally {
            assertThatThrownBy(engine::close)
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("ProcessEngine shutdown failed")
                .rootCause()
                .isSameAs(cleanupFailure);
        }
    }

    @Test
    void oldOwnerReleaseCannotWithdrawReadinessFromANewPublicLoad() throws Exception {
        ProcessEngineConfig config =
                ProcessEngineTestFactory.builder().runtimeMode(ProcessRuntimeMode.INTERPRETED).build();
        LocalRoutingState routing = new LocalRoutingState();
        ProcessRef.Version ref = ProcessRef.version("default", CODE, "v1");
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE, FLOW);
        CountDownLatch cacheReleased = new CountDownLatch(1);
        CountDownLatch finishRelease = new CountDownLatch(1);
        CountDownLatch newBindingObserved = new CountDownLatch(1);

        try (ProcessEngine engine = EngineAssembly.create(config, EngineAssembly.assemble(config, routing))) {
            ProcessRuntimeOwnership ownership = ProcessRuntimeOwnership.require(engine);
            ownership.loadOwned("old-owner", ref, definition);
            routing.getInstalledVersionState().markInstalled("default", CODE, "v1");
            FutureTask<ProcessRuntimeOwnership.ReleaseOutcome> release =
                    new FutureTask<>(() -> ownership.releaseOwned("old-owner", ref));
            FutureTask<Void> load = new FutureTask<>(() -> {
                engine.runtime().load(ref, definition);
                return null;
            });
            Thread releasing = new Thread(release, "old-owner-release");
            Thread loading = new Thread(load, "new-public-load");
            ProcessRuntimeCache cache = observeCache(engine, (method, arguments, result) -> {
                if (method.equals("release") && "old-owner".equals(arguments[1])) {
                    assertThat(result).isEqualTo(ProcessRuntimeCache.ReleaseResult.INVALIDATED);
                    cacheReleased.countDown();
                    assertThat(finishRelease.await(10, TimeUnit.SECONDS)).isTrue();
                }
                if (method.equals("getIfPresent") && Thread.currentThread() == loading && result != null) {
                    newBindingObserved.countDown();
                }
            });
            releasing.start();
            try {
                assertThat(cacheReleased.await(10, TimeUnit.SECONDS)).isTrue();
                loading.start();
                assertThat(newBindingObserved.await(10, TimeUnit.SECONDS)).isTrue();
                awaitBlockedOrCompleted(loading, load);

                finishRelease.countDown();
                assertThat(release.get(10, TimeUnit.SECONDS)).isEqualTo(ProcessRuntimeOwnership.ReleaseOutcome.REMOVED);
                load.get(10, TimeUnit.SECONDS);

                assertThat(cache.getIfPresent(RuntimeCacheKeys.forProcess("default", CODE, "v1"))).isNotNull();
                assertThat(routing.getInstalledVersionState().contains("default", CODE, "v1")).isTrue();
                assertThat(engine.execute(ref, Map.of()).isSuccess()).isTrue();
            } finally {
                finishRelease.countDown();
                releasing.join(10_000);
                loading.join(10_000);
                assertThat(releasing.isAlive()).isFalse();
                assertThat(loading.isAlive()).isFalse();
            }
        }
    }

    @Test
    void oldOwnerReleaseCannotPublishAPendingOwnedRuntime() throws Exception {
        ProcessEngineConfig config =
                ProcessEngineTestFactory.builder().runtimeMode(ProcessRuntimeMode.INTERPRETED).build();
        LocalRoutingState routing = new LocalRoutingState();
        ProcessRef.Version ref = ProcessRef.version("default", CODE, "v1");
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE, FLOW);
        CountDownLatch cacheReleased = new CountDownLatch(1);
        CountDownLatch finishRelease = new CountDownLatch(1);

        try (ProcessEngine engine = EngineAssembly.create(config, EngineAssembly.assemble(config, routing))) {
            ProcessRuntimeOwnership ownership = ProcessRuntimeOwnership.require(engine);
            ownership.loadOwned("old-owner", ref, definition);
            routing.getInstalledVersionState().markInstalled("default", CODE, "v1");
            ProcessRuntimeCache cache = observeCache(engine, (method, arguments, result) -> {
                if (method.equals("release") && "old-owner".equals(arguments[1])) {
                    assertThat(result).isEqualTo(ProcessRuntimeCache.ReleaseResult.INVALIDATED);
                    cacheReleased.countDown();
                    assertThat(finishRelease.await(10, TimeUnit.SECONDS)).isTrue();
                }
            });
            FutureTask<ProcessRuntimeOwnership.ReleaseOutcome> release =
                    new FutureTask<>(() -> ownership.releaseOwned("old-owner", ref));
            FutureTask<ProcessResult<Map<String, Object>>> execution =
                    new FutureTask<>(() -> engine.execute(ref, Map.of()));
            Thread releasing = new Thread(release, "old-owner-release");
            Thread admitting = new Thread(execution, "pending-runtime-admission");
            releasing.start();
            try {
                assertThat(cacheReleased.await(10, TimeUnit.SECONDS)).isTrue();
                ownership.loadOwned("pending-owner", ref, definition);
                admitting.start();
                awaitBlockedOrCompleted(admitting, execution);

                finishRelease.countDown();
                assertThat(release.get(10, TimeUnit.SECONDS)).isEqualTo(ProcessRuntimeOwnership.ReleaseOutcome.REMOVED);

                ProcessResult<Map<String, Object>> attempted = execution.get(10, TimeUnit.SECONDS);
                assertThat(attempted.isFailure()).isTrue();
                assertThat(attempted.getError().getCode()).isEqualTo(ErrorCode.CF_EXEC_012.getCode());
                String key = RuntimeCacheKeys.forProcess("default", CODE, "v1");
                assertThat(cache.getIfPresent(key)).isNotNull();
                assertThat(routing.getInstalledVersionState().contains("default", CODE, "v1")).isFalse();
                assertThat(engine.execute(ref, Map.of()).getError().getCode()).isEqualTo(ErrorCode.CF_EXEC_012.getCode());
                assertThat(ownership.releaseOwned("pending-owner", ref)).isEqualTo(
                        ProcessRuntimeOwnership.ReleaseOutcome.REMOVED);
                assertThat(cache.getIfPresent(key)).isNull();
            } finally {
                finishRelease.countDown();
                releasing.join(10_000);
                admitting.join(10_000);
                assertThat(releasing.isAlive()).isFalse();
                assertThat(admitting.isAlive()).isFalse();
            }
        }
    }

    @Test
    void unloadDuringPublicLoadCannotPublishAnAbsentRuntime() throws Exception {
        ProcessEngineConfig config =
                ProcessEngineTestFactory.builder().runtimeMode(ProcessRuntimeMode.INTERPRETED).build();
        LocalRoutingState routing = new LocalRoutingState();
        ProcessRef.Version ref = ProcessRef.version("default", CODE, "v1");
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE, FLOW);
        CountDownLatch bindingObserved = new CountDownLatch(1);
        CountDownLatch finishLoad = new CountDownLatch(1);

        try (ProcessEngine engine = EngineAssembly.create(config, EngineAssembly.assemble(config, routing))) {
            FutureTask<Void> load = new FutureTask<>(() -> {
                engine.runtime().load(ref, definition);
                return null;
            });
            Thread loading = new Thread(load, "paused-public-load");
            ProcessRuntimeCache cache = observeCache(engine, (method, arguments, result) -> {
                if (method.equals("getIfPresent") && Thread.currentThread() == loading && result != null) {
                    bindingObserved.countDown();
                    assertThat(finishLoad.await(10, TimeUnit.SECONDS)).isTrue();
                }
            });
            loading.start();
            try {
                assertThat(bindingObserved.await(10, TimeUnit.SECONDS)).isTrue();
                engine.runtime().unload(ref);
                finishLoad.countDown();
                load.get(10, TimeUnit.SECONDS);

                assertThat(cache.getIfPresent(RuntimeCacheKeys.forProcess("default", CODE, "v1"))).isNull();
                assertThat(routing.getInstalledVersionState().contains("default", CODE, "v1")).isFalse();
                assertThat(engine.execute(ref, Map.of()).getError().getCode()).isEqualTo(ErrorCode.CF_EXEC_012.getCode());
            } finally {
                finishLoad.countDown();
                loading.join(10_000);
                assertThat(loading.isAlive()).isFalse();
            }
        }
    }

    @Test
    void publicLoadRetainsTheRuntimeItPublishesAfterAnOverlappingUnload() throws Exception {
        ProcessEngineConfig config =
                ProcessEngineTestFactory.builder().runtimeMode(ProcessRuntimeMode.INTERPRETED).build();
        LocalRoutingState routing = new LocalRoutingState();
        ProcessRef.Version ref = ProcessRef.version("default", CODE, "v1");
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE, FLOW);
        CountDownLatch bindingObserved = new CountDownLatch(1);
        CountDownLatch finishLoad = new CountDownLatch(1);

        try (ProcessEngine engine = EngineAssembly.create(config, EngineAssembly.assemble(config, routing))) {
            ProcessRuntimeOwnership ownership = ProcessRuntimeOwnership.require(engine);
            ownership.loadOwned("pending-owner", ref, definition);
            FutureTask<Void> load = new FutureTask<>(() -> {
                engine.runtime().load(ref, definition);
                return null;
            });
            Thread loading = new Thread(load, "paused-public-load");
            observeCache(engine, (method, arguments, result) -> {
                if (method.equals("getIfPresent") && Thread.currentThread() == loading && result != null) {
                    bindingObserved.countDown();
                    assertThat(finishLoad.await(10, TimeUnit.SECONDS)).isTrue();
                }
            });
            loading.start();
            try {
                assertThat(bindingObserved.await(10, TimeUnit.SECONDS)).isTrue();
                engine.runtime().unload(ref);
                finishLoad.countDown();
                load.get(10, TimeUnit.SECONDS);

                assertThat(ownership.releaseOwned("pending-owner", ref)).isEqualTo(
                        ProcessRuntimeOwnership.ReleaseOutcome.RETAINED);
                assertThat(routing.getInstalledVersionState().contains("default", CODE, "v1")).isTrue();
                assertThat(engine.execute(ref, Map.of()).isSuccess()).isTrue();
            } finally {
                finishLoad.countDown();
                loading.join(10_000);
                assertThat(loading.isAlive()).isFalse();
            }
        }
    }

    private static void awaitBlockedOrCompleted(Thread thread, FutureTask<?> task) {
        long started = System.nanoTime();
        while (!task.isDone() && thread.getState() != Thread.State.BLOCKED
                && System.nanoTime() - started < TimeUnit.SECONDS.toNanos(10)) {
            Thread.yield();
        }
        assertThat(task.isDone() || thread.getState() == Thread.State.BLOCKED).isTrue();
    }

    private static ProcessRuntimeCache observeCache(ProcessEngine engine, CacheObservation observation)
            throws ReflectiveOperationException {
        // Pause only after the real cache mutation; runtime loading and resolution keep the same backing cache.
        Field field = DefaultProcessEngine.class.getDeclaredField("runtimeCache");
        field.setAccessible(true);
        ProcessRuntimeCache actual = (ProcessRuntimeCache) field.get(engine);
        ProcessRuntimeCache observed = (ProcessRuntimeCache) Proxy.newProxyInstance(ProcessRuntimeCache.class
            .getClassLoader(), new Class<?>[] {ProcessRuntimeCache.class}, (proxy, method, arguments) -> {
            Object result;
            try {
                result = method.invoke(actual, arguments);
            } catch (InvocationTargetException failure) {
                throw failure.getCause();
            }
            observation.after(method.getName(), arguments, result);
            return result;
        });
        field.set(engine, observed);
        return actual;
    }

    @FunctionalInterface
    private interface CacheObservation {
        void after(String method, Object[] arguments, Object result) throws Exception;
    }

    @Test
    void uncachedProcessCallCannotAdmitAPendingOwnedChild() throws Exception {
        assertPendingChildIsNotAdmitted(false);
    }

    @Test
    void cachedProcessCallCannotAdmitAPendingOwnedChild() throws Exception {
        assertPendingChildIsNotAdmitted(true);
    }

    private static void assertPendingChildIsNotAdmitted(boolean warmGraph) throws Exception {
        ProcessEngineConfig config =
                ProcessEngineTestFactory.builder().runtimeMode(ProcessRuntimeMode.INTERPRETED).build();
        LocalRoutingState routing = new LocalRoutingState();
        ProcessRef.Version child = ProcessRef.version("default", CODE, "v1");
        ProcessRef.Version parent = ProcessRef.version("default", CODE + ".parent", "v1");
        ProcessDefinition childDefinition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE, FLOW);
        ProcessDefinition parentDefinition = ProcessDefinition.inline(ProcessModelType.TBBPM, parent.code(),
                """
                <bpm code="%s">
                  <start id="start"><transition to="child"/></start>
                  <bpmCall id="child" code="%s" version="v1"><transition to="end"/></bpmCall>
                  <end id="end"/>
                </bpm>
                """
                    .formatted(parent.code(), CODE));
        CountDownLatch childRemoved = new CountDownLatch(1);
        CountDownLatch finishRelease = new CountDownLatch(1);

        try (ProcessEngine engine = EngineAssembly.create(config, EngineAssembly.assemble(config, routing))) {
            ProcessRuntimeOwnership ownership = ProcessRuntimeOwnership.require(engine);
            ownership.loadOwned("old-child-owner", child, childDefinition);
            routing.getInstalledVersionState().markInstalled("default", CODE, "v1");
            engine.runtime().load(parent, parentDefinition);
            if (warmGraph) {
                assertThat(engine.execute(parent, Map.of()).isSuccess()).isTrue();
            }
            observeCache(engine, (method, arguments, result) -> {
                if (method.equals("release") && "old-child-owner".equals(arguments[1])) {
                    assertThat(result).isEqualTo(ProcessRuntimeCache.ReleaseResult.INVALIDATED);
                    childRemoved.countDown();
                    assertThat(finishRelease.await(10, TimeUnit.SECONDS)).isTrue();
                }
            });
            FutureTask<ProcessRuntimeOwnership.ReleaseOutcome> release =
                    new FutureTask<>(() -> ownership.releaseOwned("old-child-owner", child));
            var execution = new FutureTask<>(() -> engine.execute(parent, Map.of()));
            Thread releasing = new Thread(release, "old-child-release");
            Thread admitting = new Thread(execution, "parent-runtime-admission");
            releasing.start();
            try {
                assertThat(childRemoved.await(10, TimeUnit.SECONDS)).isTrue();
                ownership.loadOwned("pending-child-owner", child, childDefinition);
                admitting.start();
                awaitBlockedOrCompleted(admitting, execution);
                finishRelease.countDown();

                assertThat(release.get(10, TimeUnit.SECONDS)).isEqualTo(ProcessRuntimeOwnership.ReleaseOutcome.REMOVED);
                var attempted = execution.get(10, TimeUnit.SECONDS);
                assertThat(attempted.isFailure())
                    .as("Pending child must not enter a %s Process-call graph", warmGraph ? "cached" : "new")
                    .isTrue();
                assertThat(attempted.getError().getCode()).isEqualTo(ErrorCode.CF_EXEC_012.getCode());
            } finally {
                finishRelease.countDown();
                releasing.join(10_000);
                admitting.join(10_000);
                assertThat(releasing.isAlive()).isFalse();
                assertThat(admitting.isAlive()).isFalse();
            }
        }
    }

    @Test
    void publicUnloadCannotWithdrawAVersionOwnedOnlyByDeployment() {
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().build();
        LocalRoutingState routing = new LocalRoutingState();
        ProcessRef.Version ref = ProcessRef.version("default", CODE, "v1");
        ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE, FLOW);

        try (ProcessEngine engine = EngineAssembly.create(config, EngineAssembly.assemble(config, routing))) {
            ProcessArtifactResolver resolver =
                    key -> new ProcessArtifact(key, definition, ProcessArtifactDigest.compute(definition, Map.of()));
            try (VersionRuntimeManager manager = VersionRuntimeManager.withOwnedRetryScheduler(resolver,
                    new ProcessArtifactRuntimeLoader(engine), Runnable::run, routing, Duration.ofMillis(10), 2)) {
                LocalRoutingReconciler applier = new LocalRoutingReconciler(manager, routing, Set.of());
                applier.apply(aliasState("v1", false, 1L)).join();

                engine.runtime().unload(ref);
                engine.runtime().unload(ref);

                assertThat(routing.getInstalledVersionState().contains("default", CODE, "v1")).isTrue();
                assertThat(engine.execute(ref, Map.of()).isSuccess()).isTrue();
                applier.apply(aliasState(null, true, 2L)).join();
                assertThat(routing.getInstalledVersionState().contains("default", CODE, "v1")).isFalse();
                assertThat(engine.execute(ref, Map.of()).getError().getCode()).isEqualTo(ErrorCode.CF_EXEC_012.getCode());
            }
        }
    }

    @Test
    void aliasTombstoneReleasesOnlyTheManagedOwner() {
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().build();
        LocalRoutingState localRoutingState = new LocalRoutingState();
        ProcessRef.Version ref = ProcessRef.version("default", CODE, "v1");
        ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE, FLOW);

        try (ProcessEngine engine = EngineAssembly.create(config, EngineAssembly.assemble(config, localRoutingState))) {
            engine.runtime().load(ref, definition);
            ProcessArtifactResolver resolver =
                    key -> new ProcessArtifact(key, definition, ProcessArtifactDigest.compute(definition, Map.of()));
            try (VersionRuntimeManager manager = VersionRuntimeManager.withOwnedRetryScheduler(resolver,
                    new ProcessArtifactRuntimeLoader(engine), Runnable::run, localRoutingState, Duration.ofMillis(10), 2)) {
                LocalRoutingReconciler applier = new LocalRoutingReconciler(manager, localRoutingState, Set.of());

                applier.apply(aliasState("v1", false, 1L)).join();
                assertThat(localRoutingState.getAliasRouteState().resolve("default", CODE, "production"))
                    .hasValueSatisfying(route -> assertThat(route.stableVersion().version()).isEqualTo("v1"));

                applier.apply(aliasState(null, true, 2L)).join();

                assertThat(localRoutingState.getAliasRouteState().resolve("default", CODE, "production")).isEmpty();
                assertThat(manager.snapshot().getDemandedVersions()).isEmpty();
                assertThat(localRoutingState.getInstalledVersionState().contains("default", CODE, "v1")).isTrue();
                assertThat(engine.execute(ref, Collections.emptyMap()).isSuccess()).isTrue();
            }

            engine.runtime().unload(ref);
            assertThat(localRoutingState.getInstalledVersionState().contains("default", CODE, "v1")).isFalse();
        }
    }
}
