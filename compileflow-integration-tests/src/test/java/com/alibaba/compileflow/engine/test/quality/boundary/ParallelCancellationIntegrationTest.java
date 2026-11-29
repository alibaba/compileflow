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
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessExecutorConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * Public XML regressions for both runtime realizations and both JDK executor implementations.
 */
@Timeout(20)
@Execution(ExecutionMode.SAME_THREAD)
public class ParallelCancellationIntegrationTest {
    private static final String CODE = "test.parallel.cancellation";
    private static volatile CountDownLatch entered;
    private static volatile CountDownLatch release;
    private static volatile boolean loopEnabled;
    private static final AtomicInteger INTERRUPTED = new AtomicInteger();
    private static final AtomicInteger TICKS = new AtomicInteger();
    private static final AtomicInteger CHILDREN = new AtomicInteger();
    private static final AtomicInteger RETRIES = new AtomicInteger();

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void sequentialPublicGatewaysReuseOneCoordinatorWithoutPendingCapacity(ProcessRuntimeMode mode) {
        CHILDREN.set(0);
        StringBuilder flow = new StringBuilder();
        for (int index = 0; index < 10; index++) {
            String fork = index == 0 ? "f" : "f" + index;
            String next = index == 9 ? "e" : "f" + (index + 1);
            flow
                .append("<parallel id=\"")
                .append(fork)
                .append("\">")
                .append(transition("a" + index))
                .append(transition("b" + index))
                .append("</parallel>");
            flow.append(action("a" + index, "child", "j" + index));
            flow.append(action("b" + index, "child", "j" + index));
            flow.append(join("j" + index, next));
        }
        String xml = definition(flow.toString());
        try (ProcessEngine engine = engine(mode)) {
            for (int call = 0; call < 10; call++) {
                ProcessResult<Map<String, Object>> result = execute(engine, xml);
                assertThat(result.isSuccess()).as("sequential invocation %s: %s", call, result.getError()).isTrue();
            }
            assertThat(CHILDREN).hasValue(200);
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void saturatedPublicGatewayCancelsAllStartedBranchesWithoutHostInterrupt(ProcessRuntimeMode mode) throws Exception {
        int capacity = platformCapacity();
        entered = new CountDownLatch(capacity);
        release = new CountDownLatch(1);
        INTERRUPTED.set(0);
        StringBuilder flow = new StringBuilder("<parallel id=\"f\">");
        for (int index = 0; index <= capacity; index++) {
            flow.append(transition("b" + index));
        }
        flow.append("</parallel>");
        for (int index = 0; index <= capacity; index++) {
            flow.append(action("b" + index, index == 0 ? "fail" : "block", "j"));
        }
        flow.append(join("j", "e"));
        ExecutorService host = Executors.newSingleThreadExecutor();
        try (ProcessEngine engine = engine(mode)) {
            Future<ProcessResult<Map<String, Object>>> result = host.submit(() -> {
                ProcessResult<Map<String, Object>> value = execute(engine, definition(flow.toString()));
                assertThat(Thread.currentThread().isInterrupted()).isFalse();
                return value;
            });
            try {
                ProcessResult<Map<String, Object>> value = result.get(10, TimeUnit.SECONDS);
                assertThat(value.getError().getCode()).isEqualTo("CF_EXEC_001");
                assertThat(INTERRUPTED.get()).isEqualTo(capacity);
            } finally {
                release.countDown();
            }
        } finally {
            release.countDown();
            host.shutdownNow();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void legalEmptyWhileBodyStopsAfterSiblingFailure(ProcessRuntimeMode mode) throws Exception {
        entered = new CountDownLatch(1);
        loopEnabled = true;
        TICKS.set(0);
        String flow = "<parallel id=\"f\"><transition to=\"loop\"/><transition to=\"failure\"/></parallel>"
                + "<while id=\"loop\" condition=\"" + ParallelCancellationIntegrationTest.class.getName()
                + ".condition()\" maxIterations=\"2147483647\"><start id=\"ls\"><transition to=\"le\"/>"
                + "</start><end id=\"le\"/><transition to=\"j\"/></while>" + action("failure", "fail", "j")
                + join("j", "e");
        ExecutorService host = Executors.newSingleThreadExecutor();
        try (ProcessEngine engine = engine(mode)) {
            Future<ProcessResult<Map<String, Object>>> result = host.submit(() -> execute(engine, definition(flow)));
            try {
                assertThat(result.get(10, TimeUnit.SECONDS).getError().getCode()).isEqualTo("CF_EXEC_001");
                int ticksAfterResult = TICKS.get();
                Thread.sleep(50);
                assertThat(TICKS.get()).isEqualTo(ticksAfterResult);
            } finally {
                loopEnabled = false;
            }
        } finally {
            loopEnabled = false;
            host.shutdownNow();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void saturatedNestedPublicGatewaysCompleteWithOneCoordinatorSlot(ProcessRuntimeMode mode) throws Exception {
        int capacity = platformCapacity();
        entered = new CountDownLatch(capacity);
        CHILDREN.set(0);
        StringBuilder flow = new StringBuilder("<parallel id=\"f\">");
        for (int index = 0; index < capacity; index++) {
            flow.append(transition("p" + index));
        }
        flow.append("</parallel>");
        for (int index = 0; index < capacity; index++) {
            flow.append(action("p" + index, "parent", "g" + index));
            flow
                .append("<parallel id=\"g")
                .append(index)
                .append("\">")
                .append(transition("a" + index))
                .append(transition("b" + index))
                .append("</parallel>");
            flow.append(action("a" + index, "child", "h" + index));
            flow.append(action("b" + index, "child", "h" + index));
            flow.append(join("h" + index, "j"));
        }
        flow.append(join("j", "e"));
        try (ProcessEngine engine = engine(mode)) {
            assertThat(execute(engine, definition(flow.toString())).isSuccess()).isTrue();
            assertThat(CHILDREN.get()).isEqualTo(capacity * 2);
            assertThat(Thread.currentThread().isInterrupted()).isFalse();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void interruptedStandaloneLoopUsesCancellationCodeAndPreservesHostInterrupt(ProcessRuntimeMode mode)
            throws Exception {
        entered = new CountDownLatch(1);
        loopEnabled = true;
        TICKS.set(0);
        String flow = "<while id=\"f\" condition=\"" + ParallelCancellationIntegrationTest.class.getName()
                + ".condition()\" maxIterations=\"2147483647\"><start id=\"ls\"><transition to=\"le\"/>"
                + "</start><end id=\"le\"/><transition to=\"e\"/></while>";
        AtomicReference<Thread> caller = new AtomicReference<>();
        AtomicBoolean interrupted = new AtomicBoolean();
        ExecutorService host = Executors.newSingleThreadExecutor();
        try (ProcessEngine engine = engine(mode)) {
            Future<ProcessResult<Map<String, Object>>> result = host.submit(() -> {
                caller.set(Thread.currentThread());
                ProcessResult<Map<String, Object>> value = execute(engine, definition(flow));
                interrupted.set(Thread.currentThread().isInterrupted());
                return value;
            });
            try {
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                caller.get().interrupt();
                assertThat(result.get(5, TimeUnit.SECONDS).getError().getCode()).isEqualTo("CF_EXEC_007");
                assertThat(interrupted).isTrue();
            } finally {
                loopEnabled = false;
            }
        } finally {
            loopEnabled = false;
            host.shutdownNow();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void cancelledBranchDoesNotRetryAfterActionClearsInterruption(ProcessRuntimeMode mode) throws Exception {
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        RETRIES.set(0);
        String retrying = action("retrying", "clears-interruption", "j")
            .replace("</action>",
                    "<invocationPolicy maxAttempts=\"3\" initialBackoff=\"PT0S\" retryOn=\"always\"/></action>");
        String flow = "<parallel id=\"f\"><transition to=\"retrying\"/><transition to=\"failure\"/></parallel>"
                + retrying + action("failure", "fail", "j") + join("j", "e");
        try (ProcessEngine engine = engine(mode)) {
            try {
                assertThat(execute(engine, definition(flow)).getError().getCode()).isEqualTo("CF_EXEC_001");
                assertThat(RETRIES.get()).isEqualTo(1);
            } finally {
                release.countDown();
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void cancellationAfterInputPreparationNeverStartsJavaOrScriptAction(ProcessRuntimeMode mode) throws Exception {
        String type = ParallelCancellationIntegrationTest.class.getName();
        String input =
                "<input target=\"kind\" dataType=\"java.lang.String\" source=\"" + type + ".prepareCancelledInput()\"/>";
        String javaAction = action("f", "child", "e")
            .replace("<input target=\"kind\" dataType=\"java.lang.String\" value=\"child\"/>", input);
        String marker = "compileflow.test.cancelled.script";
        String scriptAction = "<scriptTask id=\"f\"><action type=\"script\" language=\"java\">" + input
                + "<code>System.setProperty(\"" + marker + "\", kind); return null;</code></action>" + transition("e")
                + "</scriptTask>";
        String previous = System.clearProperty(marker);
        try (ProcessEngine engine = engine(mode)) {
            assertCancelledPreparation(engine, definition(javaAction));
            assertCancelledPreparation(engine, definition(scriptAction));
            assertThat(System.getProperty(marker)).isNull();
        } finally {
            if (previous == null) {
                System.clearProperty(marker);
            } else {
                System.setProperty(marker, previous);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void cancellationDuringReceiverPreparationNeverStartsBusinessMethod(ProcessRuntimeMode mode) throws Exception {
        String javaAction = action("f", "child", "e")
            .replace(Actions.class.getName(), PreparingActions.class.getName());
        try (ProcessEngine engine = engine(mode)) {
            assertCancelledPreparation(engine, definition(javaAction));
        }
        String beanAction = action("f", "child", "e").replace("type=\"class\"", "type=\"bean\" bean=\"business\"");
        var resolver = new com.alibaba.compileflow.engine.spi.ProcessComponentResolver() {
            @Override
            public <T> T resolve(String name, Class<T> requiredType) {
                prepareCancelledInput();
                return requiredType.cast(new Actions());
            }
        };
        try (ProcessEngine engine =
                ProcessEngineFactory.create(ProcessEngineConfig.builder().runtimeMode(mode).build(), resolver)) {
            assertCancelledPreparation(engine, definition(beanAction));
        }
    }

    private static void assertCancelledPreparation(ProcessEngine engine, String xml) throws Exception {
        engine.runtime().warmUp(ProcessDefinition.inline(ProcessModelType.TBBPM, CODE, xml));
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        CHILDREN.set(0);
        AtomicReference<Thread> owner = new AtomicReference<>();
        ExecutorService host = Executors.newSingleThreadExecutor();
        try {
            Future<ProcessResult<Map<String, Object>>> result = host.submit(() -> {
                owner.set(Thread.currentThread());
                try {
                    return execute(engine, xml);
                } finally {
                    Thread.interrupted();
                }
            });
            assertThat(entered.await(10, TimeUnit.SECONDS)).isTrue();
            owner.get().interrupt();
            ProcessResult<Map<String, Object>> outcome = result.get(10, TimeUnit.SECONDS);
            assertThat(outcome.isFailure()).isTrue();
            assertThat(outcome.getError().getCode()).isEqualTo("CF_EXEC_007");
            assertThat(CHILDREN).hasValue(0);
        } finally {
            release.countDown();
            host.shutdownNow();
        }
    }

    public static String prepareCancelledInput() {
        entered.countDown();
        try {
            release.await();
        } catch (InterruptedException cancelled) {
            Thread.currentThread().interrupt();
        }
        return "child";
    }

    public static void recordBusinessCall(String kind) {
        CHILDREN.incrementAndGet();
    }

    public static final class PreparingActions {
        public PreparingActions() {
            prepareCancelledInput();
        }

        public void run(String kind) {
            recordBusinessCall(kind);
        }
    }

    public static boolean condition() {
        TICKS.incrementAndGet();
        entered.countDown();
        return loopEnabled;
    }

    public static final class Actions {
        public void run(String kind) throws InterruptedException {
            switch (kind) {
                case "fail" -> {
                    if (!entered.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("branches did not start");
                    }
                    throw new IllegalStateException("expected sibling failure");
                }
                case "block" -> {
                    entered.countDown();
                    try {
                        release.await();
                    } catch (InterruptedException expected) {
                        INTERRUPTED.incrementAndGet();
                        Thread.currentThread().interrupt();
                        throw expected;
                    }
                }
                case "clears-interruption" -> {
                    if (RETRIES.incrementAndGet() == 1) {
                        entered.countDown();
                        try {
                            release.await();
                        } catch (InterruptedException cleared) {
                            // Applications may consume the interrupt; engine cancellation still applies.
                        }
                    }
                    throw new IllegalStateException("retryable failure after cancellation");
                }
                case "parent" -> {
                    entered.countDown();
                    if (!entered.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("parents did not start");
                    }
                }
                case "child" -> CHILDREN.incrementAndGet();
                default -> throw new IllegalArgumentException(kind);
            }
        }
    }

    private static ProcessEngine engine(ProcessRuntimeMode mode) {
        return ProcessEngineFactory.create(ProcessEngineConfig
            .builder()
            .runtimeMode(mode)
            .executors(ProcessExecutorConfig
                .builder()
                .parallelCoordinatorMaxConcurrency(1)
                .parallelCoordinatorMaxPending(0)
                .parallelCancellationGracePeriod(Duration.ofSeconds(1))
                .build())
            .build());
    }

    private static ProcessResult<Map<String, Object>> execute(ProcessEngine engine, String xml) {
        return engine.execute(ProcessDefinition.inline(ProcessModelType.TBBPM, CODE, xml), Map.of());
    }

    private static String definition(String middle) {
        return "<bpm code=\"" + CODE + "\"><start id=\"s\"><transition to=\"f\"/></start>" + middle
                + "<end id=\"e\"/></bpm>";
    }

    private static String transition(String target) {
        return "<transition to=\"" + target + "\"/>";
    }

    private static String action(String id, String kind, String target) {
        return "<autoTask id=\"" + id + "\"><action type=\"class\" class=\"" + Actions.class.getName()
                + "\" method=\"run\"><input target=\"kind\" dataType=\"java.lang.String\" value=\"" + kind
                + "\"/></action>" + transition(target) + "</autoTask>";
    }

    private static String join(String id, String target) {
        return "<parallel id=\"" + id + "\">" + transition(target) + "</parallel>";
    }

    private static int platformCapacity() {
        return (int) Math.max(8L, Math.min(64L, (long) Runtime.getRuntime().availableProcessors() * 4L));
    }
}
