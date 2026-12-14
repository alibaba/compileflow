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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.workbench.server.execution.ExecutionRoutingRequest;
import com.alibaba.compileflow.workbench.server.execution.published.PublishedProcessExecutionService;
import com.alibaba.compileflow.deploy.api.runtime.VersionRuntimeLease;
import com.alibaba.compileflow.deploy.api.runtime.ProcessVersionRuntime;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogService;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.ResponseEntity;

/**
 * Acceptance boundary regressions with real application, worker and engine execution.
 */
@Execution(ExecutionMode.SAME_THREAD)
public class AsyncInvocationAcceptedDispatchFailureTest {
    private static final String CODE = "accepted.dispatch";
    private static final AtomicInteger BUSINESS_CALLS = new AtomicInteger();

    public static Integer effect() {
        return BUSINESS_CALLS.incrementAndGet();
    }

    @Test
    void generatedIdSubmissionStillReturnsItsAcceptedIdentityAfterWakeupFailure() {
        try (Harness h = new Harness(failOnce(new SecurityException("thread creation denied")), false)) {
            Outcome<ResponseEntity<AsyncInvocationResponse>> first =
                    capture(() -> h.controller.submitAsyncInvocation(CODE, request(null)));
            List<AsyncInvocationSummaryResponse> afterFirst = h.service.list(null, CODE, 1, 100).data();
            assertThat(afterFirst).hasSize(1);
            String acceptedId = afterFirst.get(0).invocationId();
            assertThat(h.repository.findById(acceptedId).orElseThrow().getStatus()).isEqualTo("queued");
            assertThat(BUSINESS_CALLS).hasValue(0);
            // A caller without an accepted ID retries the failed HTTP submission.
            if (first.failure() != null) {
                h.controller.submitAsyncInvocation(CODE, request(null));
            }
            h.worker.dispatchQueuedInvocations();
            List<AsyncInvocationSummaryResponse> completed = h.service.list(null, CODE, 1, 100).data();
            assertThat(completed).allSatisfy(row -> assertThat(row.status()).isEqualTo(AsyncInvocationStatus.SUCCEEDED));
            assertThat(first.failure()).isNull();
            assertThat(first.value()).isNotNull();
            assertThat(completed).hasSize(1);
            assertThat(BUSINESS_CALLS).hasValue(1);
        }
    }

    @Test
    void callerIdSubmissionAcknowledgesAcceptanceAndPollingExecutesItOnce() {
        try (Harness h = new Harness(failOnce(new SecurityException("thread creation denied")), false)) {
            Outcome<ResponseEntity<AsyncInvocationResponse>> first =
                    capture(() -> h.controller.submitAsyncInvocation(CODE, request("inv-client-id")));
            assertThat(h.repository.findById("inv-client-id").orElseThrow().getStatus()).isEqualTo("queued");
            ResponseEntity<AsyncInvocationResponse> replay =
                    h.controller.submitAsyncInvocation(CODE, request("inv-client-id"));
            assertThat(replay.getBody().invocationId()).isEqualTo("inv-client-id");
            h.worker.dispatchQueuedInvocations();
            assertThat(h.service.get("inv-client-id").orElseThrow().status()).isEqualTo(AsyncInvocationStatus.SUCCEEDED);
            assertThat(BUSINESS_CALLS).hasValue(1);
            assertThat(first.failure()).isNull();
            assertThat(first.value()).isNotNull();
        }
    }

