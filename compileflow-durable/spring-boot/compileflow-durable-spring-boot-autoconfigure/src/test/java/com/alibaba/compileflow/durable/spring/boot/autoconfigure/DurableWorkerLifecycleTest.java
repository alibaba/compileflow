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
package com.alibaba.compileflow.durable.spring.boot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import com.alibaba.compileflow.durable.api.DurableProcessEngine.WorkerState;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.web.server.GracefulShutdownCallback;
import org.springframework.boot.web.server.GracefulShutdownResult;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.server.context.WebServerGracefulShutdownLifecycle;

class DurableWorkerLifecycleTest {
    @Test
    void springAcknowledgesOnlyActualWorkerTermination() {
        DurableProcessEngine engine = mock(DurableProcessEngine.class);
        CompletableFuture<Void> drained = new CompletableFuture<>();
        when(engine.stopWorkersAsync()).thenReturn(drained);
        AtomicBoolean callback = new AtomicBoolean();
        new DurableWorkerLifecycle(engine).stop(() -> callback.set(true));
        assertThat(callback).isFalse();
        drained.complete(null);
        assertThat(callback).isTrue();
    }

    @Test
    void springRecognizesAnAlreadyStoppingWorkerGeneration() {
        DurableProcessEngine engine = mock(DurableProcessEngine.class);
        DurableWorkerLifecycle lifecycle = new DurableWorkerLifecycle(engine);
        when(engine.workerState())
            .thenReturn(WorkerState.DISABLED, WorkerState.STOPPED, WorkerState.RUNNING, WorkerState.STOPPING,
                    WorkerState.STOPPING, WorkerState.STOPPED);
        assertThat(lifecycle.isRunning()).isFalse();
        assertThat(lifecycle.isRunning()).isFalse();
        assertThat(lifecycle.isRunning()).isTrue();
        assertThat(lifecycle.isRunning()).isTrue();

        CompletableFuture<Void> drained = new CompletableFuture<>();
        when(engine.stopWorkersAsync()).thenReturn(drained);
        AtomicBoolean acknowledged = new AtomicBoolean();
        lifecycle.stop(() -> acknowledged.set(true));
        assertThat(lifecycle.isRunning()).isTrue();
        assertThat(acknowledged).isFalse();
        drained.complete(null);
        assertThat(acknowledged).isTrue();
        assertThat(lifecycle.isRunning()).isFalse();
    }

    @Test
    void springAcknowledgesExceptionalWorkerTermination() {
        DurableProcessEngine engine = mock(DurableProcessEngine.class);
        CompletableFuture<Void> drained = new CompletableFuture<>();
        when(engine.stopWorkersAsync()).thenReturn(drained);
        AtomicInteger callbacks = new AtomicInteger();
        new DurableWorkerLifecycle(engine).stop(callbacks::incrementAndGet);
        assertThat(callbacks).hasValue(0);

        drained.completeExceptionally(new IllegalStateException("Worker shutdown failed after termination"));

        assertThat(callbacks).hasValue(1);
    }

    @Test
    void springAcknowledgesAnAlreadyCompletedStopFailure() {
        DurableProcessEngine engine = mock(DurableProcessEngine.class);
        when(engine.stopWorkersAsync())
            .thenReturn(CompletableFuture.failedFuture(
                    new IllegalStateException("Worker shutdown failed after termination")));
        AtomicInteger callbacks = new AtomicInteger();

        new DurableWorkerLifecycle(engine).stop(callbacks::incrementAndGet);

        assertThat(callbacks).hasValue(1);
    }

    @Test
    void fatalLoggingFailureDoesNotPreventTerminatedWorkerAcknowledgement() {
        DurableProcessEngine engine = mock(DurableProcessEngine.class);
        when(engine.stopWorkersAsync())
            .thenReturn(CompletableFuture.failedFuture(
                    new IllegalStateException("Worker shutdown failed after termination")));
        AtomicInteger callbacks = new AtomicInteger();
        AtomicInteger diagnosticAttempts = new AtomicInteger();
        LoggerContext loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory();
        TurboFilter filter = new TurboFilter() {
            @Override
            public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] arguments,
                    Throwable failure) {
                if (logger.getName().equals(DurableWorkerLifecycle.class.getName())) {
                    diagnosticAttempts.incrementAndGet();
                    throw new LinkageError("Logging provider is unavailable");
                }
                return FilterReply.NEUTRAL;
            }
        };
        loggerContext.addTurboFilter(filter);
        try {
            assertThatCode(() -> new DurableWorkerLifecycle(engine).stop(callbacks::incrementAndGet)).doesNotThrowAnyException();
            assertThat(diagnosticAttempts).hasValue(1);
            assertThat(callbacks).hasValue(1);
        } finally {
            loggerContext.getTurboFilterList().remove(filter);
        }
    }

    @Test
    void synchronousStopFailureDoesNotAcknowledgeUnconfirmedTermination() {
        DurableProcessEngine engine = mock(DurableProcessEngine.class);
        IllegalStateException failure = new IllegalStateException("Stop request could not be started");
        when(engine.stopWorkersAsync()).thenThrow(failure);
        AtomicBoolean callback = new AtomicBoolean();

        assertThatThrownBy(() -> new DurableWorkerLifecycle(engine).stop(() -> callback.set(true))).isSameAs(failure);

        assertThat(callback).isFalse();
    }

    @Test
    void contextDelegatesStartAndDrainedShutdownToRuntime() {
        WebServer webServer = mock(WebServer.class);
        AtomicBoolean webAdmissionClosed = new AtomicBoolean();
        doAnswer(invocation -> {
            webAdmissionClosed.set(true);
            invocation.<GracefulShutdownCallback>getArgument(0).shutdownComplete(GracefulShutdownResult.IDLE);
            return null;
        }).when(webServer).shutDownGracefully(any());
        AtomicBoolean drainStartedAfterAdmission = new AtomicBoolean();
        DurableProcessEngine coordinator = mock(DurableProcessEngine.class);
        AtomicBoolean running = new AtomicBoolean();
        when(coordinator.workerState()).thenAnswer(ignored -> running.get() ? WorkerState.RUNNING : WorkerState.STOPPED);
        doAnswer(ignored -> {
            running.set(true);
            return null;
        }).when(coordinator).startWorkers();
        doAnswer(invocation -> {
            running.set(false);
            return null;
        }).when(coordinator).stopWorkers();
        when(coordinator.stopWorkersAsync()).thenAnswer(ignored -> {
            drainStartedAfterAdmission.set(webAdmissionClosed.get());
            running.set(false);
            return CompletableFuture.completedFuture(null);
        });

        new ApplicationContextRunner()
            .withBean(DurableProcessEngine.class, () -> coordinator)
            .withBean(DurableWorkerLifecycle.class, () -> new DurableWorkerLifecycle(coordinator))
            .withBean(WebServerGracefulShutdownLifecycle.class, () -> new WebServerGracefulShutdownLifecycle(webServer))
            .run(context -> {
                assertThat(context).hasNotFailed();
                assertThat(context.getBean(DurableWorkerLifecycle.class).isRunning()).isTrue();
                verify(coordinator).startWorkers();
            });

        assertThat(running).isFalse();
        assertThat(webAdmissionClosed).isTrue();
        assertThat(drainStartedAfterAdmission).as("HTTP admission must close before Durable workers start draining").isTrue();
        verify(coordinator).stopWorkersAsync();
    }
}
