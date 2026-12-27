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
package com.alibaba.compileflow.workbench.server.execution.async;

import static com.alibaba.compileflow.workbench.server.execution.async.AsyncInvocationTestStore.invocationStore;
import static com.alibaba.compileflow.workbench.server.execution.async.AsyncInvocationTestStore.repository;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.workbench.server.execution.ExecutionRoutingRequest;
import com.alibaba.compileflow.workbench.server.execution.ExecutionRoutingResponse;
import com.alibaba.compileflow.workbench.server.execution.ProcessExecutionResponse;
import com.alibaba.compileflow.workbench.server.execution.published.PublishedProcessExecutionService;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import org.slf4j.Marker;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.classic.spi.ThrowableProxyUtil;
import ch.qos.logback.core.read.ListAppender;
import com.alibaba.compileflow.engine.AliasRoutingOptions;
import com.alibaba.compileflow.engine.ProcessAliasTarget;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogService;
import com.alibaba.compileflow.engine.ProcessExecutionOptions;
import com.alibaba.compileflow.deploy.api.runtime.VersionRuntimeLease;
import com.alibaba.compileflow.deploy.api.runtime.ProcessVersionRuntime;
import com.alibaba.compileflow.workbench.server.config.CompileFlowWorkbenchServerProperties;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.autoconfigure.context.LifecycleProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;

class AsyncInvocationServiceTest {
    private static final int TEST_CONCURRENCY = 50;
    private static final Duration TEST_LEASE_DURATION = Duration.ofSeconds(30);

    @Test
    void recoveredLocalInvocationDoesNotBlockTheNextReadyInvocation() throws Exception {
        var repository = repository();
        var clock = new AtomicLong(1_000L);
        var store = invocationStore(repository, clock::get);
        var execution = mock(PublishedProcessExecutionService.class);
        stubAliasResolution(execution);
        var firstStarted = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var secondStarted = new CountDownLatch(1);
        var releaseSecond = new CountDownLatch(1);
        when(execution.execute(any(PublishedProcessExecutionService.AliasPin.class), anyMap(),
                any(ProcessExecutionOptions.class)))
            .thenAnswer(call -> {
                PublishedProcessExecutionService.AliasPin pin = call.getArgument(0);
                String code = pin.alias().code();
                if ("payment.first".equals(code)) {
                    firstStarted.countDown();
                    assertThat(releaseFirst.await(10, TimeUnit.SECONDS)).isTrue();
                } else if ("payment.second".equals(code)) {
                    secondStarted.countDown();
                    assertThat(releaseSecond.await(10, TimeUnit.SECONDS)).isTrue();
                }
                return response(true, "trace-" + code, "v1");
            });
        var pool = Executors.newFixedThreadPool(2);
        List<Future<?>> tasks = new ArrayList<>();
        var worker = new AsyncInvocationWorker(repository, store, execution, readyProcessVersionRuntime(),
                task -> tasks.add(pool.submit(task)), 2, Duration.ofMillis(10));
        var service = new AsyncInvocationService(repository, store, worker, execution);
        try {
            service.submit("payment.first", request("inv-first", 2, 0L));
            assertThat(firstStarted.await(5, TimeUnit.SECONDS)).isTrue();
            clock.set(1_005L);
            service.submit("payment.second", request("inv-second", 1, 0L));
            assertThat(secondStarted.await(5, TimeUnit.SECONDS)).isTrue();

            clock.set(1_011L);
            worker.renewLocalRunningLeases();
            worker.recoverExpiredRunningInvocations();
            assertThat(worker.localRunningCount()).isOne();
            assertThat(service.get("inv-first").orElseThrow().status()).isEqualTo(AsyncInvocationStatus.QUEUED);
            clock.incrementAndGet();
            service.submit("payment.third", request("inv-third", 1, 0L));
            assertThat(tasks).hasSize(2);

            releaseSecond.countDown();
            tasks.get(1).get(5, TimeUnit.SECONDS);
            assertThat(worker.dispatchQueuedInvocations()).isTrue();
            assertThat(tasks).hasSize(3);
            tasks.get(2).get(5, TimeUnit.SECONDS);
            assertThat(service.get("inv-third").orElseThrow().status()).isEqualTo(AsyncInvocationStatus.SUCCEEDED);
            assertThat(worker.dispatchQueuedInvocations()).isFalse();
            assertThat(worker.dispatchedCount()).isOne();

            releaseFirst.countDown();
            tasks.get(0).get(5, TimeUnit.SECONDS);
            var first = service.get("inv-first").orElseThrow();
            assertThat(first.status()).isEqualTo(AsyncInvocationStatus.QUEUED);
            assertThat(first.currentAttemptCount()).isOne();
            assertThat(first.errorCode()).isEqualTo("LEASE_EXPIRED");
            assertThat(first.response()).isNull();
            verify(execution).execute(pinFor("payment.first"), anyMap(), any(ProcessExecutionOptions.class));
        } finally {
            releaseFirst.countDown();
            releaseSecond.countDown();
            worker.destroy();
            pool.shutdownNow();
        }
    }

    @Test
    void largerCandidateWindowDoesNotRefillSlotsReleasedDuringTheSamePoll() {
        var repository = repository();
        when(repository.findReadyInvocationIds(anyString(), anyLong(), any(PageRequest.class)))
            .thenReturn(List.of("inv-second", "inv-third"));
        var store = mock(AsyncInvocationStore.class);
        var first = new AtomicBoolean(true);
        var worker = new AsyncInvocationWorker(repository, store, mock(PublishedProcessExecutionService.class),
                readyProcessVersionRuntime(), task -> {
                    if (!first.getAndSet(false)) {
                        task.run();
                    }
                }, 2, TEST_LEASE_DURATION);

        assertThat(worker.dispatch("inv-first")).isTrue();
        assertThat(worker.dispatchQueuedInvocations()).isTrue();
        verify(store).claim(eq("inv-second"), anyString(), anyLong());
        verify(store, never()).claim(eq("inv-third"), anyString(), anyLong());
    }

    @Test
    void dispatchIsBoundedByFreeCapacityAndReleasesSlotsAfterLostClaims() {
        AsyncInvocationRepository repository = repository();
        when(repository.findReadyInvocationIds(anyString(), anyLong(), any(PageRequest.class)))
            .thenReturn(List.of("inv-second"));
        AsyncInvocationStore store = mock(AsyncInvocationStore.class);
        when(store.currentTimeMillis()).thenReturn(System.currentTimeMillis());
        List<Runnable> tasks = new ArrayList<>();
        AsyncInvocationWorker worker = new AsyncInvocationWorker(repository, store,
                mock(PublishedProcessExecutionService.class), readyProcessVersionRuntime(), tasks::add, 2,
                TEST_LEASE_DURATION);

        assertThat(worker.dispatch("inv-first")).isTrue();
        assertThat(worker.dispatch("inv-first")).isFalse();
        assertThat(worker.dispatchQueuedInvocations()).isTrue();
        assertThat(worker.dispatch("inv-third")).isFalse();
        assertThat(worker.dispatchedCount()).isEqualTo(2);
        assertThat(worker.dispatchQueuedInvocations()).isFalse();
        verify(store, times(1)).currentTimeMillis();
        verify(repository)
            .findReadyInvocationIds(eq(AsyncInvocationService.STATUS_QUEUED), anyLong(),
                    argThat(page -> page.getPageSize() == worker.concurrency()));

        tasks.remove(0).run();
        assertThat(worker.dispatch("inv-third")).isTrue();
        assertThat(worker.dispatchedCount()).isEqualTo(2);
        tasks.forEach(Runnable::run);
        assertThat(worker.dispatchedCount()).isZero();
        assertThat(worker.dispatch("inv-first")).isTrue();
        assertThat(worker.dispatch("inv-second")).isTrue();
        assertThat(worker.dispatch("inv-third")).isFalse();
    }

    @Test
    void recoveredInvocationStillDispatchedLocallyCannotBlockTheNextReadyRow() {
        AsyncInvocationRepository repository = repository();
        List<String> ready = List.of("inv-recovered", "inv-next", "inv-later");
        when(repository.findReadyInvocationIds(anyString(), anyLong(), any(PageRequest.class))).thenAnswer(call -> {
            PageRequest page = call.getArgument(2);
            return ready.stream().limit(page.getPageSize()).toList();
        });
        List<Runnable> tasks = new ArrayList<>();
        AsyncInvocationWorker worker = new AsyncInvocationWorker(repository, mock(AsyncInvocationStore.class),
                mock(PublishedProcessExecutionService.class), readyProcessVersionRuntime(), tasks::add, 2,
                TEST_LEASE_DURATION);
        // The expired task is still on this executor even though the store now offers it for retry.
        assertThat(worker.dispatch("inv-recovered")).isTrue();
        assertThat(worker.dispatchQueuedInvocations()).isTrue();
        assertThat(tasks).hasSize(2);
        tasks.remove(0).run();
        assertThat(worker.dispatch("inv-next")).isFalse();
        assertThat(worker.dispatch("inv-later")).isTrue();
        tasks.forEach(Runnable::run);
        assertThat(worker.dispatchedCount()).isZero();
    }

    @Test
    void failedSubmissionDoesNotLeakExecutionCapacity() {
        AtomicInteger attempts = new AtomicInteger();
        List<Runnable> tasks = new ArrayList<>();
        AsyncInvocationWorker worker = new AsyncInvocationWorker(repository(), mock(AsyncInvocationStore.class),
                mock(PublishedProcessExecutionService.class), readyProcessVersionRuntime(),
                task -> {
                    if (attempts.getAndIncrement() == 0) {
                        throw new RejectedExecutionException("busy");
                    }
                    if (attempts.get() == 2) {
                        throw new IllegalStateException("broken executor");
                    }
                    tasks.add(task);
                }, 1, TEST_LEASE_DURATION);

        assertThat(worker.dispatch("inv-first")).isFalse();
        assertThatThrownBy(() -> worker.dispatch("inv-first")).isInstanceOf(IllegalStateException.class);
        assertThat(worker.dispatch("inv-first")).isTrue();
        assertThat(worker.dispatch("inv-second")).isFalse();
        tasks.remove(0).run();
        worker.stop();
        assertThat(worker.dispatch("inv-first")).isFalse();
        worker.start();
        assertThat(worker.dispatch("inv-first")).isTrue();
    }

    @Test
    void synchronousExecutionFailureReleasesCapacityOnlyOnce() {
        AsyncInvocationStore store = mock(AsyncInvocationStore.class);
        when(store.claim(anyString(), anyString(), anyLong())).thenThrow(new AssertionError("failed claim"));
        List<Runnable> tasks = new ArrayList<>();
        AtomicInteger attempts = new AtomicInteger();
        AsyncInvocationWorker worker = new AsyncInvocationWorker(repository(), store,
                mock(PublishedProcessExecutionService.class), readyProcessVersionRuntime(),
                task -> {
                    if (attempts.getAndIncrement() == 0) {
                        task.run();
                    } else {
                        tasks.add(task);
                    }
                }, 1, TEST_LEASE_DURATION);

        assertThatThrownBy(() -> worker.dispatch("inv-first")).isInstanceOf(AssertionError.class);
        assertThat(worker.dispatchedCount()).isZero();
        assertThat(worker.dispatch("inv-first")).isTrue();
        assertThat(worker.dispatch("inv-second")).isFalse();
        assertThat(tasks).hasSize(1);
    }

    private record InvocationFixture(AsyncInvocationService service, AsyncInvocationWorker worker) {}

    private static AsyncInvocationService service(AsyncInvocationRepository repository,
            PublishedProcessExecutionService executionService) {
        return fixture(repository, executionService).service();
    }

    private static AsyncInvocationService service(AsyncInvocationRepository repository,
            PublishedProcessExecutionService executionService, ProcessVersionRuntime versionRuntime) {
        return fixture(repository, executionService, versionRuntime).service();
    }

    private static AsyncInvocationService serviceWithoutDispatch(AsyncInvocationRepository repository,
            PublishedProcessExecutionService executionService) {
        return fixtureWithoutDispatch(repository, executionService).service();
    }

    private static InvocationFixture fixture(AsyncInvocationRepository repository,
            PublishedProcessExecutionService executionService) {
        return fixture(repository, executionService, readyProcessVersionRuntime());
    }