    @Test
    void requeueAcknowledgesCommittedGenerationWhenWakeupFails() {
        try (Harness h = new Harness(failOnce(new SecurityException("thread creation denied")), false)) {
            h.seedDeadLetter("inv-redrive");
            Outcome<ResponseEntity<AsyncInvocationResponse>> requeue =
                    capture(() -> h.controller.requeueAsyncInvocation("inv-redrive",
                    new AsyncInvocationRequeueRequest(0)));
            AsyncInvocationEntity accepted = h.repository.findById("inv-redrive").orElseThrow();
            assertThat(accepted.getStatus()).isEqualTo("queued");
            assertThat(accepted.getRedriveCount()).isEqualTo(1);
            h.worker.dispatchQueuedInvocations();
            assertThat(h.service.get("inv-redrive").orElseThrow().status()).isEqualTo(AsyncInvocationStatus.SUCCEEDED);
            assertThat(BUSINESS_CALLS).hasValue(1);
            assertThat(requeue.failure()).isNull();
            assertThat(requeue.value()).isNotNull();
        }
    }

    @Test
    void oneWakeupFailureDoesNotAbortTheRemainingExplicitBatchMembers() {
        try (Harness h = new Harness(failOnce(new SecurityException("thread creation denied")), false)) {
            h.seedDeadLetter("inv-batch-a");
            h.seedDeadLetter("inv-batch-b");
            var body = new AsyncInvocationDeadLetterRequeueRequest(List.of(new AsyncInvocationDeadLetterRequeueRequest.Invocation("i"
                            + "nv-batch-a", 0), new AsyncInvocationDeadLetterRequeueRequest.Invocation("inv-batch-b", 0)));
            Outcome<ResponseEntity<AsyncInvocationDeadLetterRequeueResponse>> batch =
                    capture(() -> h.controller.requeueAsyncInvocationDeadLetters(body));
            assertThat(h.repository.findById("inv-batch-a").orElseThrow().getRedriveCount()).isEqualTo(1);
            h.worker.dispatchQueuedInvocations();
            assertThat(batch.failure()).isNull();
            assertThat(batch.value()).isNotNull();
            assertThat(h.repository.findById("inv-batch-b").orElseThrow().getRedriveCount()).isEqualTo(1);
            assertThat(BUSINESS_CALLS).hasValue(2);
        }
    }

    @Test
    void rejectedWakeupAlreadyPreservesAcceptedIdentityAndPollingRecovery() {
        try (Harness h = new Harness(failOnce(new RejectedExecutionException("busy")), false)) {
            ResponseEntity<AsyncInvocationResponse> response = h.controller.submitAsyncInvocation(CODE, request(null));
            assertThat(response.getStatusCode().value()).isEqualTo(202);
            String id = response.getBody().invocationId();
            assertThat(h.repository.findById(id).orElseThrow().getStatus()).isEqualTo("queued");
            h.worker.dispatchQueuedInvocations();
            assertThat(h.service.get(id).orElseThrow().status()).isEqualTo(AsyncInvocationStatus.SUCCEEDED);
            assertThat(BUSINESS_CALLS).hasValue(1);
        }
    }

    @Test
    void synchronousExecutionErrorRemainsFatalAndReleasesDispatchOwnershipForPolling() {
        try (Harness h = new Harness(Runnable::run, true)) {
            Outcome<ResponseEntity<AsyncInvocationResponse>> outcome =
                    capture(() -> h.controller.submitAsyncInvocation(CODE, request("inv-inline-error")));
            assertThat(outcome.failure()).isSameAs(h.claimFailure);
            assertThat(h.repository.findById("inv-inline-error").orElseThrow().getStatus()).isEqualTo("queued");
            assertThat(h.worker.dispatchedCount()).isZero();
            h.worker.dispatchQueuedInvocations();
            assertThat(h.service.get("inv-inline-error").orElseThrow().status()).isEqualTo(
                    AsyncInvocationStatus.SUCCEEDED);
            assertThat(BUSINESS_CALLS).hasValue(1);
        }
    }

    private static Executor failOnce(RuntimeException failure) {
        AtomicBoolean first = new AtomicBoolean(true);
        return task -> {
            if (first.getAndSet(false)) {
                throw failure;
            }
            task.run();
        };
    }

    private static AsyncInvocationSubmitRequest request(String invocationId) {
        return new AsyncInvocationSubmitRequest(invocationId, Map.of(),
                new ExecutionRoutingRequest("v1", null, null, Map.of()), 1, 0L);
    }

