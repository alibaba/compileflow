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
package com.alibaba.compileflow.deploy.runtime.version;

import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallGraphPreparer;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.runtime.artifact.ProcessArtifactResolver;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;

class VersionRuntimeManagerLoggingTest {
    private static final ProcessRef.Version VERSION = ProcessRef.version("orders", "checkout", "v1");
    private static final String SENSITIVE = "Bearer secret-token <source>customer-payload</source>";

    @ParameterizedTest
    @EnumSource(FailurePoint.class)
    void logsOnlyBoundedFailureClassificationWhilePreservingCallerFailures(FailurePoint point) throws Exception {
        IllegalStateException failure = new IllegalStateException(SENSITIVE, new IllegalArgumentException(SENSITIVE));
        failure.addSuppressed(new IllegalStateException(SENSITIVE));
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessCallGraphPreparer.Limits(32, 128));
        when(loader.release(anyString(), anyString(), anyString()))
            .thenReturn(ProcessArtifactRuntimeLoader.ReleaseResult.REMOVED);
        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        ScheduledFuture<?> scheduled = mock(ScheduledFuture.class);
        when(scheduler.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class))).thenAnswer(ignored -> scheduled);
        ProcessArtifactResolver resolver = ignored -> artifact();
        BooleanSupplier publication = () -> true;
        switch (point) {
            case RESOLUTION, INSTALLATION_RETRY_SCHEDULING -> resolver = ignored -> {
                throw failure;
            };
            case LOAD -> doThrow(failure).when(loader).load(any(ProcessArtifact.class));
            case PREPARATION, ORPHAN_RELEASE_SCHEDULING -> doThrow(failure).when(loader).prepare(VERSION);
            case PUBLICATION, RECONCILIATION_SCHEDULING -> publication = () -> {
                throw failure;
            };
            default -> {
                // These cases fail when releasing ownership.
            }
        }
        if (point == FailurePoint.RELEASE || point == FailurePoint.DEMAND_RELEASE
                || point == FailurePoint.ORPHAN_RELEASE_SCHEDULING) {
            when(loader.release(anyString(), anyString(), anyString())).thenThrow(failure);
        }
        if (point == FailurePoint.INSTALLATION_RETRY_SCHEDULING || point == FailurePoint.RECONCILIATION_SCHEDULING
                || point == FailurePoint.ORPHAN_RELEASE_SCHEDULING) {
            when(scheduler.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class)))
                .thenThrow(new RejectedExecutionException(SENSITIVE, failure));
        } else if (point == FailurePoint.DEMAND_RELEASE) {
            when(scheduler.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class))).thenThrow(failure);
        }

        Logger logger = (Logger) LoggerFactory.getLogger(VersionRuntimeManager.class);
        Level priorLevel = logger.getLevel();
        boolean priorAdditive = logger.isAdditive();
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        events.start();
        logger.addAppender(events);
        logger.setLevel(Level.DEBUG);
        logger.setAdditive(false);
        try (VersionRuntimeManager manager = new VersionRuntimeManager(resolver, loader, Runnable::run, scheduler,
                new LocalRoutingState(), Duration.ofMinutes(1), 1)) {
            if (point == FailurePoint.DEMAND_RELEASE) {
                manager.acquireInstallation(VERSION).join().close();
            } else {
                CompletableFuture<Void> completion = manager.ensureInstalled(demand(Set.of(VERSION)), publication);
                if (point == FailurePoint.RELEASE) {
                    completion.join();
                    manager.ensureInstalled(demand(Set.of()));
                } else {
                    assertThatThrownBy(completion::join).isInstanceOf(CompletionException.class).cause().isSameAs(
                            failure);
                    assertThat(failure.getCause().getMessage()).isEqualTo(SENSITIVE);
                    assertThat(failure.getSuppressed()).hasSize(1);
                }
            }
            assertThat(events.list).anySatisfy(event -> assertThat(event.getFormattedMessage()).contains(point.message));
            assertThat(events.list).allSatisfy(event -> {
                assertThat(event.getThrowableProxy()).isNull();
                assertThat(event.getFormattedMessage()).doesNotContain(SENSITIVE);
            });
            assertThat(events.list)
                .filteredOn(event -> event.getFormattedMessage().contains(point.message))
                .allSatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains("reason=",
                            point.schedulerFailure ? RejectedExecutionException.class.getName() : IllegalStateException.class
                                .getName()));
        } finally {
            logger.detachAppender(events);
            events.stop();
            logger.setLevel(priorLevel);
            logger.setAdditive(priorAdditive);
        }
    }

    private static AliasVersionDemand demand(Set<ProcessRef.Version> versions) {
        return AliasVersionDemand.forAlias(VERSION.namespace(), VERSION.code(), "production", versions);
    }

    private static ProcessArtifact artifact() {
        ProcessDefinition.Inline definition =
                ProcessDefinition.inline(ProcessModelType.TBBPM, VERSION.code(), "<flow/>");
        return new ProcessArtifact(VERSION, definition, ProcessArtifactDigest.compute(definition, Map.of()), List.of());
    }

    private enum FailurePoint {
        RESOLUTION("Runtime installation failed", false),
        LOAD("Runtime installation failed", false),
        PREPARATION("Runtime installation failed", false),
        PUBLICATION("Local-ready publication failed", false),
        RELEASE("Runtime ownership release raised an exception", false),
        DEMAND_RELEASE("Failed to release execution runtime demand", false),
        INSTALLATION_RETRY_SCHEDULING("Failed to schedule runtime installation retry", true),
        RECONCILIATION_SCHEDULING("Failed to schedule runtime reconciliation", true),
        ORPHAN_RELEASE_SCHEDULING("Failed to schedule unowned runtime release retry", true);
        private final String message;
        private final boolean schedulerFailure;

        FailurePoint(String message, boolean schedulerFailure) {
            this.message = message;
            this.schedulerFailure = schedulerFailure;
        }
    }
}
