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
package com.alibaba.compileflow.workbench.server.execution.published;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import java.util.concurrent.atomic.AtomicInteger;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogRecord;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogService;
import com.alibaba.compileflow.engine.AliasRoutingOptions;
import com.alibaba.compileflow.engine.ProcessAliasTarget;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessError;
import com.alibaba.compileflow.engine.ProcessExecution;
import com.alibaba.compileflow.engine.ProcessExecutionOptions;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.core.DefaultProcessEngine;
import com.alibaba.compileflow.engine.core.routing.AliasSelection;
import com.alibaba.compileflow.engine.core.routing.AliasSelectionExecutor;
import com.alibaba.compileflow.deploy.api.runtime.ProcessVersionRuntime;
import com.alibaba.compileflow.deploy.api.runtime.VersionRuntimeLease;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

class PublishedProcessExecutionServiceTest {
    @Test
    void rejectsEngineWithoutOwnedAdmission() {
        ProcessEngine customEngine =
                mock(ProcessEngine.class, withSettings().extraInterfaces(AliasSelectionExecutor.class));
        var provider = new DefaultListableBeanFactory().getBeanProvider(ProcessVersionRuntime.class);
        assertThatThrownBy(() -> new PublishedProcessExecutionService(customEngine, provider, logs))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Published execution requires DefaultProcessEngine");
        verifyNoInteractions(customEngine, logs);
    }

    private final DefaultProcessEngine engine = mock(DefaultProcessEngine.class);
    private final ExecutionLogService logs = mock(ExecutionLogService.class);
    private final ProcessVersionRuntime versionRuntime = mock(ProcessVersionRuntime.class);
    private final ProcessRef.Alias alias = ProcessRef.alias("tenant-a", "payment.approve", "production");
    private final ProcessRef.Version version = ProcessRef.version("tenant-a", "payment.approve", "v2");
    private final AliasSelection selection = new AliasSelection(version, ProcessAliasTarget.STABLE, 7L);

    @SuppressWarnings("unchecked")
    private PublishedProcessExecutionService service(boolean installations) {
        ObjectProvider<ProcessVersionRuntime> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(installations ? versionRuntime : null);
        return new PublishedProcessExecutionService(engine, provider, logs);
    }

    private ProcessExecution execution(String invocationId) {
        Instant start = Instant.parse("2026-07-24T00:00:00Z");
        return ProcessExecution
            .builder()
            .traceId("trace-" + invocationId)
            .invocationId(invocationId)
            .namespace(version.namespace())
            .processCode(version.code())
            .processVersion(version)
            .startedAt(start)
            .completedAt(start.plusMillis(5))
            .build();
    }

    private ProcessResult<Map<String, Object>> success(String id) {
        return ProcessResult.success(Map.of("ok", true), execution(id));
    }

    @Test
    void aliasExecutionPreservesSelectionAndCallerAttribution() {
        when(engine.admitAlias(eq(alias), any())).thenReturn(selection);
        when(engine.execute(eq(alias), eq(selection), anyMap(), any())).thenReturn(success("inv-client"));
        var options = ProcessExecutionOptions
            .builder()
            .invocationId("inv-client")
            .aliasRouting(new AliasRoutingOptions("user-42"))
            .build();
        var response = service(false).execute(alias, Map.of("amount", 100), options);
        assertThat(response.success()).isTrue();
        assertThat(response.invocationId()).isEqualTo("inv-client");
        assertThat(response.traceId()).isEqualTo("trace-inv-client");
        assertThat(response.routing().effectiveVersion()).isEqualTo("v2");
        assertThat(response.routing().routeRevision()).isEqualTo("7");
        assertThat(response.routing().target()).isEqualTo(ProcessAliasTarget.STABLE);
        var captured = ArgumentCaptor.forClass(ProcessExecutionOptions.class);
        verify(engine).execute(eq(alias), eq(selection), eq(Map.of("amount", 100)), captured.capture());
        assertThat(captured.getValue().getAliasRouting().routingKey()).isEqualTo("user-42");
        ExecutionLogRecord log = recorded();
        assertThat(log.status()).isEqualTo("success");
        assertThat(log.invocationId()).isEqualTo("inv-client");
        assertThat(log.traceId()).isEqualTo("trace-inv-client");
        assertThat(log.namespace()).isEqualTo("tenant-a");
        assertThat(log.effectiveVersion()).isEqualTo("v2");
        assertThat(log.requestedVersion()).isNull();
        assertThat(log.routingSource()).isEqualTo("alias");
        assertThat(log.routeAlias()).isEqualTo("production");
        assertThat(log.routeRevision()).isEqualTo(7L);
        assertThat(log.processCode()).isEqualTo(alias.code());
        assertThat(log.durationMs()).isNotNegative();
        assertThat(log.loggedAt()).isPositive();
        assertThat(log.errorCode()).isNull();
        assertThat(log.errorMessage()).isNull();
    }