    private static InvocationFixture fixture(AsyncInvocationRepository repository,
            PublishedProcessExecutionService executionService, ProcessVersionRuntime versionRuntime) {
        return fixture(repository, executionService, versionRuntime, Runnable::run);
    }

    private static InvocationFixture fixtureWithoutDispatch(AsyncInvocationRepository repository,
            PublishedProcessExecutionService executionService) {
        return fixture(repository, executionService, readyProcessVersionRuntime(), runnable -> {});
    }

    private static InvocationFixture fixture(AsyncInvocationRepository repository,
            PublishedProcessExecutionService executionService, ProcessVersionRuntime versionRuntime,
            Executor executor) {
        stubAliasResolution(executionService);
        AsyncInvocationStore store = invocationStore(repository);
        AsyncInvocationWorker worker = new AsyncInvocationWorker(repository, store, executionService, versionRuntime,
                executor, TEST_CONCURRENCY, TEST_LEASE_DURATION);
        return new InvocationFixture(new AsyncInvocationService(repository, store, worker, executionService), worker);
    }

    private static ProcessVersionRuntime readyProcessVersionRuntime() {
        ProcessVersionRuntime versionRuntime = mock(ProcessVersionRuntime.class);
        when(versionRuntime.acquireInstallation(any(ProcessRef.Version.class)))
            .thenAnswer(invocation -> CompletableFuture.completedFuture(installationFor(invocation.getArgument(0))));
        return versionRuntime;
    }

    private static VersionRuntimeLease installationFor(ProcessRef.Version version) {
        VersionRuntimeLease installation = mock(VersionRuntimeLease.class);
        when(installation.version()).thenReturn(version);
        return installation;
    }

    private static void stubAliasResolution(PublishedProcessExecutionService executionService) {
        lenient()
            .when(executionService.resolveAliasPin(anyString(), anyString(), anyString(), any(AliasRoutingOptions.class)))
            .thenAnswer(invocation -> aliasPin(invocation.getArgument(0), invocation.getArgument(1),
                    invocation.getArgument(2), "v1", 1L));
    }

    private static PublishedProcessExecutionService.AliasPin aliasPin(String code, String namespace, String alias,
            String version, long routeRevision) {
        return aliasPin(code, namespace, alias, version, routeRevision, ProcessAliasTarget.STABLE);
    }

    private static PublishedProcessExecutionService.AliasPin aliasPin(String code, String namespace, String alias,
            String version, long routeRevision, ProcessAliasTarget target) {
        return new PublishedProcessExecutionService.AliasPin(ProcessRef.alias(namespace, code, alias), version,
                routeRevision, target);
    }

    private static PublishedProcessExecutionService.AliasPin pinFor(String code) {
        return argThat(pin -> code.equals(pin.alias().code()));
    }

    private static AsyncInvocationSubmitRequest request(String invocationId, int maxAttempts, long retryDelayMs) {
        return new AsyncInvocationSubmitRequest(invocationId, Map.of("amount", 100), aliasRouting("production", null),
                maxAttempts, retryDelayMs);
    }

    private static ExecutionRoutingRequest aliasRouting(String alias, String routingKey) {
        return new ExecutionRoutingRequest(null, alias, routingKey, Map.of());
    }

    private static ProcessExecutionResponse response(boolean success, String traceId, String effectiveVersion) {
        return success
                ? new ProcessExecutionResponse(true, "Process executed successfully", traceId, "inv-test",
                        "order.process", 12L,
                        new ExecutionRoutingResponse("default", null, null, effectiveVersion, null, null, null), null,
                        Map.of(), null, null)
                : failureResponse(traceId, effectiveVersion, "Process execution failed");
    }

    private static ProcessExecutionResponse failureResponse(String traceId, String effectiveVersion, String error) {
        return new ProcessExecutionResponse(false, "Process execution failed", traceId, "inv-test", "order.process", 12L,
                new ExecutionRoutingResponse("default", null, null, effectiveVersion, null, null, null), null, null,
                "CF_EXEC_004", error);
    }

    private static AsyncInvocationEntity deadLetter(String invocationId, String processCode) {
        AsyncInvocationEntity entity = new AsyncInvocationEntity();
        entity.setInvocationId(invocationId);
        entity.setProcessCode(processCode);
        entity.setStatus(AsyncInvocationService.STATUS_DEAD_LETTER);
        entity.setAttempts(3);
        entity.setTotalAttempts(3L);
        entity.setRedriveCount(0);
        entity.setMaxAttempts(3);
        entity.setRetryDelayMs(0L);
        entity.setAvailableAt(System.currentTimeMillis());
        entity.setParamsJson("{}");
        entity.setRoutingJson(
                """
                {"namespace":"default","alias":"production","effectiveVersion":"v1",
                 "routeRevision":1,"target":"STABLE"}
                """);
        entity.setErrorCode("CF_EXEC_004");
        entity.setErrorMessage("boom");
        entity.setCreatedAt(System.currentTimeMillis());
        entity.setUpdatedAt(System.currentTimeMillis());
        return entity;
    }

    private static AsyncInvocationEntity queued(String invocationId, String processCode) {
        AsyncInvocationEntity entity = new AsyncInvocationEntity();
        entity.setInvocationId(invocationId);
        entity.setProcessCode(processCode);
        entity.setStatus(AsyncInvocationService.STATUS_QUEUED);
        entity.setAttempts(0);
        entity.setTotalAttempts(0L);
        entity.setRedriveCount(0);
        entity.setMaxAttempts(3);
        entity.setRetryDelayMs(0L);
        entity.setAvailableAt(System.currentTimeMillis());
        entity.setParamsJson("{}");
        entity.setRoutingJson(
                """
                {"namespace":"default","alias":"production","effectiveVersion":"v1",
                 "routeRevision":1,"target":"STABLE"}
                """);
        entity.setCreatedAt(System.currentTimeMillis());
        entity.setUpdatedAt(System.currentTimeMillis());
        return entity;
    }

    private static AsyncInvocationEntity succeeded(String invocationId, String processCode) {
        AsyncInvocationEntity entity = new AsyncInvocationEntity();
        entity.setInvocationId(invocationId);
        entity.setProcessCode(processCode);
        entity.setStatus(AsyncInvocationService.STATUS_SUCCEEDED);
        entity.setAttempts(1);
        entity.setTotalAttempts(1L);
        entity.setRedriveCount(0);
        entity.setMaxAttempts(3);
        entity.setRetryDelayMs(0L);
        entity.setAvailableAt(System.currentTimeMillis());
        entity.setParamsJson("{}");
        entity.setRoutingJson("{}");
        entity.setResultJson("{\"success\":true}");
        entity.setCreatedAt(System.currentTimeMillis());
        entity.setUpdatedAt(System.currentTimeMillis());
        entity.setCompletedAt(System.currentTimeMillis());
        return entity;
    }

    private static AsyncInvocationEntity running(String invocationId, String processCode, int attempts) {
        AsyncInvocationEntity entity = new AsyncInvocationEntity();
        entity.setInvocationId(invocationId);
        entity.setProcessCode(processCode);
        entity.setStatus(AsyncInvocationService.STATUS_RUNNING);
        entity.setAttempts(attempts);
        entity.setTotalAttempts(attempts);
        entity.setRedriveCount(0);
        entity.setMaxAttempts(3);
        entity.setRetryDelayMs(0L);
        entity.setAvailableAt(System.currentTimeMillis());
        entity.setParamsJson("{}");
        entity.setRoutingJson("{}");
        entity.setErrorCode("LEASE_EXPIRED");
        entity.setErrorMessage("previous attempt stalled");
        entity.setLeaseToken("worker-dead");
        entity.setLeaseUntil(System.currentTimeMillis() - 1000L);
        entity.setCreatedAt(System.currentTimeMillis());
        entity.setUpdatedAt(System.currentTimeMillis() - 1000L);
        entity.setStartedAt(System.currentTimeMillis() - 2000L);
        return entity;
    }

    @Test
    void constructorRejectsInvalidWorkerConfigurationInsteadOfFallingBack() {
        CompileFlowWorkbenchServerProperties properties = mock(CompileFlowWorkbenchServerProperties.class);
        CompileFlowWorkbenchServerProperties.AsyncInvocation asyncInvocation =
                mock(CompileFlowWorkbenchServerProperties.AsyncInvocation.class);
        when(properties.getAsyncInvocation()).thenReturn(asyncInvocation);
        when(asyncInvocation.getConcurrency()).thenReturn(0);

        assertThatThrownBy(() -> new AsyncInvocationWorker(repository(), mock(AsyncInvocationStore.class),
                mock(PublishedProcessExecutionService.class), readyProcessVersionRuntime(), properties,
                new LifecycleProperties()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("concurrency must be greater than 0");
    }

    @Test
    void submitExecutesSuccessfullyAndPreservesInvocationId() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        ProcessExecutionResponse engineResponse = response(true, "trace-1", "v1");
        when(executionService.execute(pinFor("payment.approve"), anyMap(), any(ProcessExecutionOptions.class)))
            .thenReturn(engineResponse);
        AsyncInvocationService service = service(repository, executionService);
        AsyncInvocationSubmitRequest request = request("inv-client-1", 3, 0L);

        AsyncInvocationResponse result = service.submit("payment.approve", request);
        AsyncInvocationResponse completed = service.get("inv-client-1").orElseThrow();

        assertThat(result.invocationId()).isEqualTo("inv-client-1");
        assertThat(result.status()).isEqualTo(AsyncInvocationStatus.QUEUED);
        assertThat(result.currentAttemptCount()).isZero();
        assertThat(completed.status()).isEqualTo(AsyncInvocationStatus.SUCCEEDED);
        assertThat(completed.currentAttemptCount()).isEqualTo(1);
        assertThat(completed.traceId()).isEqualTo("trace-1");
        ArgumentCaptor<ProcessExecutionOptions> options = ArgumentCaptor.forClass(ProcessExecutionOptions.class);
        ArgumentCaptor<PublishedProcessExecutionService.AliasPin> pin =
                ArgumentCaptor.forClass(PublishedProcessExecutionService.AliasPin.class);
        verify(executionService).execute(pin.capture(), anyMap(), options.capture());
        assertThat(options.getValue().getInvocationId()).isEqualTo("inv-client-1");
        assertThat(pin.getValue().alias().code()).isEqualTo("payment.approve");
        assertThat(pin.getValue().version()).isEqualTo("v1");
        assertThat(pin.getValue().routeRevision()).isEqualTo(1L);
    }

    @Test
    void executionMaterializesThePinnedVersionAndReleasesItAfterward() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        when(executionService.execute(pinFor("payment.materialize"), anyMap(), any(ProcessExecutionOptions.class)))
            .thenReturn(response(true, "trace-materialized", "v1"));
        ProcessVersionRuntime versionRuntime = mock(ProcessVersionRuntime.class);
        VersionRuntimeLease installation = installationFor(ProcessRef.version("default", "payment.materialize", "v1"));
        when(versionRuntime.acquireInstallation(any(ProcessRef.Version.class)))
            .thenReturn(CompletableFuture.completedFuture(installation));
        AsyncInvocationService service = service(repository, executionService, versionRuntime);

        service.submit("payment.materialize", request("inv-materialized", 1, 0L));

        ArgumentCaptor<ProcessRef.Version> version = ArgumentCaptor.forClass(ProcessRef.Version.class);
        verify(versionRuntime).acquireInstallation(version.capture());
        assertThat(version.getValue()).isEqualTo(ProcessRef.version("default", "payment.materialize", "v1"));
        verify(installation).close();
        assertThat(service.get("inv-materialized").orElseThrow().status()).isEqualTo(AsyncInvocationStatus.SUCCEEDED);
    }