    private static <T> Outcome<T> capture(Operation<T> operation) {
        try {
            return new Outcome<>(operation.run(), null);
        } catch (Throwable failure) {
            return new Outcome<>(null, failure);
        }
    }

    private interface Operation<T> {
        T run();
    }

    private record Outcome<T>(T value, Throwable failure) {}

    private static final class Harness implements AutoCloseable {
        final AsyncInvocationRepository repository = repository();
        final ProcessEngine engine;
        final AsyncInvocationService service;
        final AsyncInvocationWorker worker;
        final AsyncInvocationController controller;
        final AssertionError claimFailure = new AssertionError("inline infrastructure failure");

        Harness(Executor executor, boolean failClaimOnce) {
            BUSINESS_CALLS.set(0);
            engine = ProcessEngineFactory.create(ProcessEngineConfig
                .builder()
                .runtimeMode(ProcessRuntimeMode.INTERPRETED)
                .build());
            var ref = ProcessRef.version(CODE, "v1");
            engine
                .runtime()
                .load(ref,
                        ProcessDefinition.inline(ProcessModelType.TBBPM, CODE,
                                """
                    <bpm code="accepted.dispatch">
                      <var name="observed" dataType="java.lang.Integer" inOutType="return"/>
                      <start id="start"><transition to="effect"/></start>
                      <scriptTask id="effect"><action type="script" language="java">
                        <output target="observed" dataType="java.lang.Integer"/>
                        <code><![CDATA[return (Integer) Class.forName("com.alibaba.compileflow.workbench.server.execution.async.AsyncInvocationAcceptedDispatchFailureTest").getMethod("effect").invoke(null);]]></code>
                      </action><transition to="end"/></scriptTask>
                      <end id="end"/>
                    </bpm>
                    """));
            var execution = new PublishedProcessExecutionService(engine,
                    new DefaultListableBeanFactory().getBeanProvider(ProcessVersionRuntime.class),
                    mock(ExecutionLogService.class));
            ProcessVersionRuntime versionRuntime = mock(ProcessVersionRuntime.class);
            when(versionRuntime.acquireInstallation(any(ProcessRef.Version.class))).thenAnswer(invocation -> {
                VersionRuntimeLease lease = mock(VersionRuntimeLease.class);
                when(lease.version()).thenReturn(invocation.getArgument(0));
                return CompletableFuture.completedFuture(lease);
            });
            AsyncInvocationStore store = invocationStore(repository);
            if (failClaimOnce) {
                store = spy(store);
                AtomicBoolean first = new AtomicBoolean(true);
                doAnswer(call -> {
                    if (first.getAndSet(false)) {
                        throw claimFailure;
                    }
                    return call.callRealMethod();
                }).when(store).claim(anyString(), anyString(), anyLong());
            }
            worker = new AsyncInvocationWorker(repository, store, execution, versionRuntime, executor, 2,
                    Duration.ofSeconds(30));
            service = new AsyncInvocationService(repository, store, worker, execution);
            controller = new AsyncInvocationController(service);
        }

        void seedDeadLetter(String id) {
            long now = System.currentTimeMillis();
            AsyncInvocationEntity row = new AsyncInvocationEntity();
            row.setInvocationId(id);
            row.setProcessCode(CODE);
            row.setStatus("dead_letter");
            row.setAttempts(1);
            row.setTotalAttempts(1L);
            row.setMaxAttempts(1);
            row.setRetryDelayMs(0L);
            row.setAvailableAt(now);
            row.setParamsJson("{}");
            row.setRoutingJson("{\"namespace\":\"default\",\"version\":\"v1\"}");
            row.setCreatedAt(now);
            row.setUpdatedAt(now);
            repository.save(row);
        }

        @Override
        public void close() {
            worker.stop();
            engine.close();
        }
    }
}
