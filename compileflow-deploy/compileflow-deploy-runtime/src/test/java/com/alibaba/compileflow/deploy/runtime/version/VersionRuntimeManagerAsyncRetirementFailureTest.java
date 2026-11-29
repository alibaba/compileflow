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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.runtime.ProcessExecutionGraphPreparer;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class VersionRuntimeManagerAsyncRetirementFailureTest {
    private static final String NAMESPACE = "default";
    private static final String CODE = "async.retirement";
    private static final ProcessRef.Version OLD = ProcessRef.version(NAMESPACE, CODE, "v1");
    private static final ProcessRef.Version NEXT = ProcessRef.version(NAMESPACE, CODE, "v2");

    @ParameterizedTest(name = "asynchronous retirement reports thread factory Error={0}")
    @ValueSource(booleans = {false, true})
    void asynchronousReplacementDoesNotStrandConvergenceWhenCleanupSchedulingFails(boolean error) throws Exception {
        Throwable schedulingFailure = error
                ? new AssertionError("cleanup worker creation failed")
                : new IllegalStateException("cleanup worker creation failed");
        AtomicInteger workerAttempts = new AtomicInteger();
        ScheduledThreadPoolExecutor scheduler = new ScheduledThreadPoolExecutor(1, task -> {
            workerAttempts.incrementAndGet();
            if (schedulingFailure instanceof RuntimeException runtimeFailure) {
                throw runtimeFailure;
            }
            throw (Error) schedulingFailure;
        });
        Queue<Runnable> installations = new ArrayDeque<>();
        AtomicBoolean allowRelease = new AtomicBoolean();
        LocalRoutingState routing = new LocalRoutingState();
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        when(loader.release(anyString(), anyString(), anyString())).thenAnswer(invocation -> {
            if ("v1".equals(invocation.getArgument(2)) && !allowRelease.get()) {
                return ProcessArtifactRuntimeLoader.ReleaseResult.FAILED;
            }
            return ProcessArtifactRuntimeLoader.ReleaseResult.REMOVED;
        });
        VersionRuntimeManager manager = new VersionRuntimeManager(VersionRuntimeManagerAsyncRetirementFailureTest::artifact,
                loader, installations::add, scheduler, routing, Duration.ofSeconds(1), 2);
        try {
            CompletableFuture<Void> initial = manager.ensureInstalled(demand(OLD));
            assertThat(initial.isDone()).isFalse();
            installations.remove().run();
            initial.get(5, TimeUnit.SECONDS);

            CompletableFuture<Void> replacement = manager.ensureInstalled(demand(NEXT));
            assertThat(replacement.isDone()).isFalse();
            // The install runs after ensureInstalled has returned, exercising its completion callback.
            installations.remove().run();

            assertThat(workerAttempts).hasValue(1);
            assertThat(replacement.isDone())
                .as("An accepted convergence must complete when its asynchronous retirement fails")
                .isTrue();
            assertThatThrownBy(replacement::join).isInstanceOf(CompletionException.class).cause().isSameAs(
                    schedulingFailure);
            assertThat(manager.snapshot().getPendingReleaseVersions()).containsExactly(OLD);
        } finally {
            allowRelease.set(true);
            try {
                manager.close();
            } finally {
                scheduler.shutdownNow();
                assertThat(scheduler.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            }
        }
    }

    private static AliasVersionDemand demand(ProcessRef.Version version) {
        return AliasVersionDemand.forAlias(NAMESPACE, CODE, "production", Set.of(version));
    }

    private static ProcessArtifact artifact(ProcessRef.Version ref) {
        ProcessDefinition.Inline definition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE, "<flow/>");
        return new ProcessArtifact(ref, definition, ProcessArtifactDigest.compute(definition, Map.of()), List.of());
    }
}