    @Test
    void generatesOneInvocationIdAndUsesItAsDefaultRoutingKey() {
        when(engine.admitAlias(eq(alias), any())).thenReturn(selection);
        when(engine.execute(eq(alias), eq(selection), anyMap(), any()))
            .thenAnswer(call -> success(((ProcessExecutionOptions) call.getArgument(3)).getInvocationId()));
        var response = service(false).execute(alias, Map.of(), ProcessExecutionOptions.defaults());
        assertThat(response.invocationId()).startsWith("inv-");
        verify(engine).admitAlias(alias, new AliasRoutingOptions(response.invocationId()));
    }

    @Test
    void preservesStructuredEngineFailure() {
        when(engine.execute(any(ProcessRef.class), anyMap(), any(ProcessExecutionOptions.class)))
            .thenReturn(ProcessResult.failure(new ProcessError("CF_EXEC_004", "Process execution failed"),
                    execution("inv-failure")));
        var response = service(false).execute(version, Map.of(), ProcessExecutionOptions.defaults());
        assertThat(response.success()).isFalse();
        assertThat(response.errorCode()).isEqualTo("CF_EXEC_004");
        assertThat(response.error()).isEqualTo("Process execution failed");
        assertThat(response.invocationId()).isEqualTo("inv-failure");
        assertThat(response.result()).isNull();
        ExecutionLogRecord log = recorded();
        assertThat(log.status()).isEqualTo("failed");
        assertThat(log.errorCode()).isEqualTo("CF_EXEC_004");
        assertThat(log.errorMessage()).isEqualTo("Process execution failed");
        assertThat(log.requestedVersion()).isEqualTo("v2");
        assertThat(log.effectiveVersion()).isEqualTo("v2");
        assertThat(log.routingSource()).isEqualTo("version");
        assertThat(log.routeAlias()).isNull();
        assertThat(log.routeRevision()).isNull();
    }

