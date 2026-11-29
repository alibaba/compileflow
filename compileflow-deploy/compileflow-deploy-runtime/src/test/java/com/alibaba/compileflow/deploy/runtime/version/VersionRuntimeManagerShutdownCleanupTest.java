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

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.api.artifact.ProcessCallBinding;
import com.alibaba.compileflow.deploy.runtime.artifact.ProcessArtifactResolver;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.runtime.ProcessExecutionGraphPreparer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.invocation.InvocationOnMock;

class VersionRuntimeManagerShutdownCleanupTest {
    private static final String NAMESPACE = "default";
    private static final String CODE = "shutdown.cleanup";
    private static final ProcessRef.Version CHILD = ProcessRef.version(NAMESPACE, CODE, "a-child");
    private static final ProcessRef.Version SEED = ProcessRef.version(NAMESPACE, CODE, "seed");
    private static final ProcessRef.Version PARENT = ProcessRef.version(NAMESPACE, CODE, "z-parent");

    @ParameterizedTest(name = "close retries pending orphan with late parent={0}")
    @ValueSource(booleans = {false, true})
    void closeRetriesPendingOrphansAfterCancellingDelayedCleanup(boolean lateParent) throws Exception {
        LocalRoutingState routing = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        when(loader.release(anyString(), anyString(), anyString()))
            .thenAnswer(invocation -> removeRuntime(routing, invocation));
        when(loader.release(CHILD.namespace(), CHILD.code(), CHILD.version()))
            .thenReturn(ProcessArtifactRuntimeLoader.ReleaseResult.FAILED)
            .thenAnswer(invocation -> removeRuntime(routing, invocation));

        ScheduledExecutorService scheduler = mock(ScheduledExecutorService.class);
        List<ScheduledFuture<?>> delayedCleanup = new ArrayList<>();
        when(scheduler.schedule(any(Runnable.class), anyLong(), eq(TimeUnit.MILLISECONDS))).thenAnswer(invocation -> {
            ScheduledFuture<?> scheduled = mock(ScheduledFuture.class);
            delayedCleanup.add(scheduled);
            return scheduled;
        });
        ProcessArtifactResolver resolver = ref -> artifact(ref, !ref.equals(CHILD));
        VersionRuntimeManager manager =
                new VersionRuntimeManager(resolver, loader, Runnable::run, scheduler, routing, Duration.ofMinutes(1), 2);
        try {
            manager.ensureInstalled(demand(SEED)).get(5, TimeUnit.SECONDS);
            manager.ensureInstalled(demand()).get(5, TimeUnit.SECONDS);
            assertThat(manager.snapshot().getPendingReleaseVersions()).containsExactly(CHILD);
            assertThat(manager.snapshot().getRetainedRuntimeCount()).isEqualTo(1);

            if (lateParent) {
                when(loader.release(PARENT.namespace(), PARENT.code(), PARENT.version()))
                    .thenReturn(ProcessArtifactRuntimeLoader.ReleaseResult.FAILED)
                    .thenAnswer(invocation -> removeRuntime(routing, invocation));
                doAnswer(invocation -> {
                    // Supersede demand before the new parent's dependency edge is committed.
                    manager.ensureInstalled(demand()).get(5, TimeUnit.SECONDS);
                    return null;
                })
                    .when(loader)
                    .load(argThat(artifact -> artifact.getRef().equals(PARENT)));
                manager.ensureInstalled(demand(PARENT)).get(5, TimeUnit.SECONDS);
                // CHILD sorts first but remains referenced until the later PARENT release succeeds.
                assertThat(manager.snapshot().getPendingReleaseVersions()).containsExactly(CHILD, PARENT);
                assertThat(manager.snapshot().getRetainedRuntimeCount()).isEqualTo(2);
                verify(loader, times(1)).release(PARENT.namespace(), PARENT.code(), PARENT.version());
            }
            verify(loader, times(1)).release(CHILD.namespace(), CHILD.code(), CHILD.version());

            manager.close();
            manager.close();

            assertThat(manager.snapshot().getPendingReleaseVersions()).isEmpty();
            assertThat(manager.snapshot().getRetainedRuntimeCount()).isZero();
            assertThat(routing.getInstalledVersionState().list(NAMESPACE, CODE).orElse(Set.of())).isEmpty();
            verify(loader, times(1)).release(SEED.namespace(), SEED.code(), SEED.version());
            verify(loader, times(2)).release(CHILD.namespace(), CHILD.code(), CHILD.version());
            if (lateParent) {
                verify(loader, times(2)).release(PARENT.namespace(), PARENT.code(), PARENT.version());
            }
            assertThat(delayedCleanup).hasSize(lateParent ? 2 : 1);
            delayedCleanup.forEach(scheduled -> verify(scheduled).cancel(false));
            verify(scheduler, never()).shutdown();
            verify(scheduler, never()).shutdownNow();
        } finally {
            manager.close();
        }
    }

    private static AliasVersionDemand demand(ProcessRef.Version... versions) {
        return AliasVersionDemand.forAlias(NAMESPACE, CODE, "production", Set.of(versions));
    }

    private static ProcessArtifact artifact(ProcessRef.Version ref, boolean parent) {
        ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE, "<flow/>");
        Map<String, ProcessRef.Version> targets = parent ? Map.of("child-call", CHILD) : Map.of();
        List<ProcessCallBinding> bindings = parent ? List.of(new ProcessCallBinding("child-call", CHILD)) : List.of();
        return new ProcessArtifact(ref, definition, ProcessArtifactDigest.compute(definition, targets), bindings);
    }

    private static ProcessArtifactRuntimeLoader.ReleaseResult removeRuntime(LocalRoutingState routing,
            InvocationOnMock invocation) {
        routing
            .getInstalledVersionState()
            .markUninstalled(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2));
        return ProcessArtifactRuntimeLoader.ReleaseResult.REMOVED;
    }
}
