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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessExecutionOptions;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.ProcessRuntimeOperations;
import com.alibaba.compileflow.engine.ProcessTooling;
import com.alibaba.compileflow.engine.test.support.helpers.ProcessEngineTestFactory;
import com.alibaba.compileflow.engine.config.ProcessExecutorConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.concurrent.ProcessEngineExecutors;
import com.alibaba.compileflow.common.lifecycle.OperationGate;
import com.alibaba.compileflow.engine.core.runtime.cache.ProcessRuntimeCache;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.lang.reflect.Field;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class ProcessEngineDeferredCloseIntegrationTest {
    private static final String CHILD = "test.deferred.child";
    private static final String PARENT = "test.deferred.parent";
    private static final ProcessRef.Version CHILD_REF = ProcessRef.version("default", CHILD, "v1");
    private static final ProcessRef.Version PARENT_REF = ProcessRef.version("default", PARENT, "v1");

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void timedOutConcurrentClosePreservesCallerActionNestedCallAndQlUntilTheyFinish(ProcessRuntimeMode mode)
            throws Exception {
        ProcessEngine engine = newEngine(mode);
        ExecutorService callers = Executors.newCachedThreadPool();
        BlockingCall call = new BlockingCall();
        try {
            install(engine, false);
            Resources resources = Resources.capture(engine);
            ProcessRuntimeOperations runtime = engine.runtime();
            ProcessTooling tooling = engine.tooling();
            assertThat(engine.runtime()).isSameAs(runtime);
            assertThat(engine.tooling()).isSameAs(tooling);
            assertThat(engine).isNotInstanceOf(ProcessRuntimeOperations.class).isNotInstanceOf(ProcessTooling.class);
            AtomicBoolean nestedTooling = new AtomicBoolean();
            call.afterRelease = () -> {
                assertThat(tooling.generateJavaCode(child())).isNotBlank();
                nestedTooling.set(true);
            };
            Future<ProcessResult<Map<String, Object>>> execution =
                    callers.submit(() -> engine.execute(PARENT_REF, Map.of("control", call)));
            assertThat(call.entered.await(10, TimeUnit.SECONDS)).isTrue();

            Future<Throwable> firstClose = callers.submit(() -> closeFailure(engine));
            Future<Throwable> secondClose = callers.submit(() -> closeFailure(engine));
            assertShutdownTimeout(firstClose.get(5, TimeUnit.SECONDS));
            assertShutdownTimeout(secondClose.get(5, TimeUnit.SECONDS));
            assertThat(execution.isDone()).isFalse();
            resources.assertRetained();
            assertThatThrownBy(runtime::warmUp).hasMessage("ProcessEngine is closed");
            assertThatThrownBy(() -> tooling.generateJavaCode(child())).hasMessage("ProcessEngine is closed");
            assertThatThrownBy(() -> engine.execute(PARENT_REF, Map.of("control", call))).hasMessage(
                    "ProcessEngine is closed");

            call.release.countDown();
            assertThat(execution.get(10, TimeUnit.SECONDS).orElseThrow()).containsEntry("result", "continued");
            assertThat(nestedTooling).isTrue();
            resources.assertReleased();
            engine.close();
            engine.close();
            assertThat(engine.runtime()).isSameAs(runtime);
            assertThat(engine.tooling()).isSameAs(tooling);
        } finally {
            call.release.countDown();
            finishCleanup(engine);
            callers.shutdownNow();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void gracefulCloseAllowsNestedPublicCallsFromAnAdmittedTimedAction(ProcessRuntimeMode mode) throws Exception {
        ProcessEngine engine = newEngine(mode);
        ExecutorService callers = Executors.newCachedThreadPool();
        BlockingCall call = new BlockingCall();
        try {
            install(engine,
                    """
                    <invocationPolicy attemptTimeout="PT10S" maxAttempts="1" initialBackoff="PT0S"
                        retryOn="never" onFailure="propagate"/>
                    """);
            AtomicBoolean nestedCallsCompleted = new AtomicBoolean();
            call.afterRelease = () -> {
                assertThat(engine.tooling().generateJavaCode(child())).isNotBlank();
                engine.runtime().warmUp(child());
                assertThat(engine.execute(CHILD_REF, Map.of()).orElseThrow()).containsEntry("result", "continued");
                assertThat(engine
                    .execute(CHILD_REF, Map.of(), Map.class, ProcessExecutionOptions.defaults())
                    .isSuccess()).isTrue();
                nestedCallsCompleted.set(true);
            };
            Future<ProcessResult<Map<String, Object>>> execution =
                    callers.submit(() -> engine.execute(PARENT_REF, Map.of("control", call)));
            assertThat(call.entered.await(10, TimeUnit.SECONDS)).isTrue();

            assertShutdownTimeout(closeFailure(engine));
            assertThat(execution.isDone()).isFalse();
            assertThatThrownBy(() -> engine.execute(CHILD_REF, Map.of())).hasMessage("ProcessEngine is closed");

            call.release.countDown();
            assertThat(execution.get(10, TimeUnit.SECONDS).orElseThrow()).containsEntry("result", "continued");
            assertThat(nestedCallsCompleted).isTrue();
        } finally {
            call.release.countDown();
            finishCleanup(engine);
            callers.shutdownNow();
        }
    }

    @Test
    void interruptedClosePreservesTheInterruptAndCompletesCleanupAfterTheCallerExits() throws Exception {
        ProcessEngine engine = newEngine(ProcessRuntimeMode.COMPILED);
        ExecutorService callers = Executors.newCachedThreadPool();
        BlockingCall call = new BlockingCall();
        try {
            install(engine, false);
            Resources resources = Resources.capture(engine);
            Future<ProcessResult<Map<String, Object>>> execution =
                    callers.submit(() -> engine.execute(PARENT_REF, Map.of("control", call)));
            assertThat(call.entered.await(10, TimeUnit.SECONDS)).isTrue();
            AtomicReference<Throwable> failure = new AtomicReference<>();
            AtomicBoolean interrupted = new AtomicBoolean();
            Thread closer = new Thread(() -> {
                Thread.currentThread().interrupt();
                failure.set(closeFailure(engine));
                interrupted.set(Thread.currentThread().isInterrupted());
            });
            closer.start();
            closer.join(5_000);
            assertThat(closer.isAlive()).isFalse();
            assertThat(failure.get()).isInstanceOf(IllegalStateException.class).hasMessageContaining("Interrupted");
            assertThat(interrupted).isTrue();
            resources.assertRetained();
            assertThatThrownBy(resources.gate()::enter).hasMessage("ProcessEngine is closed");

            call.release.countDown();
            assertThat(execution.get(10, TimeUnit.SECONDS).orElseThrow()).containsEntry("result", "continued");
            resources.assertReleased();
            engine.close();
        } finally {
            call.release.countDown();
            finishCleanup(engine);
            callers.shutdownNow();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void cleanupRetainsResourcesUntilATimedOutNonCooperativeActionReallyExits(ProcessRuntimeMode mode) throws Exception {
        ProcessEngine engine = newEngine(mode);
        ExecutorService callers = Executors.newCachedThreadPool();
        BlockingCall call = new BlockingCall();
        try {
            install(engine, true);
            Resources resources = Resources.capture(engine);
            AtomicBoolean staleContextRejected = new AtomicBoolean();
            call.afterRelease = () -> {
                assertThatThrownBy(() -> engine.execute(CHILD_REF, Map.of())).hasMessage("ProcessEngine is closed");
                assertThatThrownBy(() -> engine.tooling().generateJavaCode(child())).hasMessage(
                        "ProcessEngine is closed");
                staleContextRejected.set(true);
            };
            Future<ProcessResult<Map<String, Object>>> execution =
                    callers.submit(() -> engine.execute(PARENT_REF, Map.of("control", call)));
            assertThat(call.entered.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(execution.get(10, TimeUnit.SECONDS).isFailure()).isTrue();
            assertThat(resources.gate().activeOperations()).isZero();
            assertThat(call.exited.getCount()).isOne();

            assertShutdownTimeout(closeFailure(engine));
            resources.assertRetained();
            assertThat(resources.executors().action().isShutdown()).isTrue();
            assertThat(resources.executors().action().isTerminated()).isFalse();

            call.release.countDown();
            assertThat(call.exited.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(staleContextRejected).isTrue();
            resources.assertReleased();
            engine.close();
        } finally {
            call.release.countDown();
            finishCleanup(engine);
            callers.shutdownNow();
        }
    }

    public static final class BlockingCall {
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch exited = new CountDownLatch(1);
        Runnable afterRelease = () -> {};
    }

    public static final class BlockingAction {
        public static void run(BlockingCall control) {
            control.entered.countDown();
            boolean interrupted = false;
            try {
                while (true) {
                    try {
                        control.release.await();
                        break;
                    } catch (InterruptedException ignored) {
                        interrupted = true;
                    }
                }
                control.afterRelease.run();
            } finally {
                control.exited.countDown();
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    private static ProcessEngine newEngine(ProcessRuntimeMode mode) {
        return ProcessEngineFactory.create(ProcessEngineTestFactory
            .builder()
            .runtimeMode(mode)
            .shutdownTimeout(Duration.ofMillis(150))
            .executors(ProcessExecutorConfig
                .builder()
                .actionTimeoutCancellationGracePeriod(Duration.ofMillis(20))
                .build())
            .build());
    }

    private static void install(ProcessEngine engine, boolean timed) {
        String policy = timed
                ? """
                <invocationPolicy attemptTimeout="PT0.05S" maxAttempts="1" initialBackoff="PT0S"
                    retryOn="never" onFailure="propagate"/>
                """
                : "";
        install(engine, policy);
    }

    private static void install(ProcessEngine engine, String policy) {
        engine.runtime().load(CHILD_REF, child());
        engine
            .runtime()
            .load(PARENT_REF,
                    ProcessDefinition.inline(ProcessModelType.TBBPM, PARENT,
                            """
            <bpm code="%s">
              <var name="control" dataType="%s" inOutType="param"/>
              <var name="result" dataType="java.lang.String" inOutType="return"/>
              <start id="s"><transition to="block"/></start>
              <autoTask id="block"><action type="class" class="%s" method="run">
                <input source="control" target="control" dataType="%s"/>%s
              </action><transition to="child"/></autoTask>
              <bpmCall id="child" code="%s" version="v1">
                <output source="result" target="result"/><transition to="e"/>
              </bpmCall>
              <end id="e"/>
            </bpm>
            """
                                .formatted(PARENT, BlockingCall.class.getName(), BlockingAction.class.getName(),
                                        BlockingCall.class.getName(), policy, CHILD)));
    }

    private static ProcessDefinition child() {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, CHILD,
                """
            <bpm code="test.deferred.child">
              <var name="result" dataType="java.lang.String" inOutType="return"/>
              <start id="s"><transition to="ql"/></start>
              <scriptTask id="ql"><action type="script" language="qlexpress">
                <output dataType="java.lang.String" target="result"/><code>"continued"</code>
              </action><transition to="e"/></scriptTask><end id="e"/>
            </bpm>
            """);
    }

    private static Throwable closeFailure(ProcessEngine engine) {
        try {
            engine.close();
            return null;
        } catch (Throwable failure) {
            return failure;
        }
    }

    private static void assertShutdownTimeout(Throwable failure) {
        assertThat(failure).isInstanceOf(IllegalStateException.class).hasMessageContaining("shutdown budget");
    }

    private static void finishCleanup(ProcessEngine engine) throws Exception {
        closeFailure(engine);
        ((Future<?>) field(engine, "closeTask")).get(10, TimeUnit.SECONDS);
    }

    private static Object field(Object owner, String name) throws Exception {
        Field field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    private record Resources(ProcessRuntimeCache cache, ProcessEngineExecutors executors, ScriptExecutorRegistry scripts,
            ScriptProgram probe, OperationGate gate, Future<?> cleanup) {
        static Resources capture(ProcessEngine engine) throws Exception {
            ScriptExecutorRegistry scripts = (ScriptExecutorRegistry) field(engine, "scriptExecutors");
            ScriptProgram probe =
                    scripts.compile(new ScriptProgramSpec("qlexpress", "\"alive\"", List.of(), "java.lang.String"));
            return new Resources((ProcessRuntimeCache) field(engine, "runtimeCache"),
                    (ProcessEngineExecutors) field(engine, "executors"), scripts, probe,
                    (OperationGate) field(engine, "lifecycleGate"), (Future<?>) field(engine, "closeTask"));
        }

        void assertRetained() {
            assertThat(cleanup.isDone()).isFalse();
            assertThat(cache.size()).isPositive();
            assertThat(scripts.evaluate(probe, Map.of())).isEqualTo("alive");
        }

        void assertReleased() throws Exception {
            cleanup.get(10, TimeUnit.SECONDS);
            assertThat(cache.size()).isZero();
            assertThat(executors.action().isTerminated()).isTrue();
            assertThat(executors.runtimeLoad().isTerminated()).isTrue();
            assertThat(executors.event().isTerminated()).isTrue();
            // QLExpress owns no closeable resources; an already-held program remains an in-memory object.
            assertThat(scripts.evaluate(probe, Map.of())).isEqualTo("alive");
        }
    }
}