    @Test
    void exactExecutionAcquiresAndClosesInstallationWithoutFormatRouting() {
        VersionRuntimeLease lease = mock(VersionRuntimeLease.class);
        when(lease.version()).thenReturn(version);
        when(versionRuntime.acquireInstallation(version)).thenReturn(CompletableFuture.completedFuture(lease));
        when(engine.execute(eq(version), anyMap(), any(ProcessExecutionOptions.class))).thenReturn(success("inv-exact"));
        assertThat(service(true).execute(version, Map.of(), ProcessExecutionOptions.defaults()).success()).isTrue();
        var captured = ArgumentCaptor.forClass(ProcessExecutionOptions.class);
        verify(engine).execute(eq(version), eq(Map.of()), captured.capture());
        assertThat(captured.getValue().getInvocationId()).startsWith("inv-");
        assertThat(captured.getValue().getAliasRouting().isEmpty()).isTrue();
        verify(lease).close();
        verify(engine, never()).admitAlias(any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void exactExecutionReleasesItsInstallationWhenTheEngineThrows(boolean fatal) {
        VersionRuntimeLease lease = mock(VersionRuntimeLease.class);
        when(lease.version()).thenReturn(version);
        when(versionRuntime.acquireInstallation(version)).thenReturn(CompletableFuture.completedFuture(lease));
        Throwable failure = fatal ? new AssertionError("engine failure") : new IllegalStateException("engine failure");
        when(engine.execute(eq(version), anyMap(), any(ProcessExecutionOptions.class))).thenThrow(failure);

        assertThatThrownBy(() -> service(true).execute(version, Map.of(), ProcessExecutionOptions.defaults()))
            .isSameAs(failure);

        verify(versionRuntime).acquireInstallation(version);
        verify(engine).execute(eq(version), eq(Map.of()), any(ProcessExecutionOptions.class));
        verify(lease).version();
        verify(lease).close();
        verifyNoMoreInteractions(versionRuntime, engine, lease);
        verifyNoInteractions(logs);
    }

    @Test
    void exactExecutionReleasesAMismatchedInstallationWithoutExecutingBusinessCode() {
        VersionRuntimeLease lease = mock(VersionRuntimeLease.class);
        when(lease.version()).thenReturn(ProcessRef.version(version.namespace(), version.code(), "different"));
        when(versionRuntime.acquireInstallation(version)).thenReturn(CompletableFuture.completedFuture(lease));

        assertThatThrownBy(() -> service(true).execute(version, Map.of(), ProcessExecutionOptions.defaults()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("does not retain the requested version");

        verify(versionRuntime).acquireInstallation(version);
        verify(lease).version();
        verify(lease).close();
        verifyNoMoreInteractions(versionRuntime, lease);
        verifyNoInteractions(engine, logs);
    }

    @Test
    void rejectsAnInstallationForAnotherVersionBeforeExecutingBusinessCode() {
        VersionRuntimeLease lease = mock(VersionRuntimeLease.class);
        when(lease.version()).thenReturn(ProcessRef.version(version.namespace(), version.code(), "different"));

        assertThatThrownBy(() -> service(true)
            .executeInstalled(version, lease, Map.of(), ProcessExecutionOptions.defaults()))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("does not retain the requested version");
        verifyNoInteractions(engine, logs, versionRuntime);
        verify(lease, never()).close();
    }

    @Test
    void callerOwnedInstallationIsNotReacquiredOrClosed() {
        VersionRuntimeLease lease = mock(VersionRuntimeLease.class);
        when(lease.version()).thenReturn(version);
        when(engine.execute(eq(version), anyMap(), any(ProcessExecutionOptions.class))).thenReturn(
                success("inv-installed"));
        assertThat(service(true)
            .executeInstalled(version, lease, Map.of(), ProcessExecutionOptions.defaults())
            .success())
            .isTrue();
        verifyNoInteractions(versionRuntime);
        verify(lease).version();
        verifyNoMoreInteractions(lease);
        verify(engine, never()).admitAlias(any(), any());
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void callerOwnedInstallationRemainsWithItsOwnerWhenTheEngineThrows(boolean fatal) {
        VersionRuntimeLease lease = mock(VersionRuntimeLease.class);
        when(lease.version()).thenReturn(version);
        Throwable failure = fatal ? new AssertionError("engine failure") : new IllegalStateException("engine failure");
        when(engine.execute(eq(version), anyMap(), any(ProcessExecutionOptions.class))).thenThrow(failure);

        assertThatThrownBy(() -> service(true)
            .executeInstalled(version, lease, Map.of(), ProcessExecutionOptions.defaults()))
            .isSameAs(failure);

        verify(engine).execute(eq(version), eq(Map.of()), any(ProcessExecutionOptions.class));
        verify(lease).version();
        verify(lease, never()).close();
        verifyNoMoreInteractions(engine, lease);
        verifyNoInteractions(versionRuntime, logs);
    }

    @Test
    void resolvesCurrentAliasPinForQueuedExecution() {
        AliasRoutingOptions routing = new AliasRoutingOptions("customer-42");
        when(engine.admitAlias(alias, routing)).thenReturn(selection);
        assertThat(service(false).resolveAliasPin(alias.code(), alias.namespace(), alias.alias(), routing))
            .isEqualTo(new PublishedProcessExecutionService.AliasPin(alias, "v2", 7L, ProcessAliasTarget.STABLE));
        verify(engine).admitAlias(alias, routing);
        verifyNoMoreInteractions(engine);
        verifyNoInteractions(versionRuntime);
    }

    @Test
    void queuedPinIsNeverReadmittedEvenWhenUnavailable() {
        when(engine.execute(eq(alias), eq(selection), anyMap(), any()))
            .thenReturn(ProcessResult.failure(new ProcessError("CF_EXEC_012", "Runtime unavailable"),
                    execution("inv-pinned")));
        var pin = new PublishedProcessExecutionService.AliasPin(alias, "v2", 7L, ProcessAliasTarget.STABLE);
        var response = service(false).execute(pin, Map.of(), ProcessExecutionOptions.defaults());
        assertThat(response.errorCode()).isEqualTo("CF_EXEC_012");
        assertThat(response.routing().target()).isEqualTo(ProcessAliasTarget.STABLE);
        ExecutionLogRecord log = recorded();
        assertThat(log.routeAlias()).isEqualTo("production");
        assertThat(log.routeRevision()).isEqualTo(7L);
        assertThat(log.effectiveVersion()).isEqualTo("v2");
        verify(engine).execute(eq(alias), eq(selection), anyMap(), any());
        verify(engine, never()).admitAlias(any(), any());
    }

    @Test
    void unavailableRuntimeDoesNotPermitWholeCallReplay() {
        when(engine.admitAlias(eq(alias), any())).thenReturn(selection);
        when(engine.execute(eq(alias), eq(selection), anyMap(), any()))
            .thenReturn(ProcessResult.failure(new ProcessError("CF_EXEC_012", "Runtime unavailable"),
                    execution("inv-unavailable")));
        var response = service(false).execute(alias, Map.of(), ProcessExecutionOptions.defaults());
        assertThat(response.success()).isFalse();
        assertThat(response.errorCode()).isEqualTo("CF_EXEC_012");
        verify(engine).admitAlias(eq(alias), any());
        verify(engine).execute(eq(alias), eq(selection), anyMap(), any());
    }

    @Test
    void persistenceFailureDoesNotReplayOrReplaceTheCompletedResult() {
        when(engine.execute(eq(version), anyMap(), any(ProcessExecutionOptions.class))).thenReturn(
                success("inv-logged"));
        doThrow(new IllegalStateException("private storage URL")).when(logs).persist(any());
        var response = service(false).execute(version, Map.of(), ProcessExecutionOptions.defaults());
        assertThat(response.success()).isTrue();
        assertThat(response.invocationId()).isEqualTo("inv-logged");
        verify(engine).execute(eq(version), anyMap(), any(ProcessExecutionOptions.class));
        assertThat(recorded().status()).isEqualTo("success");
    }

    @Test
    void diagnosticBackendFailureCannotReplaceTheCompletedExecutionResult() {
        when(engine.execute(eq(version), anyMap(), any(ProcessExecutionOptions.class)))
            .thenReturn(success("inv-success"))
            .thenReturn(ProcessResult.failure(new ProcessError("CF_EXEC_012", "Unavailable"), execution("inv-failed")));
        doThrow(new IllegalStateException("storage unavailable")).when(logs).persist(any());
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        AtomicInteger diagnostics = new AtomicInteger();
        TurboFilter filter = new TurboFilter() {
            @Override
            public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] arguments,
                    Throwable failure) {
                if (logger.getName().equals(PublishedProcessExecutionService.class.getName())) {
                    diagnostics.incrementAndGet();
                    throw new IllegalStateException("diagnostic backend unavailable");
                }
                return FilterReply.NEUTRAL;
            }
        };
        filter.start();
        context.addTurboFilter(filter);
        try {
            PublishedProcessExecutionService service = service(false);
            var successful = service.execute(version, Map.of(), ProcessExecutionOptions.defaults());
            var failed = service.execute(version, Map.of(), ProcessExecutionOptions.defaults());
            assertThat(successful.success()).isTrue();
            assertThat(successful.invocationId()).isEqualTo("inv-success");
            assertThat(failed.success()).isFalse();
            assertThat(failed.errorCode()).isEqualTo("CF_EXEC_012");
            assertThat(diagnostics.get()).isEqualTo(3);
            verify(engine, org.mockito.Mockito.times(2)).execute(eq(version), anyMap(),
                    any(ProcessExecutionOptions.class));
        } finally {
            context.getTurboFilterList().remove(filter);
            filter.stop();
        }
    }

    @Test
    void failedAdmissionDoesNotInventAnExecutionObservation() {
        when(engine.admitAlias(eq(alias), any())).thenThrow(new IllegalStateException("unavailable route"));
        assertThatThrownBy(() -> service(false).execute(alias, Map.of(), ProcessExecutionOptions.defaults()))
            .isInstanceOf(IllegalStateException.class);
        verify(engine).admitAlias(eq(alias), any());
        verifyNoMoreInteractions(engine);
        verifyNoInteractions(logs);
    }

    private ExecutionLogRecord recorded() {
        ArgumentCaptor<ExecutionLogRecord> record = ArgumentCaptor.forClass(ExecutionLogRecord.class);
        verify(logs).persist(record.capture());
        return record.getValue();
    }
}
