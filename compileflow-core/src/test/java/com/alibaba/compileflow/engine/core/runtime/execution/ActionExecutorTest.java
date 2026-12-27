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
package com.alibaba.compileflow.engine.core.runtime.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static com.alibaba.compileflow.engine.core.runtime.RuntimeTestFixtures.rejectingProcessCallInvoker;
import static org.assertj.core.api.Assertions.catchThrowable;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessExecutorConfig;
import com.alibaba.compileflow.engine.core.concurrent.ProcessEngineExecutors;
import com.alibaba.compileflow.engine.core.model.action.EffectiveInvocationPolicy;
import com.alibaba.compileflow.engine.core.model.action.RetryJitter;
import com.alibaba.compileflow.engine.core.runtime.context.EngineExecutionContext;
import com.alibaba.compileflow.engine.core.runtime.context.EngineExecutionContextHolder;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.spi.execution.ActionExecutionContext;
import com.alibaba.compileflow.engine.spi.execution.FailureHandler;
import com.alibaba.compileflow.engine.spi.execution.FailureContext;
import java.util.function.Predicate;
import java.util.function.Function;
import java.util.LinkedHashMap;
import com.alibaba.compileflow.engine.spi.execution.FailureResolution;
import com.alibaba.compileflow.engine.spi.execution.ProcessContextPropagator;
import com.alibaba.compileflow.engine.spi.execution.RetryPolicy;
import com.alibaba.compileflow.engine.spi.script.ScriptException;
import com.alibaba.compileflow.engine.spi.script.ScriptExecutor;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

class ActionExecutorTest {
    private static final String SOURCE_DIGEST = "a".repeat(64);
    private static final String OTHER_SOURCE_DIGEST = "b".repeat(64);
    private ProcessEngineExecutors executors;

    private static EffectiveInvocationPolicy attemptTimeoutPolicy(long attemptTimeoutMillis) {
        return EffectiveInvocationPolicy.of(0L, attemptTimeoutMillis, 1, 0, 1.0, 0, RetryJitter.NONE, "never",
                "propagate");
    }