    @Test
    void exactVersionExecutionReusesTheWorkerInstallationLease() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        ProcessVersionRuntime versionRuntime = mock(ProcessVersionRuntime.class);
        ProcessRef.Version ref = ProcessRef.version("default", "payment.exact", "v1");
        VersionRuntimeLease installation = installationFor(ref);
        when(versionRuntime.acquireInstallation(ref)).thenReturn(CompletableFuture.completedFuture(installation));
        when(executionService.executeInstalled(eq(ref), eq(installation), anyMap(), any(ProcessExecutionOptions.class)))
            .thenReturn(response(true, "trace-exact", "v1"));
        AsyncInvocationService service = service(repository, executionService, versionRuntime);
        AsyncInvocationSubmitRequest request = new AsyncInvocationSubmitRequest("inv-exact", Map.of("amount", 100),
                new ExecutionRoutingRequest("v1", null, null, Map.of()), 1, 0L);

        service.submit("payment.exact", request);

        verify(versionRuntime, times(1)).acquireInstallation(ref);
        verify(executionService).executeInstalled(eq(ref), eq(installation), anyMap(),
                any(ProcessExecutionOptions.class));
        verify(executionService, never()).execute(any(ProcessRef.class), anyMap(), any(ProcessExecutionOptions.class));
        verify(installation).close();
        assertThat(service.get("inv-exact").orElseThrow().status()).isEqualTo(AsyncInvocationStatus.SUCCEEDED);
    }

    @Test
    void rejectsMismatchedRuntimeInstallationBeforeStartingTheInvocation() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        ProcessVersionRuntime versionRuntime = mock(ProcessVersionRuntime.class);
        VersionRuntimeLease installation = installationFor(ProcessRef.version("default", "payment.mismatch", "v2"));
        when(versionRuntime.acquireInstallation(any(ProcessRef.Version.class)))
            .thenReturn(CompletableFuture.completedFuture(installation));
        AsyncInvocationService service = service(repository, executionService, versionRuntime);

        service.submit("payment.mismatch", request("inv-mismatch", 1, 0L));
        assertThat(service.get("inv-mismatch").orElseThrow().error()).isEqualTo(
                "Async invocation runtime could not be loaded");
        verify(executionService, never())
            .execute(any(PublishedProcessExecutionService.AliasPin.class), anyMap(), any(ProcessExecutionOptions.class));
        verify(installation).close();
    }

    @Test
    void runtimeLoadFailureIsRetryableAndDoesNotPersistInfrastructureDetails() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        ProcessVersionRuntime versionRuntime = mock(ProcessVersionRuntime.class);
        when(versionRuntime.acquireInstallation(any(ProcessRef.Version.class)))
            .thenReturn(CompletableFuture.failedFuture(
                    new IllegalStateException("artifact credential must stay private")));
        AsyncInvocationService service = service(repository, executionService, versionRuntime);

        service.submit("payment.unavailable", request("inv-unavailable", 1, 0L));

        AsyncInvocationResponse failed = service.get("inv-unavailable").orElseThrow();
        assertThat(failed.status()).isEqualTo(AsyncInvocationStatus.DEAD_LETTER);
        assertThat(failed.error()).isEqualTo("Async invocation runtime could not be loaded");
        verify(executionService, never())
            .execute(any(PublishedProcessExecutionService.AliasPin.class), anyMap(), any(ProcessExecutionOptions.class));
    }

    @Test
    void runtimeLoadClassificationDoesNotTraverseTheProviderCauseGraph() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        ProcessVersionRuntime versionRuntime = mock(ProcessVersionRuntime.class);
        IllegalStateException failure = mock(IllegalStateException.class);
        when(failure.getCause()).thenThrow(new AssertionError("Provider cause graph must not be traversed"));
        when(versionRuntime.acquireInstallation(any(ProcessRef.Version.class)))
            .thenReturn(CompletableFuture.failedFuture(failure));
        InvocationFixture fixture = fixture(repository, executionService, versionRuntime);
        AsyncInvocationService service = fixture.service();

        service.submit("payment.unavailable", request("inv-unavailable", 1, 0L));

        assertThat(service.get("inv-unavailable").orElseThrow().error())
            .isEqualTo("Async invocation runtime could not be loaded");
        assertThat(fixture.worker().dispatchedCount()).isZero();
        verify(failure, never()).getCause();
    }

    @Test
    void lostDatabaseLeaseAfterRuntimeLoadingPreventsProcessStart() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        ProcessVersionRuntime versionRuntime = mock(ProcessVersionRuntime.class);
        VersionRuntimeLease installation = installationFor(ProcessRef.version("default", "payment.fenced", "v1"));
        when(versionRuntime.acquireInstallation(any(ProcessRef.Version.class))).thenAnswer(invocation -> {
            AsyncInvocationEntity entity = repository.findById("inv-fenced").orElseThrow();
            entity.setLeaseToken("another-owner");
            repository.save(entity);
            return CompletableFuture.completedFuture(installation);
        });
        AsyncInvocationService service = service(repository, executionService, versionRuntime);

        service.submit("payment.fenced", request("inv-fenced", 2, 0L));

        assertThat(service.get("inv-fenced").orElseThrow().status()).isEqualTo(AsyncInvocationStatus.RUNNING);
        verify(executionService, never())
            .execute(any(PublishedProcessExecutionService.AliasPin.class), anyMap(), any(ProcessExecutionOptions.class));
        verify(installation).close();
    }

    @Test
    void interruptedRuntimeLoadingCancelsDemandAndReleasesWorkerCapacity() throws Exception {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        ProcessVersionRuntime versionRuntime = mock(ProcessVersionRuntime.class);
        CompletableFuture<VersionRuntimeLease> loading = new CompletableFuture<>();
        VersionRuntimeLease installation = mock(VersionRuntimeLease.class);
        CountDownLatch loadingStarted = new CountDownLatch(1);
        when(versionRuntime.acquireInstallation(any(ProcessRef.Version.class))).thenAnswer(invocation -> {
            loadingStarted.countDown();
            return loading;
        });
        InvocationFixture fixture = fixture(repository, executionService, versionRuntime);
        AsyncInvocationService service = fixture.service();
        AtomicBoolean interruptedOnReturn = new AtomicBoolean();
        Thread task = new Thread(() -> {
            service.submit("payment.loading", request("inv-interrupted-loading", 1, 0L));
            interruptedOnReturn.set(Thread.currentThread().isInterrupted());
        }, "async-interrupted-loading-test");
        task.setDaemon(true);
        task.start();
        try {
            assertThat(loadingStarted.await(5, TimeUnit.SECONDS)).isTrue();
            task.interrupt();
            task.join(1_000L);

            assertThat(task.isAlive()).isFalse();
            assertThat(loading.isCancelled()).isTrue();
            assertThat(interruptedOnReturn).isTrue();
            assertThat(fixture.worker().dispatchedCount()).isZero();
            assertThat(fixture.worker().localRunningCount()).isZero();
            verify(executionService, never())
                .execute(any(PublishedProcessExecutionService.AliasPin.class), anyMap(),
                        any(ProcessExecutionOptions.class));
        } finally {
            loading.complete(installation);
            task.join(5_000L);
            fixture.worker().destroy();
        }
    }

    @Test
    void interruptedRuntimeLoadingReleasesLeaseWhenCompletionWinsCancellation() throws Exception {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        ProcessVersionRuntime versionRuntime = mock(ProcessVersionRuntime.class);
        VersionRuntimeLease installation = mock(VersionRuntimeLease.class);
        CompletableFuture<VersionRuntimeLease> loading = new CompletableFuture<>() {
            @Override
            public VersionRuntimeLease get() throws InterruptedException {
                complete(installation);
                throw new InterruptedException("completion won cancellation");
            }
        };
        when(versionRuntime.acquireInstallation(any(ProcessRef.Version.class))).thenReturn(loading);
        InvocationFixture fixture = fixture(repository, executionService, versionRuntime);
        AsyncInvocationService service = fixture.service();
        Thread task = new Thread(() -> service.submit("payment.loading", request("inv-loading-race", 1, 0L)),
                "async-loading-cancellation-race-test");
        task.setDaemon(true);
        task.start();
        task.join(5_000L);

        assertThat(task.isAlive()).isFalse();
        assertThat(loading.isCancelled()).isFalse();
        verify(installation).close();
        assertThat(fixture.worker().dispatchedCount()).isZero();
        assertThat(fixture.worker().localRunningCount()).isZero();
        verify(executionService, never())
            .execute(any(PublishedProcessExecutionService.AliasPin.class), anyMap(), any(ProcessExecutionOptions.class));
        fixture.worker().destroy();
    }

    @Test
    void submitRetriesUnknownFailuresWithoutPersistingOrLoggingSensitiveDetails() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        String sensitiveMessage = "credential=do-not-persist";
        String sensitiveCause = "token=do-not-log";
        String sensitiveSuppressed = "private-result=do-not-log";
        IllegalStateException failure =
                new IllegalStateException(sensitiveMessage, new IllegalArgumentException(sensitiveCause));
        failure.addSuppressed(new IllegalStateException(sensitiveSuppressed));
        when(executionService.execute(pinFor("payment.fail"), anyMap(), any(ProcessExecutionOptions.class))).thenThrow(
                failure);
        InvocationFixture fixture = fixture(repository, executionService);
        AsyncInvocationService service = fixture.service();

        Logger logger = (Logger) LoggerFactory.getLogger(AsyncInvocationWorker.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);

        try {
            AsyncInvocationResponse accepted = service.submit("payment.fail", request("inv-fail-1", 2, 0L));
            AsyncInvocationResponse retry = service.get("inv-fail-1").orElseThrow();

            fixture.worker().dispatchQueuedInvocations();

            AsyncInvocationResponse result = service.get("inv-fail-1").orElseThrow();

            assertThat(accepted.status()).isEqualTo(AsyncInvocationStatus.QUEUED);
            assertThat(retry.status()).isEqualTo(AsyncInvocationStatus.QUEUED);
            assertThat(retry.currentAttemptCount()).isEqualTo(1);
            assertThat(retry.routing().effectiveVersion()).isEqualTo("v1");
            assertThat(retry.routing().alias()).isEqualTo("production");
            assertThat(retry.routing().routeRevision()).isEqualTo("1");
            assertThat(retry.routing().target()).isEqualTo(ProcessAliasTarget.STABLE);
            assertThat(result.status()).isEqualTo(AsyncInvocationStatus.DEAD_LETTER);
            assertThat(result.currentAttemptCount()).isEqualTo(2);
            assertThat(result.error()).isEqualTo("Async invocation failed unexpectedly");
            assertThat(retry.toString()).doesNotContain(sensitiveMessage);
            assertThat(result.toString()).doesNotContain(sensitiveMessage);
            assertThat(service.get("inv-fail-1").isPresent()).isTrue();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }

        assertThat(appender.list).hasSize(2);
        for (ILoggingEvent event : appender.list) {
            assertThat(event.getFormattedMessage())
                .contains("inv-fail-1", "payment.fail", IllegalStateException.class.getName())
                .doesNotContain(sensitiveMessage, sensitiveCause, sensitiveSuppressed);
            assertThat(event.getThrowableProxy()).isNotNull();
            assertThat(ThrowableProxyUtil.asString(event.getThrowableProxy()))
                .contains(IllegalStateException.class.getName(), AsyncInvocationServiceTest.class.getName())
                .doesNotContain(sensitiveMessage, sensitiveCause, sensitiveSuppressed);
        }
    }

    @Test
    void submitDoesNotRetryUnlessCallerOptsIn() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        when(executionService.execute(pinFor("payment.once"), anyMap(), any(ProcessExecutionOptions.class)))
            .thenThrow(new IllegalStateException("uncertain outcome"));
        InvocationFixture fixture = fixture(repository, executionService);
        AsyncInvocationService service = fixture.service();
        AsyncInvocationSubmitRequest request = new AsyncInvocationSubmitRequest("inv-once-1", Collections.emptyMap(),
                aliasRouting("production", null), null, null);

        AsyncInvocationResponse accepted = service.submit("payment.once", request);
        fixture.worker().dispatchQueuedInvocations();
        AsyncInvocationResponse result = service.get("inv-once-1").orElseThrow();

        assertThat(accepted.maxAttempts()).isEqualTo(1);
        assertThat(result.status()).isEqualTo(AsyncInvocationStatus.DEAD_LETTER);
        assertThat(result.currentAttemptCount()).isEqualTo(1);
        verify(executionService).execute(pinFor("payment.once"), anyMap(), any(ProcessExecutionOptions.class));
    }

    @Test
    void unencodableResultRetainsExecutionEvidenceAndNeverRetriesTheBusinessAction() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        ProcessExecutionResponse invalid = new ProcessExecutionResponse(true, "Done", "trace-nan", "inv-nan",
                "payment.output", 12L, response(true, "trace-nan", "v1").routing(), null, Map.of("output", Double.NaN),
                null, null);
        when(executionService.execute(pinFor("payment.output"), anyMap(), any(ProcessExecutionOptions.class)))
            .thenReturn(invalid);
        InvocationFixture fixture = fixture(repository, executionService);
        AsyncInvocationService service = fixture.service();

        service.submit("payment.output", request("inv-nan", 3, 0L));
        fixture.worker().dispatchQueuedInvocations();

        AsyncInvocationResponse result = service.get("inv-nan").orElseThrow();
        assertThat(result.status()).isEqualTo(AsyncInvocationStatus.DEAD_LETTER);
        assertThat(result.currentAttemptCount()).isEqualTo(1);
        assertThat(result.errorCode()).isEqualTo("ASYNC_RESULT_ENCODING_FAILED");
        assertThat(result.traceId()).isEqualTo("trace-nan");
        assertThat(result.durationMs()).isEqualTo(12L);
        verify(executionService).execute(pinFor("payment.output"), anyMap(), any(ProcessExecutionOptions.class));
    }

    @Test
    void asyncRepresentationPromotesStructuredFailureCode() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        ProcessExecutionResponse engineResponse = response(false, "trace-failure", "v2");
        when(executionService.execute(pinFor("payment.structured"), anyMap(), any(ProcessExecutionOptions.class)))
            .thenReturn(engineResponse);
        AsyncInvocationService service = service(repository, executionService);

        service.submit("payment.structured", request("inv-structured-1", 1, 0L));
        AsyncInvocationResponse result = service.get("inv-structured-1").orElseThrow();

        assertThat(result.status()).isEqualTo(AsyncInvocationStatus.DEAD_LETTER);
        assertThat(result.errorCode()).isEqualTo("CF_EXEC_004");
        assertThat(result.error()).isEqualTo("Process execution failed");
    }

    @Test
    void retryDelayIsDurableAndDoesNotSleepOrImmediatelyRedispatch() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        when(executionService.execute(pinFor("payment.delayed"), anyMap(), any(ProcessExecutionOptions.class)))
            .thenThrow(new IllegalStateException("retry later"));
        InvocationFixture fixture = fixture(repository, executionService);
        AsyncInvocationService service = fixture.service();
        long beforeSubmit = System.currentTimeMillis();

        service.submit("payment.delayed", request("inv-delayed-1", 2, 60000L));
        fixture.worker().dispatchQueuedInvocations();

        AsyncInvocationResponse retry = service.get("inv-delayed-1").orElseThrow();
        assertThat(retry.status()).isEqualTo(AsyncInvocationStatus.QUEUED);
        assertThat(retry.currentAttemptCount()).isEqualTo(1);
        assertThat(Instant.parse(retry.nextAttemptAt()).toEpochMilli()).isGreaterThanOrEqualTo(beforeSubmit + 60000L);
        verify(executionService).execute(pinFor("payment.delayed"), anyMap(), any(ProcessExecutionOptions.class));
    }

    @Test
    void submitRejectsUnboundedRetryPolicy() {
        AsyncInvocationService service =
                serviceWithoutDispatch(repository(), mock(PublishedProcessExecutionService.class));
        AsyncInvocationSubmitRequest tooManyAttempts = request("inv-too-many", 101, 0L);
        AsyncInvocationSubmitRequest excessiveDelay = request("inv-too-late", 3, TimeUnit.DAYS.toMillis(7) + 1L);

        assertThatThrownBy(() -> service.submit("payment.invalid", tooManyAttempts))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("maxAttempts must be between 1 and 100");
        assertThatThrownBy(() -> service.submit("payment.invalid", excessiveDelay))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("retryDelayMs must be between 0 and 604800000");
    }

    @Test
    void submitUsesRoutingInputsForAdmissionWithoutPersistingRawValues() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        when(executionService.resolveAliasPin(eq("payment.sensitive"), eq(ProcessRef.DEFAULT_NAMESPACE),
                eq("production"), any(AliasRoutingOptions.class)))
            .thenReturn(aliasPin("payment.sensitive", ProcessRef.DEFAULT_NAMESPACE, "production", "v2", 9L));
        AsyncInvocationService service = serviceWithoutDispatch(repository, executionService);
        AsyncInvocationSubmitRequest request = new AsyncInvocationSubmitRequest("inv-sensitive-route",
                Map.of("amount", 100),
                new ExecutionRoutingRequest(null, "production", "sensitive-user-key", Map.of("region", "private-region")),
                1, 0L);

        service.submit("payment.sensitive", request);

        ArgumentCaptor<AliasRoutingOptions> routing = ArgumentCaptor.forClass(AliasRoutingOptions.class);
        verify(executionService)
            .resolveAliasPin(eq("payment.sensitive"), eq(ProcessRef.DEFAULT_NAMESPACE), eq("production"),
                    routing.capture());
        assertThat(routing.getValue().routingKey()).isEqualTo("sensitive-user-key");
        assertThat(routing.getValue().attributes()).containsExactlyEntriesOf(Map.of("region", "private-region"));
        assertThat(repository.findById("inv-sensitive-route").orElseThrow().getRoutingJson())
            .doesNotContain("sensitive-user-key", "private-region", "attributes", "routingKey")
            .contains("effectiveVersion", "routeRevision", "target");
    }

    @Test
    void submitUsesThePersistedInvocationIdAsTheDefaultCohortKey() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        when(executionService.resolveAliasPin(eq("payment.default-cohort"), eq(ProcessRef.DEFAULT_NAMESPACE),
                eq("production"), any(AliasRoutingOptions.class)))
            .thenReturn(aliasPin("payment.default-cohort", ProcessRef.DEFAULT_NAMESPACE, "production", "v2", 10L));
        AsyncInvocationService service = serviceWithoutDispatch(repository, executionService);
        AsyncInvocationSubmitRequest request = new AsyncInvocationSubmitRequest("inv-default-cohort", Map.of(),
                new ExecutionRoutingRequest(null, "production", null, Map.of("tier", "private")), 1, 0L);

        service.submit("payment.default-cohort", request);

        ArgumentCaptor<AliasRoutingOptions> routing = ArgumentCaptor.forClass(AliasRoutingOptions.class);
        verify(executionService)
            .resolveAliasPin(eq("payment.default-cohort"), eq(ProcessRef.DEFAULT_NAMESPACE), eq("production"),
                    routing.capture());
        assertThat(routing.getValue().routingKey()).isEqualTo("inv-default-cohort");
        assertThat(routing.getValue().attributes()).containsExactlyEntriesOf(Map.of("tier", "private"));
        assertThat(repository.findById("inv-default-cohort").orElseThrow().getRoutingJson())
            .doesNotContain("private", "attributes", "routingKey")
            .contains("effectiveVersion", "routeRevision", "target");
    }

    @Test
    void submitRejectsAliasRoutingOptionsForExactVersionBeforePersisting() {
        AsyncInvocationRepository repository = repository();
        AsyncInvocationService service =
                serviceWithoutDispatch(repository, mock(PublishedProcessExecutionService.class));
        AsyncInvocationSubmitRequest request = new AsyncInvocationSubmitRequest("inv-version-route",
                Map.of("amount", 100), new ExecutionRoutingRequest("v1", null, "user-42", Map.of()), 1, 0L);

        assertThatThrownBy(() -> service.submit("payment.versioned", request))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("routingKey and attributes require an alias route");
        assertThat(repository.findById("inv-version-route")).isEmpty();
    }

    @Test
    void submitRejectsMissingRoutingBeforePersistingTheDurableRequest() {
        AsyncInvocationRepository repository = repository();
        AsyncInvocationService service =
                serviceWithoutDispatch(repository, mock(PublishedProcessExecutionService.class));
        AsyncInvocationSubmitRequest request =
                new AsyncInvocationSubmitRequest("inv-missing-route", null, null, null, null);

        assertThatThrownBy(() -> service.submit("payment.missing-route", request))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("routing with exactly one of version or alias is required");
        assertThat(repository.findById("inv-missing-route")).isEmpty();
    }

    @Test
    void submitRejectsAnOmittedRequestWithoutCreatingASentinelPayload() {
        AsyncInvocationRepository repository = repository();
        AsyncInvocationService service =
                serviceWithoutDispatch(repository, mock(PublishedProcessExecutionService.class));

        assertThatThrownBy(() -> service.submit("payment.missing-body", null))
            .isInstanceOf(InvalidAsyncInvocationRequestException.class)
            .hasMessage("routing with exactly one of version or alias is required");
        verify(repository, never()).save(any(AsyncInvocationEntity.class));
    }

    @Test
    void submitRejectsUnreadableParamsBeforePersistenceOrAliasAdmission() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        AsyncInvocationService service = serviceWithoutDispatch(repository, executionService);
        AsyncInvocationSubmitRequest request = new AsyncInvocationSubmitRequest("inv-unreadable",
                Map.of("x".repeat(513), true), aliasRouting("production", null), 1, 0L);

        assertThatThrownBy(() -> service.submit("payment.invalid", request))
            .isInstanceOf(InvalidAsyncInvocationRequestException.class);
        verifyNoInteractions(executionService);
        verify(repository, never()).save(any(AsyncInvocationEntity.class));
    }

    @Test
    void submitRejectsMalformedUnicodeBeforeLookupPersistenceOrAliasAdmission() {
        AsyncInvocationRepository repository = mock(AsyncInvocationRepository.class);
        AsyncInvocationStore store = mock(AsyncInvocationStore.class);
        AsyncInvocationWorker worker = mock(AsyncInvocationWorker.class);
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        AsyncInvocationService service = new AsyncInvocationService(repository, store, worker, executionService);
        for (char surrogate : new char[] {(char) 0xD800, (char) 0xDC00}) {
            String malformed = String.valueOf(surrogate);
            for (Map<String, Object> params :
                    List.<Map<String, Object>>of(Map.of("value", malformed), Map.of(malformed, "value"),
                            Map.of("nested", Map.of(malformed, "value")),
                            Map.of("nested", List.of(Map.of("value", malformed))))) {
                AsyncInvocationSubmitRequest request =
                        new AsyncInvocationSubmitRequest("inv-invalid-unicode", params, aliasRouting("production", null),
                                1, 0L);

                assertThatThrownBy(() -> service.submit("payment.invalid", request))
                    .isInstanceOf(InvalidAsyncInvocationRequestException.class)
                    .hasMessage("Async invocation request must be valid Unicode")
                    .hasCauseInstanceOf(IllegalArgumentException.class);
                verifyNoInteractions(repository, store, worker, executionService);
            }
        }
    }

    @Test
    void missingAliasPinIsDeadLetteredWithoutResolvingCurrentRouting() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        AsyncInvocationEntity queued = queued("inv-missing-pin", "payment.invalid");
        queued.setRoutingJson("{\"namespace\":\"default\",\"alias\":\"production\"}");
        repository.save(queued);
        InvocationFixture fixture = fixture(repository, executionService);
        AsyncInvocationService service = fixture.service();

        fixture.worker().dispatchQueuedInvocations();

        AsyncInvocationResponse result = service.get("inv-missing-pin").orElseThrow();
        assertThat(result.status()).isEqualTo(AsyncInvocationStatus.DEAD_LETTER);
        assertThat(result.errorCode()).isEqualTo("INVALID_ASYNC_INVOCATION_PAYLOAD");
        verifyNoInteractions(executionService);
    }

    @Test
    void contradictoryPersistedRoutingIsDeadLetteredBeforeExecution() {
        for (String routing :
                List.of("{\"namespace\":\"default\",\"version\":\"v1\",\"effectiveVersion\":\"v2\"}",
                        "{\"namespace\":\"default\",\"version\":\"v1\",\"alias\":\"production\"}",
                        "{\"namespace\":\"default\",\"effectiveVersion\":\"v1\"}")) {
            AsyncInvocationRepository repository = repository();
            PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
            AsyncInvocationEntity queued = queued("inv-conflicting-route", "payment.invalid");
            queued.setRoutingJson(routing);
            repository.save(queued);
            InvocationFixture fixture = fixture(repository, executionService);
            AsyncInvocationService service = fixture.service();

            fixture.worker().dispatchQueuedInvocations();

            AsyncInvocationResponse result = service.get("inv-conflicting-route").orElseThrow();
            assertThat(result.status()).isEqualTo(AsyncInvocationStatus.DEAD_LETTER);
            assertThat(result.errorCode()).isEqualTo("INVALID_ASYNC_INVOCATION_PAYLOAD");
            assertThat(result.routing()).isNull();
            verifyNoInteractions(executionService);
        }
    }

    @Test
    void invalidPinnedRevisionIsDeadLetteredWithoutCallingEngine() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        AsyncInvocationEntity queued = queued("inv-invalid-revision", "payment.invalid");
        queued.setRoutingJson(
                "{\"namespace\":\"default\",\"alias\":\"production\","
                + "\"effectiveVersion\":\"v1\",\"routeRevision\":1.5,\"target\":\"CANDIDATE\"}");
        repository.save(queued);
        InvocationFixture fixture = fixture(repository, executionService);
        AsyncInvocationService service = fixture.service();

        fixture.worker().dispatchQueuedInvocations();

        AsyncInvocationResponse result = service.get("inv-invalid-revision").orElseThrow();
        assertThat(result.status()).isEqualTo(AsyncInvocationStatus.DEAD_LETTER);
        assertThat(result.errorCode()).isEqualTo("INVALID_ASYNC_INVOCATION_PAYLOAD");
        verify(executionService, never())
            .execute(any(PublishedProcessExecutionService.AliasPin.class), anyMap(), any(ProcessExecutionOptions.class));
    }

    @Test
    void submitCanonicalizesOmittedNamespaceBeforePersistence() {
        AsyncInvocationRepository repository = repository();
        AsyncInvocationService service =
                serviceWithoutDispatch(repository, mock(PublishedProcessExecutionService.class));

        AsyncInvocationResponse accepted = service.submit("payment.default-scope", request("inv-default-scope", 1, 0L));

        assertThat(accepted.routing().namespace()).isEqualTo(ProcessRef.DEFAULT_NAMESPACE);
        assertThat(accepted.routing().requestedAlias()).isEqualTo("production");
        assertThat(repository.findById("inv-default-scope"))
            .get()
            .extracting(AsyncInvocationEntity::getRoutingJson)
            .asString()
            .contains("\"namespace\":\"default\"");
    }

    @Test
    void repeatedSubmissionRequiresTheSameRequestForAnInvocationId() {
        AsyncInvocationRepository repository = repository();
        AsyncInvocationService service =
                serviceWithoutDispatch(repository, mock(PublishedProcessExecutionService.class));
        AsyncInvocationSubmitRequest first = request("inv-idempotent", 1, 0L);
        AsyncInvocationSubmitRequest same = request("inv-idempotent", 1, 0L);
        AsyncInvocationSubmitRequest different = new AsyncInvocationSubmitRequest("inv-idempotent",
                Map.of("amount", 200), aliasRouting("production", null), 1, 0L);

        AsyncInvocationResponse created = service.submit("payment.approve", first);
        AsyncInvocationResponse duplicate = service.submit("payment.approve", same);

        assertThat(duplicate).isEqualTo(created);
        assertThatThrownBy(() -> service.submit("payment.approve", different))
            .isInstanceOf(AsyncInvocationService.AsyncInvocationConflictException.class)
            .hasMessage("invocationId is already bound to a different async request: " + "inv-idempotent");
    }

    @Test
    void repeatedSubmissionDistinguishesSignedZeroAfterPayloadPersistence() {
        var repository = repository();
        var service = serviceWithoutDispatch(repository, mock(PublishedProcessExecutionService.class));
        var codec = new AsyncInvocationPayloadCodec();
        var routing = aliasRouting("production", null);
        var negative = new AsyncInvocationSubmitRequest("inv-signed-zero",
                codec.readMap("paramsJson", "{\"amount\":-0.0000}"), routing, 1, 0L);
        var same = new AsyncInvocationSubmitRequest("inv-signed-zero",
                codec.readMap("paramsJson", "{\"amount\":-0.00000e1}"), routing, 1, 0L);
        var positive = new AsyncInvocationSubmitRequest("inv-signed-zero", codec.readMap("paramsJson", "{\"amount\":0}"),
                routing, 1, 0L);
        var accepted = service.submit("payment.approve", negative);
        assertThat(service.submit("payment.approve", same)).isEqualTo(accepted);
        assertThatThrownBy(() -> service.submit("payment.approve", positive))
            .isInstanceOf(AsyncInvocationService.AsyncInvocationConflictException.class);
    }

    @Test
    void repeatedSubmissionIncludesRoutingInputsWithoutPersistingTheirRawValues() {
        var repository = repository();
        var execution = mock(PublishedProcessExecutionService.class);
        var service = serviceWithoutDispatch(repository, execution);
        var routing = new ExecutionRoutingRequest(null, "production", "private-key", Map.of("region", "private-region"));
        var first = new AsyncInvocationSubmitRequest("inv-routing", Map.of("amount", 100), routing, 1, 0L);
        var accepted = service.submit("payment.approve", first);
        assertThat(service.submit("payment.approve", first)).isEqualTo(accepted);
        for (var changed :
                List.of(new ExecutionRoutingRequest(null, "production", "other-key", routing.attributes()),
                        new ExecutionRoutingRequest(null, "production", routing.routingKey(),
                                Map.of("region", "other-region")))) {
            assertThatThrownBy(() -> service.submit("payment.approve",
                    new AsyncInvocationSubmitRequest("inv-routing", first.params(), changed, 1, 0L)))
                .isInstanceOf(AsyncInvocationService.AsyncInvocationConflictException.class);
        }
        var stored = repository.findById("inv-routing").orElseThrow();
        assertThat(stored.getRequestFingerprint()).matches("[a-f0-9]{64}");
        assertThat(stored.getRoutingJson()).doesNotContain("private-key", "private-region", "attributes", "routingKey");
        verify(execution, times(1)).resolveAliasPin(anyString(), anyString(), anyString(),
                any(AliasRoutingOptions.class));
    }

    @Test
    void replayNormalizesDefaultsAndKeepsTheOriginalPinAfterAliasChanges() {
        var repository = repository();
        var execution = mock(PublishedProcessExecutionService.class);
        var service = serviceWithoutDispatch(repository, execution);
        var request = new AsyncInvocationSubmitRequest("inv-defaults", Map.of("amount", 100),
                aliasRouting("production", null), null, null);
        var accepted = service.submit("payment.approve", request);
        when(execution.resolveAliasPin(anyString(), anyString(), anyString(), any(AliasRoutingOptions.class)))
            .thenThrow(new AssertionError("Replay must not resolve a moving Alias"));
        var explicit = new AsyncInvocationSubmitRequest("inv-defaults", Map.of("amount", new BigDecimal("100")),
                aliasRouting("production", "inv-defaults"), accepted.maxAttempts(), accepted.retryDelayMs());
        assertThat(service.submit("payment.approve", explicit)).isEqualTo(accepted);
    }

    @Test
    void concurrentInsertCollisionChecksTheCompleteAdmissionIdentity() {
        var repository = repository();
        var firstService = serviceWithoutDispatch(repository, mock(PublishedProcessExecutionService.class));
        var first = new AsyncInvocationSubmitRequest("inv-insert-race", Map.of("amount", 100),
                new ExecutionRoutingRequest(null, "production", "key", Map.of("region", "CN")), 1, 0L);
        var accepted = firstService.submit("payment.approve", first);
        var stored = repository.findById("inv-insert-race").orElseThrow();
        for (boolean sameIntent : List.of(true, false)) {
            var racedRepository = mock(AsyncInvocationRepository.class);
            when(racedRepository.findById("inv-insert-race")).thenReturn(Optional.empty()).thenReturn(Optional.of(
                    stored));
            var store = mock(AsyncInvocationStore.class);
            Mockito
                .doThrow(new DataIntegrityViolationException("duplicate ID"))
                .when(store)
                .insert(any(AsyncInvocationEntity.class));
            var execution = mock(PublishedProcessExecutionService.class);
            stubAliasResolution(execution);
            var worker = mock(AsyncInvocationWorker.class);
            var service = new AsyncInvocationService(racedRepository, store, worker, execution);
            var request = new AsyncInvocationSubmitRequest(first.invocationId(), first.params(),
                    new ExecutionRoutingRequest(null, "production", "key", Map.of("region", sameIntent ? "CN" : "US")),
                    1, 0L);
            if (sameIntent) {
                assertThat(service.submit("payment.approve", request)).isEqualTo(accepted);
            } else {
                assertThatThrownBy(() -> service.submit("payment.approve", request))
                    .isInstanceOf(AsyncInvocationService.AsyncInvocationConflictException.class);
            }
            verifyNoInteractions(worker);
        }
    }

    @Test
    void invalidParamsPayloadIsDeadLetteredWithoutCallingEngine() {
        for (String json : new String[] {null, "", " \t\n", "{", "null", "[]"}) {
            AsyncInvocationRepository repository = repository();
            PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
            AsyncInvocationEntity queued = queued("inv-invalid-params", "payment.bad-payload");
            queued.setParamsJson(json);
            repository.save(queued);
            InvocationFixture fixture = fixture(repository, executionService);
            AsyncInvocationService service = fixture.service();

            fixture.worker().dispatchQueuedInvocations();

            AsyncInvocationResponse result = service.get("inv-invalid-params").orElseThrow();
            assertThat(result.status()).isEqualTo(AsyncInvocationStatus.DEAD_LETTER);
            assertThat(result.currentAttemptCount()).isEqualTo(1);
            assertThat(result.error()).isEqualTo("Invalid async invocation paramsJson JSON payload");
            verifyNoInteractions(executionService);
        }
    }

    @Test
    void invalidRoutingPayloadIsDeadLetteredWithoutCallingEngine() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        AsyncInvocationEntity queued = queued("inv-invalid-routing", "payment.bad-route");
        queued.setRoutingJson("[");
        repository.save(queued);
        InvocationFixture fixture = fixture(repository, executionService);
        AsyncInvocationService service = fixture.service();

        fixture.worker().dispatchQueuedInvocations();

        AsyncInvocationResponse result = service.get("inv-invalid-routing").orElseThrow();
        assertThat(result.status()).isEqualTo(AsyncInvocationStatus.DEAD_LETTER);
        assertThat(result.currentAttemptCount()).isEqualTo(1);
        assertThat(result.error()).isEqualTo("Invalid async invocation routingJson JSON payload");
        verify(executionService, never())
            .execute(any(PublishedProcessExecutionService.AliasPin.class), anyMap(), any(ProcessExecutionOptions.class));
    }

    @Test
    void retryUsesVersionPinnedBeforeTheFirstEngineCallThrows() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        ProcessExecutionResponse secondResponse = response(true, "trace-second", "v2");
        when(executionService.execute(pinFor("payment.canary"), anyMap(), any(ProcessExecutionOptions.class)))
            .thenThrow(new IllegalStateException("connection interrupted"))
            .thenReturn(secondResponse);
        InvocationFixture fixture = fixture(repository, executionService);
        AsyncInvocationService service = fixture.service();
        when(executionService.resolveAliasPin("payment.canary", "default", "production",
                new AliasRoutingOptions("inv-canary-1")))
            .thenReturn(aliasPin("payment.canary", "default", "production", "v2", 7L, ProcessAliasTarget.CANDIDATE));

        service.submit("payment.canary", request("inv-canary-1", 2, 0L));
        fixture.worker().dispatchQueuedInvocations();
        AsyncInvocationResponse result = service.get("inv-canary-1").orElseThrow();
        AsyncInvocationResponse replay = service.submit("payment.canary", request("inv-canary-1", 2, 0L));

        assertThat(result.status()).isEqualTo(AsyncInvocationStatus.SUCCEEDED);
        assertThat(replay).isEqualTo(result);
        assertThat(result.routing().effectiveVersion()).isEqualTo("v2");
        assertThat(result.routing().requestedAlias()).isEqualTo("production");
        assertThat(result.routing().requestedVersion()).isNull();
        assertThat(result.routing().alias()).isEqualTo("production");
        assertThat(result.routing().routeRevision()).isEqualTo("7");
        assertThat(result.routing().target()).isEqualTo(ProcessAliasTarget.CANDIDATE);
        ArgumentCaptor<PublishedProcessExecutionService.AliasPin> pins =
                ArgumentCaptor.forClass(PublishedProcessExecutionService.AliasPin.class);
        verify(executionService, times(2)).execute(pins.capture(), anyMap(), any(ProcessExecutionOptions.class));
        assertThat(pins.getAllValues()).allSatisfy(pin -> {
            assertThat(pin.alias().code()).isEqualTo("payment.canary");
            assertThat(pin.version()).isEqualTo("v2");
            assertThat(pin.routeRevision()).isEqualTo(7L);
            assertThat(pin.target()).isEqualTo(ProcessAliasTarget.CANDIDATE);
        });
        verify(executionService)
            .resolveAliasPin("payment.canary", "default", "production", new AliasRoutingOptions("inv-canary-1"));
    }

    @Test
    void asyncRepresentationDoesNotExposeInternalRetryReference() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        ProcessExecutionResponse engineResponse = response(true, "trace-safe-route", "v2")
            .withRouting(new ExecutionRoutingResponse("default", "v2", null, "v2", null, null, null));
        when(executionService.execute(pinFor("payment.safe-route"), anyMap(), any(ProcessExecutionOptions.class)))
            .thenReturn(engineResponse);
        AsyncInvocationService service = service(repository, executionService);
        when(executionService.resolveAliasPin("payment.safe-route", "default", "production",
                new AliasRoutingOptions("inv-safe-route")))
            .thenReturn(aliasPin("payment.safe-route", "default", "production", "v2", 7L));
        AsyncInvocationSubmitRequest request = new AsyncInvocationSubmitRequest("inv-safe-route", Map.of("amount", 100),
                aliasRouting("production", null), 1, 0L);

        service.submit("payment.safe-route", request);
        AsyncInvocationResponse result = service.get("inv-safe-route").orElseThrow();

        ExecutionRoutingResponse publicRouting = result.routing();
        assertThat(publicRouting.requestedAlias()).isEqualTo("production");
        assertThat(publicRouting.effectiveVersion()).isEqualTo("v2");
        assertThat(publicRouting.requestedVersion()).isNull();
        assertThat(result.response().routing()).isEqualTo(publicRouting);
        assertThat(result.payloadErrors()).isNull();
    }

    @Test
    void requeueRunsDeadLetterInvocationAgain() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        ProcessExecutionResponse engineResponse = response(true, "trace-2", "v1");
        when(executionService.execute(pinFor("payment.retry"), anyMap(), any(ProcessExecutionOptions.class)))
            .thenReturn(engineResponse);
        AsyncInvocationEntity deadLetter = deadLetter("inv-retry-1", "payment.retry");
        repository.save(deadLetter);
        AsyncInvocationService service = service(repository, executionService);

        AsyncInvocationResponse accepted = service.requeue("inv-retry-1", 0).orElseThrow();
        AsyncInvocationResponse result = service.get("inv-retry-1").orElseThrow();

        assertThat(accepted.status()).isEqualTo(AsyncInvocationStatus.QUEUED);
        assertThat(result.status()).isEqualTo(AsyncInvocationStatus.SUCCEEDED);
        assertThat(result.currentAttemptCount()).isEqualTo(1);
        assertThat(result.traceId()).isEqualTo("trace-2");
    }

    @Test
    void listFiltersByProcessCodeAndStatus() {
        AsyncInvocationRepository repository = mock(AsyncInvocationRepository.class);
        AsyncInvocationEntity deadLetter = deadLetter("inv-list-1", "payment.fail");
        List<AsyncInvocationSummaryProjection> content = List.of(AsyncInvocationTestStore.summary(deadLetter));
        when(repository.findByProcessCodeAndStatus(eq("payment.fail"), eq(AsyncInvocationService.STATUS_DEAD_LETTER),
                any(PageRequest.class)))
            .thenReturn(new PageImpl<>(content, PageRequest.of(1, 5), 6));
        AsyncInvocationService service = service(repository, mock(PublishedProcessExecutionService.class));

        AsyncInvocationListResponse response =
                service.list(AsyncInvocationService.STATUS_DEAD_LETTER, "payment.fail", 2, 5);

        assertThat(response.total()).isEqualTo(6L);
        assertThat(response.page()).isEqualTo(2);
        assertThat(response.pageSize()).isEqualTo(5);
        verify(repository)
            .findByProcessCodeAndStatus(eq("payment.fail"), eq(AsyncInvocationService.STATUS_DEAD_LETTER),
                    eq(PageRequest.of(1, 5, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("invocationId")))));
    }

    @Test
    void dispatchAndRecoveryUseDeterministicDatabaseOrdering() {
        AsyncInvocationRepository repository = mock(AsyncInvocationRepository.class);
        when(repository.findReadyInvocationIds(anyString(), anyLong(), any(PageRequest.class))).thenReturn(List.of());
        when(repository.findExpiredRecoveryCandidates(anyString(), anyLong(), any(PageRequest.class))).thenReturn(List.of());
        InvocationFixture fixture = fixture(repository, mock(PublishedProcessExecutionService.class));

        fixture.worker().dispatchQueuedInvocations();
        fixture.worker().recoverExpiredRunningInvocations();

        ArgumentCaptor<PageRequest> dispatchPage = ArgumentCaptor.forClass(PageRequest.class);
        ArgumentCaptor<PageRequest> recoveryPage = ArgumentCaptor.forClass(PageRequest.class);
        verify(repository).findReadyInvocationIds(eq(AsyncInvocationService.STATUS_QUEUED), anyLong(),
                dispatchPage.capture());
        verify(repository)
            .findExpiredRecoveryCandidates(eq(AsyncInvocationService.STATUS_RUNNING), anyLong(), recoveryPage.capture());
        assertThat(dispatchPage.getValue().getSort())
            .containsExactly(Sort.Order.asc("availableAt"), Sort.Order.asc("createdAt"), Sort.Order.asc("invocationId"));
        assertThat(recoveryPage.getValue().getSort())
            .containsExactly(Sort.Order.asc("leaseUntil"), Sort.Order.asc("createdAt"), Sort.Order.asc("invocationId"));
    }

    @Test
    void detailDecodesResultWhileListOnlyExposesRoutingPayloadErrors() {
        AsyncInvocationRepository repository = repository();
        AsyncInvocationEntity entity = succeeded("inv-corrupt-result", "payment.done");
        entity.setRoutingJson("{");
        entity.setResultJson("{");
        repository.save(entity);
        AsyncInvocationService service =
                serviceWithoutDispatch(repository, mock(PublishedProcessExecutionService.class));

        AsyncInvocationResponse result = service.get("inv-corrupt-result").orElseThrow();
        Map<String, String> payloadErrors = result.payloadErrors();
        AsyncInvocationListResponse page = service.list(null, null, 1, 20);
        Map<String, String> listedErrors = page.data().get(0).payloadErrors();

        assertThat(result.response()).isNull();
        assertThat(payloadErrors)
            .containsEntry("routingJson", "Invalid async invocation routingJson JSON payload")
            .containsEntry("resultJson", "Invalid async invocation resultJson JSON payload");
        assertThat(listedErrors)
            .containsOnlyKeys("routingJson")
            .containsEntry("routingJson", "Invalid async invocation routingJson JSON payload");
    }

    @Test
    void getExposesSemanticallyInvalidRoutingWithoutCreatingAPartialSnapshot() {
        AsyncInvocationRepository repository = repository();
        AsyncInvocationEntity entity = succeeded("inv-routing-without-namespace", "payment.done");
        entity.setRoutingJson("{\"alias\":\"production\"}");
        entity.setResultJson(null);
        repository.save(entity);
        AsyncInvocationService service =
                serviceWithoutDispatch(repository, mock(PublishedProcessExecutionService.class));

        AsyncInvocationResponse result = service.get("inv-routing-without-namespace").orElseThrow();

        assertThat(result.routing()).isNull();
        assertThat(result.payloadErrors()).containsEntry("routingJson",
                "Invalid async invocation routingJson JSON payload");
    }

    @Test
    void healthReportsQueueCountsAndExpiredRunningTasks() {
        AsyncInvocationRepository repository = repository();
        AsyncInvocationEntity ready = queued("inv-health-queued", "payment.health");
        ready.setAvailableAt(System.currentTimeMillis() - 5000L);
        repository.save(ready);
        AsyncInvocationEntity delayed = queued("inv-health-delayed", "payment.health");
        delayed.setAvailableAt(System.currentTimeMillis() + 60000L);
        repository.save(delayed);
        repository.save(running("inv-health-running", "payment.health", 1));
        repository.save(deadLetter("inv-health-dead", "payment.health"));
        AsyncInvocationService service =
                serviceWithoutDispatch(repository, mock(PublishedProcessExecutionService.class));

        AsyncInvocationHealthResponse health = service.health();

        assertThat(health.status()).isEqualTo("degraded");
        assertThat(health.queuedCount()).isEqualTo(2L);
        assertThat(health.readyQueuedCount()).isEqualTo(1L);
        assertThat(health.oldestReadyAgeMs()).isGreaterThanOrEqualTo(4000L);
        assertThat(health.delayedQueuedCount()).isEqualTo(1L);
        assertThat(health.runningCount()).isEqualTo(1L);
        assertThat(health.deadLetterCount()).isEqualTo(1L);
        assertThat(health.expiredRunningCount()).isEqualTo(1L);
    }

    @Test
    void healthDegradesForExpiredLeaseWithoutDeadLetters() {
        AsyncInvocationRepository repository = repository();
        repository.save(running("inv-health-expired", "payment.health", 1));
        AsyncInvocationService service =
                serviceWithoutDispatch(repository, mock(PublishedProcessExecutionService.class));

        AsyncInvocationHealthResponse health = service.health();

        assertThat(health.status()).isEqualTo("degraded");
        assertThat(health.deadLetterCount()).isZero();
        assertThat(health.expiredRunningCount()).isEqualTo(1L);
    }

    @Test
    void requeueDeadLettersResetsBatchAndDispatchesAgain() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        ProcessExecutionResponse engineResponse = response(true, "trace-batch-requeue", "v1");
        when(executionService.execute(pinFor("payment.batch"), anyMap(), any(ProcessExecutionOptions.class)))
            .thenReturn(engineResponse);
        repository.save(deadLetter("inv-batch-1", "payment.batch"));
        repository.save(deadLetter("inv-batch-2", "payment.batch"));
        repository.save(deadLetter("inv-other-flow", "payment.other"));
        AsyncInvocationService service = service(repository, executionService);

        AsyncInvocationDeadLetterRequeueResponse response = service.requeueDeadLetters(
                new AsyncInvocationDeadLetterRequeueRequest(List.of(new AsyncInvocationDeadLetterRequeueRequest.Invocation("i"
                                + "nv-batch-1", 0),
                        new AsyncInvocationDeadLetterRequeueRequest.Invocation("inv-batch-2", 0))));

        assertThat(response.requeuedInvocationIds()).containsExactly("inv-batch-1", "inv-batch-2");
        assertThat(response.conflictedInvocationIds()).isEmpty();
        assertThat(service.get("inv-batch-1").orElseThrow().status()).isEqualTo(AsyncInvocationStatus.SUCCEEDED);
        assertThat(service.get("inv-batch-2").orElseThrow().status()).isEqualTo(AsyncInvocationStatus.SUCCEEDED);
        assertThat(service.get("inv-other-flow").orElseThrow().status()).isEqualTo(AsyncInvocationStatus.DEAD_LETTER);
        verify(executionService, times(2)).execute(pinFor("payment.batch"), anyMap(), any(ProcessExecutionOptions.class));
    }

    @Test
    void staleRedriveCannotExecuteTheNextDeadLetterGeneration() {
        AsyncInvocationRepository repository = repository();
        AsyncInvocationEntity invocation = deadLetter("inv-generation", "payment.fail");
        repository.save(invocation);
        AsyncInvocationService service =
                serviceWithoutDispatch(repository, mock(PublishedProcessExecutionService.class));
        service.requeue("inv-generation", 0).orElseThrow();
        invocation = repository.findById("inv-generation").orElseThrow();
        invocation.setStatus(AsyncInvocationService.STATUS_DEAD_LETTER);
        repository.save(invocation);

        assertThatThrownBy(() -> service.requeue("inv-generation", 0))
            .isInstanceOf(AsyncInvocationService.AsyncInvocationConflictException.class);
        AsyncInvocationEntity retained = repository.findById("inv-generation").orElseThrow();
        assertThat(retained.getRedriveCount()).isEqualTo(1);
        assertThat(retained.getStatus()).isEqualTo(AsyncInvocationService.STATUS_DEAD_LETTER);
        service.requeue("inv-generation", 1).orElseThrow();
        AsyncInvocationEntity requeued = repository.findById("inv-generation").orElseThrow();
        assertThat(requeued.getRedriveCount()).isEqualTo(2);
        assertThat(requeued.getStatus()).isEqualTo(AsyncInvocationService.STATUS_QUEUED);
    }

    @Test
    void repeatedBatchKeepsOriginalMembersAndGenerations() {
        AsyncInvocationRepository repository = repository();
        AsyncInvocationEntity original = deadLetter("inv-selected", "payment.fail");
        repository.save(original);
        AsyncInvocationService service =
                serviceWithoutDispatch(repository, mock(PublishedProcessExecutionService.class));
        var request = new AsyncInvocationDeadLetterRequeueRequest(List.of(
                new AsyncInvocationDeadLetterRequeueRequest.Invocation("inv-selected", 0)));
        assertThat(service.requeueDeadLetters(request).requeuedInvocationIds()).containsExactly("inv-selected");
        original = repository.findById("inv-selected").orElseThrow();
        original.setStatus(AsyncInvocationService.STATUS_DEAD_LETTER);
        repository.save(original);
        repository.save(deadLetter("inv-arrived-later", "payment.fail"));

        var repeated = service.requeueDeadLetters(request);
        assertThat(repeated.requeuedInvocationIds()).isEmpty();
        assertThat(repeated.conflictedInvocationIds()).containsExactly("inv-selected");
        AsyncInvocationEntity retained = repository.findById("inv-selected").orElseThrow();
        assertThat(retained.getRedriveCount()).isEqualTo(1);
        assertThat(retained.getStatus()).isEqualTo(AsyncInvocationService.STATUS_DEAD_LETTER);
        AsyncInvocationResponse unselected = service.get("inv-arrived-later").orElseThrow();
        assertThat(unselected.redriveCount()).isZero();
        assertThat(unselected.status()).isEqualTo(AsyncInvocationStatus.DEAD_LETTER);
    }

    @Test
    void acceptedRedriveRemainsAcceptedWhenDispatchAndDiagnosticDeliveryFail() {
        AsyncInvocationStore store = mock(AsyncInvocationStore.class);
        AsyncInvocationWorker worker = mock(AsyncInvocationWorker.class);
        when(store.requeueDeadLetter("inv-accepted", 0)).thenReturn(1);
        when(worker.dispatch("inv-accepted")).thenThrow(new IllegalStateException("dispatch unavailable"));
        AsyncInvocationService service =
                new AsyncInvocationService(repository(), store, worker, mock(PublishedProcessExecutionService.class));
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        AtomicInteger diagnostics = new AtomicInteger();
        TurboFilter filter = new TurboFilter() {
            @Override
            public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] arguments,
                    Throwable failure) {
                if (logger.getName().equals(AsyncInvocationService.class.getName())) {
                    diagnostics.incrementAndGet();
                    throw new IllegalStateException("diagnostic backend unavailable");
                }
                return FilterReply.NEUTRAL;
            }
        };
        filter.start();
        context.addTurboFilter(filter);
        try {
            var request = new AsyncInvocationDeadLetterRequeueRequest(List.of(
                    new AsyncInvocationDeadLetterRequeueRequest.Invocation("inv-accepted", 0)));
            var response = service.requeueDeadLetters(request);
            assertThat(response.requeuedInvocationIds()).containsExactly("inv-accepted");
            assertThat(response.conflictedInvocationIds()).isEmpty();
            assertThat(diagnostics.get()).isOne();
            verify(store).requeueDeadLetter("inv-accepted", 0);
        } finally {
            context.getTurboFilterList().remove(filter);
            filter.stop();
        }
    }

    @Test
    void dispatcherRunsQueuedInvocationsFromRepository() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        ProcessExecutionResponse engineResponse = response(true, "trace-dispatch", "v1");
        when(executionService.execute(pinFor("payment.dispatch"), anyMap(), any(ProcessExecutionOptions.class)))
            .thenReturn(engineResponse);
        AsyncInvocationEntity queued = queued("inv-dispatch-1", "payment.dispatch");
        repository.save(queued);
        InvocationFixture fixture = fixture(repository, executionService);
        AsyncInvocationService service = fixture.service();

        fixture.worker().dispatchQueuedInvocations();

        AsyncInvocationResponse result = service.get("inv-dispatch-1").orElseThrow();
        assertThat(result.status()).isEqualTo(AsyncInvocationStatus.SUCCEEDED);
        assertThat(result.traceId()).isEqualTo("trace-dispatch");
    }

    @Test
    void claimedTaskLoadFailureDoesNotKeepRenewingAnOrphanedLease() {
        AsyncInvocationRepository repository = repository();
        repository.save(queued("inv-load-failure", "payment.load-failure"));
        when(repository.findById("inv-load-failure")).thenThrow(new IllegalStateException("repository unavailable"));
        InvocationFixture fixture = fixture(repository, mock(PublishedProcessExecutionService.class));

        fixture.worker().dispatchQueuedInvocations();
        clearInvocations(repository);
        fixture.worker().renewLocalRunningLeases();

        verifyNoInteractions(repository);
    }

    @Test
    void startupDispatchesQueuedInvocations() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        ProcessExecutionResponse engineResponse = response(true, "trace-startup", "v1");
        when(executionService.execute(pinFor("payment.startup"), anyMap(), any(ProcessExecutionOptions.class)))
            .thenReturn(engineResponse);
        repository.save(queued("inv-startup-queued", "payment.startup"));
        InvocationFixture fixture = fixture(repository, executionService);
        AsyncInvocationService service = fixture.service();

        fixture.worker().start();

        AsyncInvocationResponse result = service.get("inv-startup-queued").orElseThrow();
        assertThat(fixture.worker().isRunning()).isTrue();
        assertThat(result.status()).isEqualTo(AsyncInvocationStatus.SUCCEEDED);
        assertThat(result.traceId()).isEqualTo("trace-startup");
    }

    @Test
    void lifecycleClosesAdmissionOnContextCloseAndDrainsBeforeStopping() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        InvocationFixture fixture = fixture(repository, executionService);
        AsyncInvocationService service = fixture.service();
        ApplicationContext context = mock(ApplicationContext.class);
        fixture.worker().setApplicationContext(context);

        fixture.worker().start();
        fixture.worker().start();

        assertThat(fixture.worker().isRunning()).isTrue();
        assertThat(fixture.worker().isAcceptingWork()).isTrue();
        assertThat(fixture.worker().getPhase())
            .isEqualTo(AsyncInvocationWorker.LIFECYCLE_PHASE)
            .isLessThan(SmartLifecycle.DEFAULT_PHASE - 1024);
        fixture.worker().onApplicationEvent(new ContextClosedEvent(context));
        assertThat(fixture.worker().isRunning()).isTrue();
        assertThat(fixture.worker().isAcceptingWork()).isFalse();
        AsyncInvocationResponse queued = service.submit("payment.shutdown", request("inv-after-admission-close", 1, 0L));
        assertThat(queued.status()).isEqualTo(AsyncInvocationStatus.QUEUED);
        verify(executionService, never())
            .execute(any(PublishedProcessExecutionService.AliasPin.class), anyMap(), any(ProcessExecutionOptions.class));
        fixture.worker().stop();
        assertThat(fixture.worker().isRunning()).isFalse();
        assertThat(fixture.worker().isAcceptingWork()).isFalse();
    }

    @Test
    void stopKeepsWorkerRunningDuringExecutorDrainSoLeasesCanRenew() throws Exception {
        CompileFlowWorkbenchServerProperties properties = mock(CompileFlowWorkbenchServerProperties.class);
        CompileFlowWorkbenchServerProperties.AsyncInvocation asyncInvocation =
                mock(CompileFlowWorkbenchServerProperties.AsyncInvocation.class);
        when(properties.getAsyncInvocation()).thenReturn(asyncInvocation);
        when(asyncInvocation.getConcurrency()).thenReturn(1);
        when(asyncInvocation.getLeaseDuration()).thenReturn(Duration.ofMillis(500));
        LifecycleProperties lifecycleProperties = new LifecycleProperties();
        lifecycleProperties.setTimeoutPerShutdownPhase(Duration.ofSeconds(5));
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        stubAliasResolution(executionService);
        CountDownLatch executionStarted = new CountDownLatch(1);
        CountDownLatch releaseExecution = new CountDownLatch(1);
        when(executionService.execute(pinFor("payment.drain"), anyMap(), any(ProcessExecutionOptions.class)))
            .thenAnswer(invocation -> {
                executionStarted.countDown();
                assertThat(releaseExecution.await(5, TimeUnit.SECONDS)).isTrue();
                return response(true, "trace-drain", "v1");
            });
        AsyncInvocationStore store = invocationStore(repository);
        AsyncInvocationWorker worker = new AsyncInvocationWorker(repository, store, executionService,
                readyProcessVersionRuntime(), properties, lifecycleProperties);
        AsyncInvocationService service = new AsyncInvocationService(repository, store, worker, executionService);
        repository.save(queued("inv-drain-stop", "payment.drain"));
        ApplicationContext context = mock(ApplicationContext.class);
        worker.setApplicationContext(context);

        worker.start();
        assertThat(executionStarted.await(5, TimeUnit.SECONDS)).isTrue();
        worker.onApplicationEvent(new ContextClosedEvent(context));
        Thread stopThread = new Thread(worker::stop, "async-worker-stop-test");
        stopThread.start();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (worker.isAcceptingWork() && System.nanoTime() < deadline) {
                TimeUnit.MILLISECONDS.sleep(10);
            }
            assertThat(worker.isAcceptingWork()).isFalse();
            assertThat(stopThread.isAlive()).isTrue();
            assertThat(worker.isRunning()).isTrue();
            Long beforeLeaseUntil = repository.findById("inv-drain-stop").orElseThrow().getLeaseUntil();
            assertThat(beforeLeaseUntil).isNotNull();

            TimeUnit.MILLISECONDS.sleep(25);
            worker.renewLocalRunningLeases();

            assertThat(repository.findById("inv-drain-stop").orElseThrow().getLeaseUntil()).isGreaterThan(
                    beforeLeaseUntil);
        } finally {
            releaseExecution.countDown();
            stopThread.join(5_000L);
        }
        assertThat(stopThread.isAlive()).isFalse();
        assertThat(worker.isRunning()).isFalse();
        assertThat(worker.isAcceptingWork()).isFalse();
        assertThat(service.get("inv-drain-stop").orElseThrow().status()).isEqualTo(AsyncInvocationStatus.SUCCEEDED);
    }

    @Test
    void interruptedStopWaitsForForcedTaskTerminationAndRestoresInterruptStatus() throws Exception {
        CompileFlowWorkbenchServerProperties properties = mock(CompileFlowWorkbenchServerProperties.class);
        CompileFlowWorkbenchServerProperties.AsyncInvocation asyncInvocation =
                mock(CompileFlowWorkbenchServerProperties.AsyncInvocation.class);
        when(properties.getAsyncInvocation()).thenReturn(asyncInvocation);
        when(asyncInvocation.getConcurrency()).thenReturn(1);
        when(asyncInvocation.getLeaseDuration()).thenReturn(TEST_LEASE_DURATION);
        LifecycleProperties lifecycleProperties = new LifecycleProperties();
        lifecycleProperties.setTimeoutPerShutdownPhase(Duration.ofSeconds(1));
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        stubAliasResolution(executionService);
        CountDownLatch executionStarted = new CountDownLatch(1);
        CountDownLatch taskInterrupted = new CountDownLatch(1);
        CountDownLatch taskCompleted = new CountDownLatch(1);
        when(executionService.execute(pinFor("payment.interrupted-stop"), anyMap(), any(ProcessExecutionOptions.class)))
            .thenAnswer(invocation -> {
                executionStarted.countDown();
                try {
                    new CountDownLatch(1).await();
                } catch (InterruptedException stop) {
                    taskInterrupted.countDown();
                    Thread.interrupted();
                    Thread.sleep(100L);
                } finally {
                    taskCompleted.countDown();
                }
                return response(true, "trace-interrupted-stop", "v1");
            });
        AsyncInvocationStore store = invocationStore(repository);
        AsyncInvocationWorker worker = new AsyncInvocationWorker(repository, store, executionService,
                readyProcessVersionRuntime(), properties, lifecycleProperties);
        repository.save(queued("inv-interrupted-stop", "payment.interrupted-stop"));
        worker.start();
        assertThat(executionStarted.await(5L, TimeUnit.SECONDS)).isTrue();

        AtomicBoolean closeReturnedInterrupted = new AtomicBoolean();
        Thread stopThread = new Thread(() -> {
            Thread.currentThread().interrupt();
            worker.stop();
            closeReturnedInterrupted.set(Thread.currentThread().isInterrupted());
        }, "async-worker-interrupted-stop-test");
        stopThread.start();

        assertThat(taskInterrupted.await(1L, TimeUnit.SECONDS)).isTrue();
        stopThread.join(2_000L);
        assertThat(stopThread.isAlive()).isFalse();
        assertThat(taskCompleted.getCount()).isZero();
        assertThat(closeReturnedInterrupted).isTrue();
    }

    @Test
    void ownedWorkerRecreatesItsExecutorAcrossLifecycleRestart() {
        CompileFlowWorkbenchServerProperties properties = mock(CompileFlowWorkbenchServerProperties.class);
        CompileFlowWorkbenchServerProperties.AsyncInvocation asyncInvocation =
                mock(CompileFlowWorkbenchServerProperties.AsyncInvocation.class);
        when(properties.getAsyncInvocation()).thenReturn(asyncInvocation);
        when(asyncInvocation.getConcurrency()).thenReturn(1);
        when(asyncInvocation.getLeaseDuration()).thenReturn(TEST_LEASE_DURATION);
        AsyncInvocationRepository repository = repository();
        AsyncInvocationStore store = invocationStore(repository);
        AsyncInvocationWorker worker = new AsyncInvocationWorker(repository, store,
                mock(PublishedProcessExecutionService.class), readyProcessVersionRuntime(), properties,
                new LifecycleProperties());

        worker.start();
        worker.stop();
        worker.start();

        assertThat(worker.isRunning()).isTrue();
        worker.destroy();
        assertThatThrownBy(worker::start)
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("Async invocation worker is destroyed");
    }

    @Test
    void saturatedWorkerLeavesBacklogInDatabaseForLifecycleRestart() throws Exception {
        CompileFlowWorkbenchServerProperties properties = mock(CompileFlowWorkbenchServerProperties.class);
        CompileFlowWorkbenchServerProperties.AsyncInvocation asyncInvocation =
                mock(CompileFlowWorkbenchServerProperties.AsyncInvocation.class);
        when(properties.getAsyncInvocation()).thenReturn(asyncInvocation);
        when(asyncInvocation.getConcurrency()).thenReturn(1);
        when(asyncInvocation.getLeaseDuration()).thenReturn(TEST_LEASE_DURATION);
        LifecycleProperties lifecycleProperties = new LifecycleProperties();
        lifecycleProperties.setTimeoutPerShutdownPhase(Duration.ofMillis(50));
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        stubAliasResolution(executionService);
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        when(executionService.execute(any(PublishedProcessExecutionService.AliasPin.class), anyMap(),
                any(ProcessExecutionOptions.class)))
            .thenAnswer(invocation -> {
                PublishedProcessExecutionService.AliasPin pin = invocation.getArgument(0);
                if ("payment.first".equals(pin.alias().code())) {
                    firstStarted.countDown();
                    try {
                        releaseFirst.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                    return response(true, "trace-first", "v1");
                }
                return response(true, "trace-second", "v1");
            });
        AsyncInvocationStore store = invocationStore(repository);
        AsyncInvocationWorker worker = new AsyncInvocationWorker(repository, store, executionService,
                readyProcessVersionRuntime(), properties, lifecycleProperties);
        AsyncInvocationService service = new AsyncInvocationService(repository, store, worker, executionService);
        worker.start();
        try {
            repository.save(queued("inv-first", "payment.first"));
            repository.save(queued("inv-second", "payment.second"));
            worker.dispatch("inv-first");
            assertThat(firstStarted.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(worker.dispatch("inv-second")).isFalse();
            assertThat(worker.dispatchedCount()).isEqualTo(1);
            assertThat(service.get("inv-second").orElseThrow().status()).isEqualTo(AsyncInvocationStatus.QUEUED);

            worker.stop();

            worker.start();
            long completionDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (service.get("inv-second").orElseThrow().status() != AsyncInvocationStatus.SUCCEEDED
                    && System.nanoTime() < completionDeadline) {
                worker.dispatchQueuedInvocations();
                TimeUnit.MILLISECONDS.sleep(10);
            }
            assertThat(service.get("inv-second").orElseThrow().status()).isEqualTo(AsyncInvocationStatus.SUCCEEDED);
        } finally {
            releaseFirst.countDown();
            worker.destroy();
        }
    }

    @Test
    void startupDoesNotRequeueRunningInvocationWithValidLease() {
        AsyncInvocationRepository repository = repository();
        PublishedProcessExecutionService executionService = mock(PublishedProcessExecutionService.class);
        AsyncInvocationEntity running = running("inv-active-running", "payment.active", 1);
        running.setLeaseUntil(System.currentTimeMillis() + 60000L);
        repository.save(running);
        InvocationFixture fixture = fixture(repository, executionService);
        AsyncInvocationService service = fixture.service();

        fixture.worker().start();

        AsyncInvocationResponse result = service.get("inv-active-running").orElseThrow();
        assertThat(result.status()).isEqualTo(AsyncInvocationStatus.RUNNING);
        assertThat(result.currentAttemptCount()).isEqualTo(1);
        assertThat(result.error()).isEqualTo("previous attempt stalled");
        verify(executionService, never())
            .execute(any(PublishedProcessExecutionService.AliasPin.class), anyMap(), any(ProcessExecutionOptions.class));
    }

    @Test
    void recoveryRequeuesExpiredRunningInvocation() {
        AsyncInvocationRepository repository = repository();
        AsyncInvocationEntity running = running("inv-expired-1", "payment.expired", 1);
        repository.save(running);
        InvocationFixture fixture = fixtureWithoutDispatch(repository, mock(PublishedProcessExecutionService.class));
        AsyncInvocationService service = fixture.service();

        fixture.worker().recoverExpiredRunningInvocations();

        AsyncInvocationResponse result = service.get("inv-expired-1").orElseThrow();
        assertThat(result.status()).isEqualTo(AsyncInvocationStatus.QUEUED);
        assertThat(result.error()).isEqualTo("Async invocation lease expired");
    }

    @Test
    void recoveryDeadLettersExpiredRunningInvocationAfterRetryBudget() {
        AsyncInvocationRepository repository = repository();
        AsyncInvocationEntity running = running("inv-expired-dead-1", "payment.expired", 3);
        repository.save(running);
        InvocationFixture fixture = fixtureWithoutDispatch(repository, mock(PublishedProcessExecutionService.class));
        AsyncInvocationService service = fixture.service();

        fixture.worker().recoverExpiredRunningInvocations();

        AsyncInvocationResponse result = service.get("inv-expired-dead-1").orElseThrow();
        assertThat(result.status()).isEqualTo(AsyncInvocationStatus.DEAD_LETTER);
        assertThat(result.error()).isEqualTo("Async invocation lease expired");
    }

    @Test
    void replayRejectsNumericInputsThatProduceDifferentProcessResults() {
        try (var engine = ProcessEngineFactory.create(ProcessEngineConfig
            .builder()
            .runtimeMode(ProcessRuntimeMode.INTERPRETED)
            .build())) {
            var ref = ProcessRef.version("numeric.scale", "v1");
            engine
                .runtime()
                .load(ref,
                        ProcessDefinition.inline(ProcessModelType.TBBPM, ref.code(),
                                """
                <bpm code="numeric.scale">
                  <var name="amount" dataType="java.math.BigDecimal" inOutType="param"/>
                  <var name="observed" dataType="java.lang.Integer" inOutType="return"/>
                  <start id="start"><transition to="inspect"/></start>
                  <scriptTask id="inspect"><action type="script" language="java">
                    <input target="amount" source="amount" dataType="java.math.BigDecimal"/>
                    <output target="observed" dataType="java.lang.Integer"/>
                    <code><![CDATA[return amount.scale();]]></code>
                  </action><transition to="end"/></scriptTask>
                  <end id="end"/>
                </bpm>
                """));
            var execution = new PublishedProcessExecutionService(engine,
                    new DefaultListableBeanFactory().getBeanProvider(ProcessVersionRuntime.class),
                    mock(ExecutionLogService.class));
            var repository = repository();
            var store = invocationStore(repository);
            var worker = new AsyncInvocationWorker(repository, store, execution, readyProcessVersionRuntime(),
                    Runnable::run, 1, TEST_LEASE_DURATION);
            var service = new AsyncInvocationService(repository, store, worker, execution);
            var routing = new ExecutionRoutingRequest("v1", null, null, Map.of());
            var first = new AsyncInvocationSubmitRequest("inv-scale", Map.of("amount", 1.0d), routing, 1, 0L);
            service.submit(ref.code(), first);
            var completed = service.get(first.invocationId()).orElseThrow();
            assertThat(completed.response().result()).containsEntry("observed", 1);
            // Both Java floating wrappers persist as the same JSON decimal before fingerprinting.
            assertThat(service.submit(ref.code(),
                    new AsyncInvocationSubmitRequest("inv-scale", Map.of("amount", 1.0f), routing, 1, 0L)))
                .isEqualTo(completed);
            assertThatThrownBy(() -> service.submit(ref.code(),
                    new AsyncInvocationSubmitRequest("inv-scale", Map.of("amount", new BigDecimal("1.00")), routing, 1,
                            0L)))
                .isInstanceOf(AsyncInvocationService.AsyncInvocationConflictException.class);
            service.submit(ref.code(),
                    new AsyncInvocationSubmitRequest("inv-other-scale", Map.of("amount", new BigDecimal("1.00")),
                            routing, 1, 0L));
            assertThat(service.get("inv-other-scale").orElseThrow().response().result()).containsEntry("observed", 2);
        }
    }

    @Test
    void repeatedSubmissionPreservesExactDecimalsAndTheirScale() {
        var repository = repository();
        var service = serviceWithoutDispatch(repository, mock(PublishedProcessExecutionService.class));
        var first = new AsyncInvocationSubmitRequest("inv-decimal",
                Map.of("amount", new BigDecimal("1.00000000000000001")), aliasRouting("production", null), 1, 0L);
        var same = new AsyncInvocationSubmitRequest("inv-decimal",
                Map.of("amount", new BigDecimal("100000000000000001e-17")), aliasRouting("production", null), 1, 0L);
        var changedScale = new AsyncInvocationSubmitRequest("inv-decimal",
                Map.of("amount", new BigDecimal("1.000000000000000010")), aliasRouting("production", null), 1, 0L);
        var different = new AsyncInvocationSubmitRequest("inv-decimal",
                Map.of("amount", new BigDecimal("1.00000000000000002")), aliasRouting("production", null), 1, 0L);
        assertThat(service.submit("payment.approve", same)).isEqualTo(service.submit("payment.approve", first));
        assertThatThrownBy(() -> service.submit("payment.approve", changedScale))
            .isInstanceOf(AsyncInvocationService.AsyncInvocationConflictException.class);
        assertThatThrownBy(() -> service.submit("payment.approve", different))
            .isInstanceOf(AsyncInvocationService.AsyncInvocationConflictException.class);
    }
}