    private static void await(CountDownLatch started, CountDownLatch release) {
        started.countDown();
        try {
            release.await();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @AfterEach
    void tearDown() {
        EngineExecutionContextHolder.clear();
        Thread.interrupted();
        if (executors != null) {
            executors.close();
        }
    }

    @Test
    void defaultAdmissionRejectsTimedWorkButLeavesUntimedWorkOnTheCaller() throws Exception {
        installContext(Map.of(), Map.of(), true, ProcessExecutorConfig
            .builder()
            .actionTimeoutMaxConcurrency(1)
            .build());
        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        executors
            .action()
            .execute(() -> await(workerStarted, releaseWorker));
        try {
            assertThat(workerStarted.await(5, TimeUnit.SECONDS)).isTrue();
            AtomicBoolean actionRan = new AtomicBoolean();
            Throwable failure = catchThrowable(() -> ActionExecutor.call("saturated",
                    () -> actionRan.compareAndSet(false, true), attemptTimeoutPolicy(1000)));

            assertThat(failure).isInstanceOf(CompileFlowException.class).hasRootCauseInstanceOf(
                    RejectedExecutionException.class);
            assertThat(((CompileFlowException) failure).getErrorCode()).isEqualTo(ErrorCode.CF_EXEC_005);
            assertThat(actionRan).isFalse();
            assertThat(ActionExecutor.call("untimed", Thread::currentThread, EffectiveInvocationPolicy.defaults()))
                .isSameAs(Thread.currentThread());
        } finally {
            releaseWorker.countDown();
        }
    }

    @Test
    void completedFutureDoesNotGuaranteeDirectHandoffWorkerIsAvailable() throws Exception {
        installContext(Map.of(), Map.of(), true, ProcessExecutorConfig
            .builder()
            .actionTimeoutMaxConcurrency(1)
            .build());
        CountDownLatch resultPublished = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        FutureTask<Void> warmup = new FutureTask<>(() -> null) {
            @Override
            protected void done() {
                await(resultPublished, releaseWorker);
            }
        };
        executors.action().execute(warmup);
        try {
            assertThat(resultPublished.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(warmup.get(5, TimeUnit.SECONDS)).isNull();
            AtomicInteger attempts = new AtomicInteger();
            Throwable failure =
                    catchThrowable(() -> ActionExecutor.call("handoff", attempts::incrementAndGet,
                    attemptTimeoutPolicy(1000)));
            assertThat(failure).isInstanceOf(CompileFlowException.class).hasRootCauseInstanceOf(
                    RejectedExecutionException.class);
            assertThat(((CompileFlowException) failure).getErrorCode()).isEqualTo(ErrorCode.CF_EXEC_005);
            assertThat(attempts).hasValue(0);
        } finally {
            releaseWorker.countDown();
        }
    }

    @Test
    void retryWithoutTimeoutStaysOnTheCaller() throws Exception {
        installContext();
        Thread caller = Thread.currentThread();
        AtomicInteger attempts = new AtomicInteger();
        EffectiveInvocationPolicy policy =
                EffectiveInvocationPolicy.of(0L, 0L, 2, 0L, 1.0, 0L, RetryJitter.NONE, "always", "propagate");

        Thread result = ActionExecutor.call("retry", () -> {
            assertThat(Thread.currentThread()).isSameAs(caller);
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("retryable test failure");
            }
            return Thread.currentThread();
        }, policy);

        assertThat(result).isSameAs(caller);
        assertThat(attempts).hasValue(2);
    }

    @Test
    @SuppressWarnings("try")
    void cancelledFailureDoesNotInvokePolicyCallbacks() {
        AtomicInteger retries = new AtomicInteger();
        AtomicInteger handled = new AtomicInteger();
        installContext(Map.of("retry", failure -> {
            retries.incrementAndGet();
            return false;
        }), Map.of("handle", failure -> {
            handled.incrementAndGet();
            return FailureResolution.CONTINUE_PROCESS;
        }));
        ExecutionCancellation.State state = new ExecutionCancellation.State(executors.parallel(), Duration.ofSeconds(1),
                new ParallelExecutor.CoordinationDomain());
        EffectiveInvocationPolicy policy =
                EffectiveInvocationPolicy.of(0L, 0L, 3, 0L, 1.0, 0L, RetryJitter.NONE, "retry", "handle");

        try (ExecutionCancellation.Scope ignored = ExecutionCancellation.bind(state)) {
            assertThatThrownBy(() -> ActionExecutor.call("cancelled-failure", () -> {
                state.fail(new CancellationException("sibling stopped"));
                throw new IllegalStateException("ordinary failure after cancellation");
            }, policy))
                .isInstanceOf(CancellationException.class);
        }
        assertThat(retries).hasValue(0);
        assertThat(handled).hasValue(0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @SuppressWarnings("try")
    void cancellationRaisedByRetryPolicyPreventsAnotherAttemptOrFailureHandling(boolean retry) {
        AtomicReference<ExecutionCancellation.State> cancellation = new AtomicReference<>();
        AtomicInteger attempts = new AtomicInteger();
        AtomicInteger handled = new AtomicInteger();
        installContext(Map.of("cancel", failure -> {
            cancellation.get().fail(new CancellationException("sibling stopped"));
            return retry;
        }), Map.of("handle", failure -> {
            handled.incrementAndGet();
            return FailureResolution.CONTINUE_PROCESS;
        }));
        ExecutionCancellation.State state = new ExecutionCancellation.State(executors.parallel(), Duration.ofSeconds(1),
                new ParallelExecutor.CoordinationDomain());
        cancellation.set(state);
        EffectiveInvocationPolicy policy =
                EffectiveInvocationPolicy.of(0L, 0L, 3, 0L, 1.0, 0L, RetryJitter.NONE, "cancel", "handle");

        try (ExecutionCancellation.Scope ignored = ExecutionCancellation.bind(state)) {
            assertThatThrownBy(() -> ActionExecutor.call("cancelled-retry", () -> {
                attempts.incrementAndGet();
                throw new IllegalStateException("retryable failure");
            }, policy))
                .isInstanceOf(CancellationException.class);
        }
        assertThat(attempts).hasValue(1);
        assertThat(handled).hasValue(0);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void scriptCancellationCannotRetryContinueOrCommit(boolean classified) {
        installContext();
        for (long attemptTimeout : new long[] {0L, 5_000L}) {
            AtomicInteger attempts = new AtomicInteger();
            AtomicInteger commits = new AtomicInteger();
            CancellationException cancellation = new CancellationException("cancel");
            ScriptExecutor provider = new ScriptExecutor() {
                @Override
                public String language() {
                    return "cancel-test";
                }

                @Override
                public void validate(ScriptProgramSpec spec) {}

                @Override
                public ScriptProgram compile(ScriptProgramSpec spec) {
                    return this::language;
                }

                @Override
                public Object evaluate(ScriptProgram script, Map<String, ?> context) {
                    attempts.incrementAndGet();
                    if (classified) {
                        throw new ScriptException(ScriptException.Kind.CANCELLED, "cancel", cancellation);
                    }
                    throw cancellation;
                }
            };
            ScriptExecutorRegistry registry = ScriptExecutorRegistry.from(List.of(provider));
            ScriptProgram program =
                    provider.compile(new ScriptProgramSpec(provider.language(), "cancel", List.of(), null));
            EffectiveInvocationPolicy policy =
                    EffectiveInvocationPolicy.of(0L, attemptTimeout, 3, 0L, 1.0, 0L, RetryJitter.NONE, "always",
                            "continue");
            assertThatThrownBy(() -> ActionExecutor.callAndCommit("cancelled-script", () -> registry.evaluate(program,
                    Map.of()), policy, value -> commits.incrementAndGet()))
                .isInstanceOfSatisfying(CompileFlowException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(ErrorCode.CF_EXEC_007));
            assertThat(attempts).hasValue(1);
            assertThat(commits).hasValue(0);
            assertThat(Thread.currentThread().isInterrupted()).isFalse();
        }
    }

    @Test
    void timeoutEnforcementUsesAWorker() throws Exception {
        installContext();
        assertThat(ActionExecutor.call("timed", Thread::currentThread, attemptTimeoutPolicy(5000)))
            .isNotSameAs(Thread.currentThread());
    }

    @Test
    void saturationRejectsWithoutExecutingTheActionOnTheCaller() throws Exception {
        installContext();
        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        executors
            .action()
            .execute(() -> await(workerStarted, releaseWorker));
        assertThat(workerStarted.await(5, TimeUnit.SECONDS)).isTrue();
        executors.action().execute(() -> {});
        AtomicBoolean actionRan = new AtomicBoolean();

        Throwable failure = catchThrowable(() -> ActionExecutor.call("saturated",
                () -> actionRan.compareAndSet(false, true), attemptTimeoutPolicy(100)));

        assertThat(failure)
            .isInstanceOf(CompileFlowException.class)
            .extracting(value -> ((CompileFlowException) value).getErrorCode())
            .isEqualTo(ErrorCode.CF_EXEC_005);
        assertThat(failure).hasRootCauseInstanceOf(RejectedExecutionException.class);

        assertThat(actionRan).isFalse();
        releaseWorker.countDown();
    }

    @Test
    void timeoutIncludesTimeWaitingForActionCapacity() throws Exception {
        installContext();
        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        executors
            .action()
            .execute(() -> await(workerStarted, releaseWorker));
        assertThat(workerStarted.await(5, TimeUnit.SECONDS)).isTrue();
        AtomicBoolean actionRan = new AtomicBoolean();

        Throwable failure = catchThrowable(() -> ActionExecutor.call("queued",
                () -> actionRan.compareAndSet(false, true), attemptTimeoutPolicy(50)));

        assertThat(failure)
            .isInstanceOf(CompileFlowException.class)
            .extracting(value -> ((CompileFlowException) value).getErrorCode())
            .isEqualTo(ErrorCode.CF_EXEC_004);
        assertThat(failure).hasRootCauseInstanceOf(TimeoutException.class);

        releaseWorker.countDown();
        assertThat(actionRan).isFalse();
    }

    @Test
    void callerInterruptionCancelsTheActionAndPropagatesImmediately() throws Exception {
        installContext();
        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        executors
            .action()
            .execute(() -> await(workerStarted, releaseWorker));
        assertThat(workerStarted.await(5, TimeUnit.SECONDS)).isTrue();
        Thread.currentThread().interrupt();

        assertThatThrownBy(() -> ActionExecutor.call("interrupted", () -> true, attemptTimeoutPolicy(1000)))
            .isInstanceOf(InterruptedException.class);
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
        releaseWorker.countDown();
    }

    @Test
    void interruptionDuringRetryBackoffIsPreservedAndPropagated() throws Exception {
        installContext();
        EngineExecutionContext context = EngineExecutionContextHolder.requireCurrent();
        CountDownLatch firstAttempt = new CountDownLatch(1);
        AtomicInteger attempts = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean interrupted = new AtomicBoolean();
        EffectiveInvocationPolicy retrying =
                EffectiveInvocationPolicy.of(0L, 0, 2, 30000, 1.0, 30000, RetryJitter.NONE, "always", "propagate");
        Thread caller = new Thread(() -> {
            EngineExecutionContextHolder.set(context);
            try {
                failure.set(catchThrowable(() -> ActionExecutor.call("retrying", () -> {
                    attempts.incrementAndGet();
                    firstAttempt.countDown();
                    throw new IllegalStateException("retry");
                }, retrying)));
            } finally {
                interrupted.set(Thread.currentThread().isInterrupted());
                EngineExecutionContextHolder.clear();
            }
        }, "action-retry-backoff-test");
        caller.setDaemon(true);
        caller.start();
        try {
            assertThat(firstAttempt.await(5, TimeUnit.SECONDS)).as("first action attempt entered").isTrue();
            boolean waitingInBackoff = false;
            long startedAt = System.nanoTime();
            while (caller.isAlive() && System.nanoTime() - startedAt < TimeUnit.SECONDS.toNanos(5)) {
                if (caller.getState() == Thread.State.TIMED_WAITING
                        && java.util.Arrays
                            .stream(caller.getStackTrace())
                            .anyMatch(frame -> frame.getClassName().equals(ActionExecutor.class.getName())
                                    && frame.getMethodName().equals("pauseBeforeRetry"))) {
                    waitingInBackoff = true;
                    break;
                }
                TimeUnit.MILLISECONDS.sleep(10);
            }
            assertThat(waitingInBackoff)
                .as("caller entered retry backoff; state=%s, stack=%s, failure=%s", caller.getState(),
                        java.util.Arrays.toString(caller.getStackTrace()), failure.get())
                .isTrue();
        } finally {
            caller.interrupt();
            caller.join(5000);
            assertThat(caller.isAlive()).as("retry caller terminated after interruption").isFalse();
        }
        assertThat(attempts).hasValue(1);
        assertThat(failure.get()).isInstanceOf(InterruptedException.class);
        assertThat(interrupted).isTrue();
    }

    @Test
    void fatalErrorWithoutTimeoutIsNotRetriedOrHandled() {
        installContext();
        AssertionError fatal = new AssertionError("fatal action");
        AtomicInteger attempts = new AtomicInteger();
        EffectiveInvocationPolicy policy =
                EffectiveInvocationPolicy.of(0L, 0, 4, 0, 1.0, 0, RetryJitter.NONE, "always", "continue");

        assertThatThrownBy(() -> ActionExecutor.call("fatal", () -> {
            attempts.incrementAndGet();
            throw fatal;
        }, policy)).isSameAs(fatal);
        assertThat(attempts).hasValue(1);
    }

    @Test
    void fatalErrorFromTimedWorkerIsPropagated() {
        installContext();
        AssertionError fatal = new AssertionError("fatal timed action");

        assertThatThrownBy(() -> ActionExecutor.call("fatal-timed", () -> {
            throw fatal;
        }, attemptTimeoutPolicy(1000))).isSameAs(fatal);
    }

    @Test
    void rejectsMissingPoliciesBeforeTheActionCanRun() {
        installContext();
        AtomicBoolean actionRan = new AtomicBoolean();
        EffectiveInvocationPolicy customPolicies =
                EffectiveInvocationPolicy.of(0L, 0, 2, 0, 1.0, 0, RetryJitter.NONE, "custom-retry", "custom-failure");

        assertThatThrownBy(() -> ActionExecutor.call("invalid", () -> {
            actionRan.set(true);
            return "done";
        }, customPolicies))
            .isInstanceOf(CompileFlowException.ConfigurationException.class)
            .extracting(failure -> ((CompileFlowException) failure).getErrorCode())
            .isEqualTo(ErrorCode.CF_CONFIG_003);
        assertThat(actionRan).isFalse();
    }

    @Test
    void rejectsMissingFailureHandlerBeforeTheActionCanRun() {
        installContext();
        AtomicBoolean actionRan = new AtomicBoolean();
        EffectiveInvocationPolicy customPolicies =
                EffectiveInvocationPolicy.of(0L, 0, 1, 0, 1.0, 0, RetryJitter.NONE, "never", "custom-failure");

        assertThatThrownBy(() -> ActionExecutor.call("invalid", () -> {
            actionRan.set(true);
            return "done";
        }, customPolicies))
            .isInstanceOf(CompileFlowException.ConfigurationException.class)
            .extracting(failure -> ((CompileFlowException) failure).getErrorCode())
            .isEqualTo(ErrorCode.CF_CONFIG_003);
        assertThat(actionRan).isFalse();
    }

    @Test
    void resolvesNamedPoliciesFromTheExecutionConfiguration() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        installContext(Map.of("custom-retry", failure -> true),
                Map.of("custom-failure", context -> FailureResolution.CONTINUE_PROCESS));
        EffectiveInvocationPolicy customPolicies =
                EffectiveInvocationPolicy.of(0L, 0, 2, 0, 1.0, 0, RetryJitter.NONE, "custom-retry", "custom-failure");

        Object result = ActionExecutor.call("custom", () -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("retry me");
        }, customPolicies);

        assertThat(result).isNull();
        assertThat(attempts).hasValue(2);
    }

    @Test
    void continuedFailureDoesNotLogTheExtensionException() throws Exception {
        installContext();
        String secret = "secret-DO-NOT-LOG-12345";
        EffectiveInvocationPolicy continuing =
                EffectiveInvocationPolicy.of(0L, 0, 1, 0, 1.0, 0, RetryJitter.NONE, "never", "continue");
        Logger logger = (Logger) LoggerFactory.getLogger(ActionExecutor.class);

        synchronized (ActionExecutor.class) {
            Level previousLevel = logger.getLevel();
            ListAppender<ILoggingEvent> appender = new ListAppender<>();
            appender.start();
            logger.addAppender(appender);
            logger.setLevel(Level.WARN);
            try {
                ActionExecutor.run("redacted", () -> {
                    throw new IllegalStateException(secret);
                }, continuing);

                assertThat(appender.list)
                    .extracting(ILoggingEvent::getFormattedMessage)
                    .allMatch(message -> !message.contains(secret))
                    .anyMatch(message -> message.contains(IllegalStateException.class.getName()));
                assertThat(appender.list).extracting(ILoggingEvent::getThrowableProxy).containsOnlyNulls();
            } finally {
                logger.detachAppender(appender);
                logger.setLevel(previousLevel);
                appender.stop();
            }
        }
    }

    @Test
    void rejectsANullCustomFailureResolution() {
        installContext(Map.of(), Map.of("invalid-failure", context -> null));
        EffectiveInvocationPolicy customPolicies =
                EffectiveInvocationPolicy.of(0L, 0, 1, 0, 1.0, 0, RetryJitter.NONE, "never", "invalid-failure");

        assertThatThrownBy(() -> ActionExecutor.call("custom", () -> {
            throw new IllegalStateException("failed");
        }, customPolicies))
            .isInstanceOf(CompileFlowException.ConfigurationException.class)
            .extracting(failure -> ((CompileFlowException) failure).getErrorCode())
            .isEqualTo(ErrorCode.CF_CONFIG_003);
    }

    @Test
    void preservesAnExplicitCompileFlowFailureAfterRetriesAreExhausted() {
        installContext();
        CompileFlowException expected = new CompileFlowException(ErrorCode.CF_EXEC_008, "declined");

        assertThatThrownBy(() -> ActionExecutor.call("typed", () -> {
            throw expected;
        }, attemptTimeoutPolicy(0))).isSameAs(expected);
    }

    @Test
    void propagatesDirectActionInterruptionWithoutRetryOrFailureHandling() {
        installContext();
        AtomicInteger attempts = new AtomicInteger();
        EffectiveInvocationPolicy retrying =
                EffectiveInvocationPolicy.of(0L, 0, 4, 0, 1.0, 0, RetryJitter.NONE, "always", "continue");

        assertThatThrownBy(() -> ActionExecutor.call("interrupted", () -> {
            attempts.incrementAndGet();
            throw new InterruptedException("stop");
        }, retrying))
            .isInstanceOf(InterruptedException.class);
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
        assertThat(attempts).hasValue(1);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void timedWorkerInterruptionDoesNotInterruptCallerOrRetry(boolean overallTimeoutOnly) {
        installContext();
        Thread caller = Thread.currentThread();
        AtomicInteger attempts = new AtomicInteger();
        AtomicReference<Thread> worker = new AtomicReference<>();
        InterruptedException interrupted = new InterruptedException("worker stopped");
        EffectiveInvocationPolicy retrying = EffectiveInvocationPolicy.of(overallTimeoutOnly ? 1000L : 0L,
                overallTimeoutOnly ? 0L : 1000L, 4, 0, 1.0, 0, RetryJitter.NONE, "always", "continue");

        assertThatThrownBy(() -> ActionExecutor.call("worker-interrupted", () -> {
            worker.set(Thread.currentThread());
            attempts.incrementAndGet();
            throw interrupted;
        }, retrying))
            .isInstanceOfSatisfying(CompileFlowException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(ErrorCode.CF_EXEC_007))
            .hasCause(interrupted);
        assertThat(worker.get()).isNotSameAs(caller);
        assertThat(attempts).hasValue(1);
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(longs = {0, 1000})
    void propagatesClassifiedCancellationWithoutRetryOrFailureHandling(long attemptTimeoutMs) {
        installContext();
        AtomicInteger attempts = new AtomicInteger();
        ScriptException cancellation = new ScriptException(ScriptException.Kind.CANCELLED, "stop");
        EffectiveInvocationPolicy retrying =
                EffectiveInvocationPolicy.of(0L, attemptTimeoutMs, 4, 0, 1.0, 0, RetryJitter.NONE, "always", "continue");

        assertThatThrownBy(() -> ActionExecutor.call("cancelled-script", () -> {
            attempts.incrementAndGet();
            throw cancellation;
        }, retrying)).isSameAs(cancellation);
        assertThat(attempts).hasValue(1);
        assertThat(Thread.currentThread().isInterrupted()).isFalse();
    }

    @Test
    void timedOutAttemptStopsBeforeRetryStarts() throws Exception {
        installContext(Duration.ofSeconds(1));
        AtomicInteger attempts = new AtomicInteger();
        AtomicInteger activeAttempts = new AtomicInteger();
        AtomicInteger maxActiveAttempts = new AtomicInteger();
        EffectiveInvocationPolicy retrying =
                EffectiveInvocationPolicy.of(0L, 30, 2, 0, 1.0, 0, RetryJitter.NONE, "always", "propagate");

        String result = ActionExecutor.call("timeout-retry", () -> {
            int attempt = attempts.incrementAndGet();
            int active = activeAttempts.incrementAndGet();
            maxActiveAttempts.accumulateAndGet(active, Math::max);
            try {
                if (attempt == 1) {
                    Thread.sleep(TimeUnit.SECONDS.toMillis(5));
                }
                return "done";
            } finally {
                activeAttempts.decrementAndGet();
            }
        }, retrying);

        assertThat(result).isEqualTo("done");
        assertThat(attempts).hasValue(2);
        assertThat(maxActiveAttempts).hasValue(1);
        assertThat(activeAttempts).hasValue(0);
    }

    @Test
    void timeoutAfterNormalInvocationReturnNeverRedispatchesBusiness() throws Exception {
        installContext(Duration.ofSeconds(1));
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> committed = new AtomicReference<>("fallback");
        EffectiveInvocationPolicy policy =
                EffectiveInvocationPolicy.of(0L, 150, 3, 0, 1.0, 0, RetryJitter.NONE, "always", "continue");

        ActionExecutor.callAndCommit("mapping-timeout", progress -> {
            progress.beginInvocation();
            calls.incrementAndGet();
            progress.invocationReturned();
            try {
                Thread.sleep(TimeUnit.SECONDS.toMillis(5));
            } catch (InterruptedException expected) {
                return "late";
            }
            return "late";
        }, policy, committed::set);

        assertThat(calls).hasValue(1);
        assertThat(committed).hasValue("fallback");
    }

    @Test
    void continuedTimeoutPreservesFallbackWithoutCommittingLateResult() throws Exception {
        installContext(Duration.ofSeconds(1));
        AtomicReference<String> committed = new AtomicReference<>("initial");
        EffectiveInvocationPolicy continuing =
                EffectiveInvocationPolicy.of(0L, 20, 1, 0, 1.0, 0, RetryJitter.NONE, "never", "continue");

        ActionExecutor.callAndCommit("timeout-output", () -> {
            try {
                Thread.sleep(TimeUnit.SECONDS.toMillis(5));
            } catch (InterruptedException ignored) {
                return "late";
            }
            return "unexpected";
        }, continuing, committed::set);

        assertThat(committed).hasValue("initial");
    }

    @Test
    void actionIgnoringCancellationFailsClosedWithoutRetry() {
        installContext(Duration.ofMillis(40));
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger attempts = new AtomicInteger();
        EffectiveInvocationPolicy retrying =
                EffectiveInvocationPolicy.of(0L, 20, 4, 0, 1.0, 0, RetryJitter.NONE, "always", "propagate");

        try {
            assertThatThrownBy(() -> ActionExecutor.call("ignores-cancellation", () -> {
                attempts.incrementAndGet();
                while (release.getCount() > 0L) {
                    try {
                        release.await();
                    } catch (InterruptedException ignored) {
                        // Deliberately model a non-cooperative
                        // action.
                    }
                }
                return "too late";
            }, retrying))
                .isInstanceOf(CompileFlowException.class)
                .extracting(value -> ((CompileFlowException) value).getErrorCode())
                .isEqualTo(ErrorCode.CF_EXEC_007);
        } finally {
            release.countDown();
        }
        assertThat(attempts).hasValue(1);
    }

    @Test
    void invocationDeadlineIncludesContextCaptureBeforeDispatch() throws Exception {
        ProcessExecutorConfig config = ProcessExecutorConfig
            .builder()
            .runtimeLoadMaxConcurrency(1)
            .actionTimeoutMaxConcurrency(1)
            .actionTimeoutMaxPending(1)
            .build();
        installContext(Map.of(), Map.of(), true, config, () -> {
            // Bounded computation on this thread, with no sleep, lock, or external dependency.
            // Scheduling may lengthen elapsed wall time; it does not make the expired budget fresh.
            long startedAt = System.nanoTime();
            while (System.nanoTime() - startedAt < TimeUnit.MILLISECONDS.toNanos(250)) {
                Thread.onSpinWait();
            }
            return () -> () -> {};
        });
        executors
            .action()
            .submit(() -> {})
            .get(5, TimeUnit.SECONDS);
        AtomicInteger attempts = new AtomicInteger();
        EffectiveInvocationPolicy bounded =
                EffectiveInvocationPolicy.of(100, 0, 3, 0, 1.0, 0, RetryJitter.NONE, "always", "propagate");

        Throwable failure =
                catchThrowable(() -> ActionExecutor.call("capture-deadline", attempts::incrementAndGet, bounded));

        assertThat(attempts).as("expired invocation must not enter application code").hasValue(0);
        assertThat(failure)
            .isInstanceOf(CompileFlowException.class)
            .extracting(value -> ((CompileFlowException) value).getErrorCode())
            .isEqualTo(ErrorCode.CF_EXEC_004);
    }

    @Test
    void invocationDeadlineIncludesContextOpenBeforeApplicationEntry() throws Exception {
        // A completed warmup Future need not have returned its worker to the direct-handoff queue.
        // This test isolates deadline enforcement rather than fail-fast admission.
        ProcessExecutorConfig config = ProcessExecutorConfig
            .builder()
            .actionTimeoutMaxConcurrency(1)
            .actionTimeoutMaxPending(1)
            .actionTimeoutCancellationGracePeriod(Duration.ofSeconds(2))
            .build();
        AtomicInteger opened = new AtomicInteger();
        AtomicInteger closed = new AtomicInteger();
        installContext(Map.of(), Map.of(), true, config, () -> () -> {
            opened.incrementAndGet();
            performBoundedComputation(250);
            // Isolate the deadline guard from the interrupt guard at the business entry.
            Thread.interrupted();
            return closed::incrementAndGet;
        });
        executors
            .action()
            .submit(() -> {})
            .get(5, TimeUnit.SECONDS);
        AtomicInteger attempts = new AtomicInteger();
        EffectiveInvocationPolicy bounded =
                EffectiveInvocationPolicy.of(100, 0, 3, 0, 1.0, 0, RetryJitter.NONE, "always", "propagate");

        Throwable failure =
                catchThrowable(() -> ActionExecutor.call("open-deadline", attempts::incrementAndGet, bounded));

        assertThat(opened).hasValue(1);
        assertThat(closed).hasValue(1);
        assertThat(attempts).as("expired context installation must not enter application code").hasValue(0);
        assertThat(failure)
            .isInstanceOf(CompileFlowException.class)
            .extracting(value -> ((CompileFlowException) value).getErrorCode())
            .isEqualTo(ErrorCode.CF_EXEC_004);
    }

    @Test
    void contextCaptureReducesTheRemainingInvocationWaitBudget() throws Exception {
        ProcessExecutorConfig config = ProcessExecutorConfig
            .builder()
            .actionTimeoutMaxConcurrency(1)
            .actionTimeoutMaxPending(1)
            .actionTimeoutCancellationGracePeriod(Duration.ofSeconds(2))
            .build();
        AtomicInteger retries = new AtomicInteger();
        installContext(Map.of("count", failure -> {
            retries.incrementAndGet();
            return true;
        }), Map.of(), true, config, () -> {
            performBoundedComputation(250);
            return () -> () -> {};
        });
        executors
            .action()
            .submit(() -> {})
            .get(5, TimeUnit.SECONDS);
        AtomicReference<String> committed = new AtomicReference<>("initial");
        EffectiveInvocationPolicy bounded =
                EffectiveInvocationPolicy.of(400, 300, 3, 0, 1.0, 0, RetryJitter.NONE, "count", "propagate");

        Throwable failure =
                catchThrowable(() -> ActionExecutor.callAndCommit("remaining-wait", () -> {
            performBoundedComputation(250);
            return "late";
        }, bounded, committed::set));

        assertThat(failure)
            .isInstanceOf(CompileFlowException.class)
            .extracting(value -> ((CompileFlowException) value).getErrorCode())
            .isEqualTo(ErrorCode.CF_EXEC_004);
        assertThat(committed).hasValue("initial");
        assertThat(retries).as("the reduced overall budget must not be classified as a retryable attempt timeout").hasValue(
                0);
    }

    @Test
    void attemptOnlyTimeoutRetainsItsBudgetAfterContextCapture() throws Exception {
        ProcessExecutorConfig config =
                ProcessExecutorConfig.builder().actionTimeoutMaxConcurrency(1).actionTimeoutMaxPending(1).build();
        installContext(Map.of(), Map.of(), true, config, () -> {
            performBoundedComputation(250);
            return () -> () -> {};
        });
        executors
            .action()
            .submit(() -> {})
            .get(5, TimeUnit.SECONDS);
        AtomicInteger attempts = new AtomicInteger();

        Integer result =
                ActionExecutor.call("attempt-only-capture", attempts::incrementAndGet, attemptTimeoutPolicy(100));

        assertThat(result).isEqualTo(1);
        assertThat(attempts).hasValue(1);
    }

    @Test
    void invocationDeadlineIncludesQueuedTimeWithoutRunningExpiredAction() throws Exception {
        installContext();
        CountDownLatch workerStarted = new CountDownLatch(1);
        CountDownLatch releaseWorker = new CountDownLatch(1);
        executors
            .action()
            .execute(() -> await(workerStarted, releaseWorker));
        AtomicInteger attempts = new AtomicInteger();
        EffectiveInvocationPolicy bounded =
                EffectiveInvocationPolicy.of(50, 0, 3, 0, 1.0, 0, RetryJitter.NONE, "always", "propagate");
        Throwable failure;
        try {
            assertThat(workerStarted.await(5, TimeUnit.SECONDS)).isTrue();
            failure = catchThrowable(() -> ActionExecutor.call("queued-invocation", attempts::incrementAndGet, bounded));
        } finally {
            releaseWorker.countDown();
        }
        executors
            .action()
            .submit(() -> {})
            .get(5, TimeUnit.SECONDS);

        assertThat(failure)
            .isInstanceOf(CompileFlowException.class)
            .extracting(value -> ((CompileFlowException) value).getErrorCode())
            .isEqualTo(ErrorCode.CF_EXEC_004);
        assertThat(attempts).as("expired queued work must remain unexecuted after capacity is released").hasValue(0);
    }

    @Test
    void invocationDeadlineExpiredDuringCancellationDrainSkipsRetryPolicy() throws Exception {
        AtomicInteger retries = new AtomicInteger();
        installContext(Map.of("count", failure -> {
            retries.incrementAndGet();
            return true;
        }), Map.of(), Duration.ofSeconds(2));
        executors
            .action()
            .submit(() -> {})
            .get(5, TimeUnit.SECONDS);
        AtomicInteger attempts = new AtomicInteger();
        EffectiveInvocationPolicy bounded =
                EffectiveInvocationPolicy.of(300, 50, 3, 0, 1.0, 0, RetryJitter.NONE, "count", "propagate");

        Throwable failure = catchThrowable(() -> ActionExecutor.call("deadline-during-drain", () -> {
            attempts.incrementAndGet();
            try {
                new CountDownLatch(1).await(5, TimeUnit.SECONDS);
                return "unexpected";
            } finally {
                performBoundedComputation(400);
            }
        }, bounded));

        assertThat(failure)
            .isInstanceOf(CompileFlowException.class)
            .extracting(value -> ((CompileFlowException) value).getErrorCode())
            .isEqualTo(ErrorCode.CF_EXEC_004);
        assertThat(attempts).hasValue(1);
        assertThat(retries).as("an exhausted invocation budget must skip RetryPolicy after worker cleanup").hasValue(0);
    }

    @Test
    void invocationTimeoutExpiresDuringBackoffWithoutStartingAnotherAttempt() {
        installContext();
        AtomicInteger attempts = new AtomicInteger();
        EffectiveInvocationPolicy bounded =
                EffectiveInvocationPolicy.of(50, 0, 4, 200, 1.0, 200, RetryJitter.NONE, "always", "propagate");

        Throwable failure = catchThrowable(() -> ActionExecutor.call("overall-backoff", () -> {
            attempts.incrementAndGet();
            throw new IllegalStateException("retry");
        }, bounded));

        assertThat(failure)
            .isInstanceOf(CompileFlowException.class)
            .extracting(value -> ((CompileFlowException) value).getErrorCode())
            .isEqualTo(ErrorCode.CF_EXEC_004);
        assertThat(attempts).hasValue(1);
    }

    @Test
    void remainingInvocationBudgetCapsTheNextAttempt() throws Exception {
        installContext(Duration.ofSeconds(1));
        executors
            .action()
            .submit(() -> {})
            .get(5, TimeUnit.SECONDS);
        AtomicInteger attempts = new AtomicInteger();
        // Fixed backoff consumes half the invocation budget, leaving less than the next attempt's
        // own timeout. Do not depend on a timed worker completing within a 40 ms scheduling margin.
        EffectiveInvocationPolicy bounded =
                EffectiveInvocationPolicy.of(2000, 1500, 3, 1000, 1.0, 1000, RetryJitter.NONE, "always", "propagate");

        Throwable failure = catchThrowable(() -> ActionExecutor.call("overall-cap", () -> {
            if (attempts.incrementAndGet() == 1) {
                throw new IllegalStateException("retry");
            }
            Thread.sleep(TimeUnit.SECONDS.toMillis(5));
            return "late";
        }, bounded));

        assertThat(failure)
            .isInstanceOf(CompileFlowException.class)
            .extracting(value -> ((CompileFlowException) value).getErrorCode())
            .isEqualTo(ErrorCode.CF_EXEC_004);
        assertThat(failure.getCause())
            .isInstanceOf(TimeoutException.class)
            .hasMessage("Action invocation exceeded timeout of 2000 ms");
        assertThat(attempts).hasValue(2);
    }

    @Test
    void invocationTimeoutUsesFailureHandlerWithoutRetrying() throws Exception {
        installContext(Duration.ofSeconds(1));
        AtomicInteger attempts = new AtomicInteger();
        EffectiveInvocationPolicy bounded =
                EffectiveInvocationPolicy.of(30, 30, 4, 0, 1.0, 0, RetryJitter.NONE, "always", "continue");

        Object result = ActionExecutor.call("overall-continue", () -> {
            attempts.incrementAndGet();
            Thread.sleep(TimeUnit.SECONDS.toMillis(5));
            return "late";
        }, bounded);

        assertThat(result).isNull();
        assertThat(attempts).hasValue(1);
    }

    @Test
    void keepsOneInvocationKeyAcrossRetriesAndExposesAttemptNumbers() throws Exception {
        installContext();
        AtomicInteger calls = new AtomicInteger();
        List<ActionExecutionContext> observed = new ArrayList<>();
        EffectiveInvocationPolicy retrying =
                EffectiveInvocationPolicy.of(0L, 0, 2, 0, 1.0, 0, RetryJitter.FULL, "always", "propagate");

        String result = ActionExecutor.call("retry-node", () -> {
            observed.add(ActionExecutionContext.current());
            if (calls.incrementAndGet() == 1) {
                throw new IllegalStateException("retry");
            }
            return "done";
        }, retrying);

        assertThat(result).isEqualTo("done");
        assertThat(observed).hasSize(2);
        assertThat(observed).extracting(ActionExecutionContext::getAttemptNumber).containsExactly(1, 2);
        assertThat(observed)
            .extracting(ActionExecutionContext::getInvocationKey)
            .containsOnly(observed.get(0).getInvocationKey());
        assertThat(observed.get(0).getProcessInvocationId()).isEqualTo("action-test-invocation");
        assertThat(observed.get(0).getNamespace()).isEqualTo("default");
        assertThat(observed.get(0).getProcessCode()).isEqualTo("action.test");
        assertThat(observed.get(0).getModelType()).isEqualTo(ProcessModelType.TBBPM);
        assertThat(observed.get(0).getSourceDigest()).isEqualTo(SOURCE_DIGEST);
        assertThat(ActionExecutionContext.currentOptional()).isEmpty();
    }

    @Test
    void allocatesDistinctKeysForRepeatedInvocationsOfTheSameNode() throws Exception {
        installContext();
        AtomicReference<ActionExecutionContext> first = new AtomicReference<>();
        AtomicReference<ActionExecutionContext> second = new AtomicReference<>();

        ActionExecutor.run("loop-node", () -> first.set(ActionExecutionContext.current()),
                EffectiveInvocationPolicy.defaults());
        ActionExecutor.run("loop-node", () -> second.set(ActionExecutionContext.current()),
                EffectiveInvocationPolicy.defaults());

        assertThat(first.get().getInvocationOrdinal()).isEqualTo(1L);
        assertThat(second.get().getInvocationOrdinal()).isEqualTo(2L);
        assertThat(first.get().getInvocationKey()).isNotEqualTo(second.get().getInvocationKey());
    }

    @ParameterizedTest
    @ValueSource(longs = {0L, 5000L})
    void retriesAndTerminalFailureReuseTheKeyReadByTheAction(long attemptTimeoutMs) {
        AtomicReference<FailureContext> terminal = new AtomicReference<>();
        installContext(Map.of(), Map.of("record", context -> {
            terminal.set(context);
            return FailureResolution.FAIL_PROCESS;
        }));
        EffectiveInvocationPolicy policy =
                EffectiveInvocationPolicy.of(0L, attemptTimeoutMs, 3, 0, 1.0, 0, RetryJitter.NONE, "always", "record");
        List<String> keys = new ArrayList<>();
        List<ActionExecutionContext> attempts = new ArrayList<>();

        Throwable failure = catchThrowable(() -> ActionExecutor.run("payment", () -> {
            ActionExecutionContext action = ActionExecutionContext.current();
            attempts.add(action);
            keys.add(action.getInvocationKey());
            throw new IllegalStateException("retry");
        }, policy));

        assertThat(failure).isInstanceOf(CompileFlowException.class).hasRootCauseMessage("retry");
        assertThat(attempts).extracting(ActionExecutionContext::getAttemptNumber).containsExactly(1, 2, 3);
        assertThat(attempts).extracting(ActionExecutionContext::getInvocationOrdinal).containsOnly(1L);
        assertThat(keys)
            .hasSize(3)
            .allSatisfy(key -> assertThat(key).isSameAs(keys.get(0)));
        assertThat(terminal.get().getActionExecution()).isSameAs(attempts.get(2));
        assertThat(terminal.get().getInvocationKey()).isSameAs(keys.get(0));
        assertThat(((CompileFlowException) failure).getContext())
            .containsEntry("attempts", 3)
            .containsEntry("invocationKey", keys.get(0));
        assertThat(ActionExecutionContext.currentOptional()).isEmpty();
    }

    @Test
    void scopesInvocationKeysToTheExactProcessArtifact() {
        String first = new ActionExecutionContext("logical-process-invocation", "default", "order.process",
                ProcessModelType.TBBPM, SOURCE_DIGEST, "charge", 1L, 1)
            .getInvocationKey();
        String replay = new ActionExecutionContext("logical-process-invocation", "default", "order.process",
                ProcessModelType.TBBPM, SOURCE_DIGEST, "charge", 1L, 2)
            .getInvocationKey();
        String changedSource = new ActionExecutionContext("logical-process-invocation", "default", "order.process",
                ProcessModelType.TBBPM, OTHER_SOURCE_DIGEST, "charge", 1L, 1)
            .getInvocationKey();

        assertThat(replay).isEqualTo(first);
        assertThat(changedSource).isNotEqualTo(first);
        assertThat(first).startsWith("cfai_");
    }

    @Test
    void rejectsIncompleteInvocationKeyIdentity() {
        assertThatThrownBy(() -> new ActionExecutionContext("logical-process-invocation", "default", "order.process",
                ProcessModelType.TBBPM, null, "charge", 1L, 1))
            .isInstanceOf(NullPointerException.class)
            .hasMessageContaining("sourceDigest");
        assertThatThrownBy(() -> new ActionExecutionContext("logical-process-invocation", "default", "order.process",
                ProcessModelType.TBBPM, SOURCE_DIGEST, "charge", 0L, 1))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("invocationOrdinal");
    }

    @Test
    void directScopeRejectsExecutionWithoutAnEngineContext() {
        assertThatThrownBy(() -> ActionExecutor.open("orphan-action"))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("engine execution context");
    }

    @Test
    void policyPathRejectsExecutionBeforeRuntimeIdentityIsRecorded() {
        installContext(false);

        assertThatThrownBy(() -> ActionExecutor.run("unresolved-action", () -> {}, attemptTimeoutPolicy(0)))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("runtime source digest");
    }

    @Test
    void exposesActionContextInsideTheTimedWorker() throws Exception {
        installContext();
        AtomicReference<ActionExecutionContext> observed = new AtomicReference<>();

        String result = ActionExecutor.call("timed-context", () -> {
            observed.set(ActionExecutionContext.current());
            return "done";
        }, attemptTimeoutPolicy(1000));

        assertThat(result).isEqualTo("done");
        assertThat(observed.get().getNodeId()).isEqualTo("timed-context");
        assertThat(observed.get().getAttemptNumber()).isEqualTo(1);
        assertThat(ActionExecutionContext.currentOptional()).isEmpty();
    }

    @Test
    void directScopeExposesExactIdentityAndRestoresThePreviousContext() {
        installContext();
        ActionExecutionContext observed;
        ActionExecutor.ActionScope scope = ActionExecutor.open("direct-node");

        try (scope) {
            observed = ActionExecutionContext.current();
        }

        assertThat(observed.getProcessInvocationId()).isEqualTo("action-test-invocation");
        assertThat(observed.getProcessCode()).isEqualTo("action.test");
        assertThat(observed.getModelType()).isEqualTo(ProcessModelType.TBBPM);
        assertThat(observed.getSourceDigest()).isEqualTo(SOURCE_DIGEST);
        assertThat(observed.getNodeId()).isEqualTo("direct-node");
        assertThat(observed.getInvocationOrdinal()).isEqualTo(1L);
        assertThat(observed.getAttemptNumber()).isEqualTo(1);
        assertThat(observed.getInvocationKey()).startsWith("cfai_");
        assertThat(ActionExecutionContext.currentOptional()).isEmpty();
    }

    @Test
    void directScopeNormalizesFailuresAndAlwaysCleansUpContext() {
        installContext();
        ActionExecutor.ActionScope scope = ActionExecutor.open("direct-failure");

        Throwable failure = catchThrowable(() -> {
            try (scope) {
                throw new IllegalStateException("planned direct failure");
            } catch (Exception actionFailure) {
                throw scope.failure(actionFailure);
            }
        });

        assertThat(failure)
            .isInstanceOf(CompileFlowException.class)
            .hasRootCauseInstanceOf(IllegalStateException.class)
            .hasRootCauseMessage("planned direct failure");
        assertThat(((CompileFlowException) failure).getErrorCode()).isEqualTo(ErrorCode.CF_EXEC_001);
        assertThat(((CompileFlowException) failure).getContext())
            .containsEntry("nodeId", "direct-failure")
            .containsEntry("attempts", 1);
        assertThat(ActionExecutionContext.currentOptional()).isEmpty();
    }

    @Test
    void directScopeHandlesFailuresOnlyAfterRestoringContext() {
        installContext();
        ActionExecutor.ActionScope scope = ActionExecutor.open("direct-order");
        IllegalStateException actionFailure = new IllegalStateException("planned");

        try {
            assertThatThrownBy(() -> scope.failure(actionFailure))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("must close")
                .hasCause(actionFailure);
        } finally {
            scope.close();
        }
        assertThat(ActionExecutionContext.currentOptional()).isEmpty();
    }

    @Test
    void directScopePreservesInterruption() {
        installContext();
        ActionExecutor.ActionScope scope = ActionExecutor.open("direct-interruption");

        Throwable failure = catchThrowable(() -> {
            try (scope) {
                throw new InterruptedException("stop");
            } catch (Exception actionFailure) {
                throw scope.failure(actionFailure);
            }
        });

        assertThat(failure).isInstanceOf(InterruptedException.class);
        assertThat(Thread.currentThread().isInterrupted()).isTrue();
        assertThat(ActionExecutionContext.currentOptional()).isEmpty();
    }

    @Test
    void computesCappedBackoffAndDeterministicFullJitter() {
        assertThat(ActionExecutor.computeBackoffDelay(100L, 2.0d, 4, 500L)).isEqualTo(500L);
        assertThat(ActionExecutor.computeRetryDelay(100L, 2.0d, 3, 1000L, RetryJitter.NONE, () -> 0.25d)).isEqualTo(
                400L);
        assertThat(ActionExecutor.computeRetryDelay(100L, 2.0d, 3, 1000L, RetryJitter.FULL, () -> 0.0d)).isZero();
        assertThat(ActionExecutor.computeRetryDelay(100L, 2.0d, 3, 1000L, RetryJitter.FULL, () -> Math.nextDown(1.0d)))
            .isEqualTo(400L);
    }

    private static void performBoundedComputation(long milliseconds) {
        // The computation uses no blocking operation; scheduling can still lengthen wall time.
        long startedAt = System.nanoTime();
        while (System.nanoTime() - startedAt < TimeUnit.MILLISECONDS.toNanos(milliseconds)) {
            Thread.onSpinWait();
        }
    }

    private void installContext() {
        installContext(Map.of(), Map.of());
    }

    private void installContext(boolean recordRuntime) {
        installContext(Map.of(), Map.of(), Duration.ofSeconds(2), recordRuntime);
    }

    private void installContext(Duration cancellationGracePeriod) {
        installContext(Map.of(), Map.of(), cancellationGracePeriod);
    }

    private void installContext(Map<String, Predicate<Throwable>> retryPolicies,
            Map<String, Function<FailureContext, FailureResolution>> failureHandlers) {
        installContext(retryPolicies, failureHandlers, Duration.ofSeconds(2));
    }

    private void installContext(Map<String, Predicate<Throwable>> retryPolicies,
            Map<String, Function<FailureContext, FailureResolution>> failureHandlers,
            Duration cancellationGracePeriod) {
        installContext(retryPolicies, failureHandlers, cancellationGracePeriod, true);
    }

    private void installContext(Map<String, Predicate<Throwable>> retryPolicies,
            Map<String, Function<FailureContext, FailureResolution>> failureHandlers, Duration cancellationGracePeriod,
            boolean recordRuntime) {
        ProcessExecutorConfig config = ProcessExecutorConfig
            .builder()
            .runtimeLoadMaxConcurrency(1)
            .actionTimeoutMaxConcurrency(1)
            .actionTimeoutMaxPending(1)
            .actionTimeoutCancellationGracePeriod(cancellationGracePeriod)
            .build();
        installContext(retryPolicies, failureHandlers, recordRuntime, config);
    }

    private void installContext(Map<String, Predicate<Throwable>> retryPolicies,
            Map<String, Function<FailureContext, FailureResolution>> failureHandlers, boolean recordRuntime,
            ProcessExecutorConfig config) {
        installContext(retryPolicies, failureHandlers, recordRuntime, config, ProcessContextPropagator.none());
    }

    private void installContext(Map<String, Predicate<Throwable>> retryPolicies,
            Map<String, Function<FailureContext, FailureResolution>> failureHandlers, boolean recordRuntime,
            ProcessExecutorConfig config, ProcessContextPropagator contextPropagator) {
        executors = ProcessEngineExecutors.create("action-test", config);
        EngineExecutionContext context = EngineExecutionContext
            .builder()
            .invocationId("action-test-invocation")
            .namespace("default")
            .processCode("action.test")
            .modelType(ProcessModelType.TBBPM)
            .sourceDigest(recordRuntime ? SOURCE_DIGEST : null)
            .processCallInvoker(rejectingProcessCallInvoker())
            .executors(executors)
            .componentResolver(ProcessComponentResolver.disabled())
            .scriptExecutors(ScriptExecutorRegistry.from(List.of()))
            .retryPolicies(namedRetries(retryPolicies))
            .failureHandlers(namedFailures(failureHandlers))
            .contextPropagator(contextPropagator)
            .build();
        EngineExecutionContextHolder.set(context);
    }

    private static Map<String, RetryPolicy> namedRetries(Map<String, Predicate<Throwable>> callbacks) {
        Map<String, RetryPolicy> policies = new LinkedHashMap<>();
        callbacks.forEach((name, callback) -> policies.put(name, new NamedRetryPolicy(name, callback)));
        return policies;
    }

    private static Map<String, FailureHandler> namedFailures(
            Map<String, Function<FailureContext, FailureResolution>> callbacks) {
        Map<String, FailureHandler> handlers = new LinkedHashMap<>();
        callbacks.forEach((name, callback) -> handlers.put(name, new NamedFailureHandler(name, callback)));
        return handlers;
    }

    private record NamedRetryPolicy(String name, Predicate<Throwable> callback) implements RetryPolicy {
        @Override
        public boolean shouldRetryOn(Throwable failure) {
            return callback.test(failure);
        }
    }

    private record NamedFailureHandler(String name, Function<FailureContext, FailureResolution> callback)
            implements FailureHandler {
        @Override
        public FailureResolution handle(FailureContext context) {
            return callback.apply(context);
        }
    }
}
