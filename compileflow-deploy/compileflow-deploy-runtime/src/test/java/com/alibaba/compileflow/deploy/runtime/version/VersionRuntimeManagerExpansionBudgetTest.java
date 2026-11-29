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

import com.alibaba.compileflow.deploy.api.runtime.VersionRuntimeLease;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.api.artifact.ProcessCallBinding;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.runtime.routing.DesiredRoutingState;
import com.alibaba.compileflow.deploy.runtime.routing.LocalRoutingReconciler;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.assembly.EngineAssembly;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.runtime.ProcessCallDepthException;
import com.alibaba.compileflow.engine.core.runtime.ProcessExecutionGraphPreparer;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class VersionRuntimeManagerExpansionBudgetTest {
    private static final String NAMESPACE = "graph-budget";

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void rejectsDepthBeforeReadingUnknownChildAndPreservesOldRoute(ProcessRuntimeMode mode) throws Exception {
        try (Fixture fixture = new Fixture(mode, 2)) {
            ProcessRef.Version old = ref("root", "old");
            ProcessRef.Version root = ref("root", "new");
            ProcessRef.Version sibling = ref("sibling");
            ProcessRef.Version child = ref("child");
            ProcessRef.Version leaf = ref("leaf");
            fixture.add(old);
            fixture.add(sibling);
            fixture.add(leaf);
            fixture.add(child, leaf);
            fixture.add(root, sibling, child);
            await(fixture.reconciler.apply(route("old", 1)));
            fixture.reads.clear();

            assertExpansionFailure(fixture.reconciler.apply(route("new", 2)), "maximum depth of 2");

            assertThat(fixture.reads).containsExactly(root, sibling, child);
            assertThat(fixture.manager.snapshot().getRetainedRuntimeCount()).isEqualTo(1);
            assertThat(fixture.routing.getAliasRouteState().resolve(NAMESPACE, "root", "production"))
                .hasValueSatisfying(value -> assertThat(value.stableVersion()).isEqualTo(old));
            assertThat(fixture.engine.execute(ProcessRef.alias(NAMESPACE, "root", "production"), Map.of()).isSuccess()).isTrue();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void preservesOtherOwnersWhenLaterExpansionExceedsDepth(ProcessRuntimeMode mode) throws Exception {
        try (Fixture fixture = new Fixture(mode, 2)) {
            ProcessRef.Version root = ref("root");
            ProcessRef.Version shared = ref("shared");
            ProcessRef.Version child = ref("child");
            ProcessRef.Version leaf = ref("leaf");
            fixture.add(shared);
            fixture.add(leaf);
            fixture.add(child, leaf);
            fixture.add(root, shared, child);
            try (VersionRuntimeLease owner = await(fixture.manager.acquireInstallation(shared))) {
                assertThat(owner).isNotNull();
                fixture.reads.clear();
                assertExpansionFailure(fixture.manager.acquireInstallation(root), "maximum depth of 2");

                assertThat(fixture.reads).containsExactly(root, child);
                assertThat(fixture.manager.snapshot().getRetainedRuntimeCount()).isEqualTo(1);
                assertThat(fixture.engine.execute(shared, Map.of()).isSuccess()).isTrue();
            }
            assertThat(fixture.manager.snapshot().getRetainedRuntimeCount()).isZero();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void acceptsTheConfiguredDepthBoundary(ProcessRuntimeMode mode) throws Exception {
        try (Fixture fixture = new Fixture(mode, 2)) {
            ProcessRef.Version root = ref("root");
            ProcessRef.Version child = ref("child");
            fixture.add(child);
            fixture.add(root, child);
            assertThat(ProcessExecutionGraphPreparer.require(fixture.engine).graphLimits())
                .isEqualTo(new ProcessExecutionGraphPreparer.Limits(2, 4_096));

            try (VersionRuntimeLease owner = await(fixture.manager.acquireInstallation(root))) {
                assertThat(owner).isNotNull();
                assertThat(fixture.engine.execute(root, Map.of()).isSuccess()).isTrue();
                assertThat(fixture.reads).containsExactly(root, child);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void coreStillRejectsTheLongestPathThroughAlreadyPreparedSharedNodes(ProcessRuntimeMode mode) throws Exception {
        try (Fixture fixture = new Fixture(mode, 3)) {
            ProcessRef.Version root = ref("root");
            ProcessRef.Version child = ref("child");
            ProcessRef.Version leaf = ref("leaf");
            ProcessRef.Version bridge = ref("bridge");
            fixture.add(leaf);
            fixture.add(child, leaf);
            fixture.add(bridge, child);
            fixture.add(root, child, bridge);

            assertThatThrownBy(() -> await(fixture.manager.acquireInstallation(root)))
                .isInstanceOf(ExecutionException.class)
                .hasRootCauseInstanceOf(ProcessCallDepthException.class);

            assertThat(fixture.reads).containsExactly(root, child, leaf, bridge);
            assertThat(fixture.manager.snapshot().getRetainedRuntimeCount()).isZero();
        }
    }

    @Test
    void countsDuplicateTargetCallSitesBeforeReadingOrReservingDependencies() throws Exception {
        ProcessRef.Version root = ref("root");
        ProcessRef.Version child = ref("child");
        ProcessArtifactRuntimeLoader loader = fakeLoader(2);
        List<ProcessRef.Version> reads = new ArrayList<>();
        try (VersionRuntimeManager manager = manager(Map.of(root, artifact(root, child, child, child)), reads, loader)) {
            assertExpansionFailure(manager.acquireInstallation(root), "maximum of 2 call sites");

            assertThat(reads).containsExactly(root);
            verify(loader, never()).load(any());
            verify(loader, never()).release(any(), any(), any());
            assertThat(manager.snapshot().getRetainedRuntimeCount()).isZero();
        }
    }

    @Test
    void sharesOneCallSiteBudgetAcrossAllExpandedCallers() throws Exception {
        ProcessRef.Version root = ref("root");
        ProcessRef.Version child = ref("child");
        ProcessRef.Version leaf = ref("leaf");
        ProcessArtifactRuntimeLoader loader = fakeLoader(2);
        List<ProcessRef.Version> reads = new ArrayList<>();
        Map<ProcessRef.Version, ProcessArtifact> artifacts =
                Map.of(root, artifact(root, child), child, artifact(child, leaf, leaf), leaf, artifact(leaf));
        try (VersionRuntimeManager manager = manager(artifacts, reads, loader)) {
            assertExpansionFailure(manager.acquireInstallation(root), "maximum of 2 call sites");

            assertThat(reads).containsExactly(root, child);
            verify(loader, never()).load(any());
        }
    }

    @Test
    void countsASharedCallerOnceAndAcceptsTheExactCallSiteBudget() throws Exception {
        ProcessRef.Version root = ref("root");
        ProcessRef.Version left = ref("left");
        ProcessRef.Version right = ref("right");
        ProcessRef.Version shared = ref("shared");
        ProcessRef.Version leaf = ref("leaf");
        ProcessArtifactRuntimeLoader loader = fakeLoader(5);
        List<ProcessRef.Version> reads = new ArrayList<>();
        Map<ProcessRef.Version, ProcessArtifact> artifacts = Map.of(root, artifact(root, left, right), left,
                artifact(left, shared), right, artifact(right, shared), shared, artifact(shared, leaf), leaf,
                artifact(leaf));
        try (VersionRuntimeManager manager = manager(artifacts, reads, loader);
                VersionRuntimeLease owner = await(manager.acquireInstallation(root))) {
            assertThat(owner).isNotNull();
            assertThat(reads).containsExactly(root, left, shared, leaf, right);
            verify(loader, times(5)).load(any());
            verify(loader).prepare(root);
        }
    }

    private static ProcessArtifactRuntimeLoader fakeLoader(int maxCallSites) {
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(8, maxCallSites));
        when(loader.release(any(), any(), any())).thenReturn(ProcessArtifactRuntimeLoader.ReleaseResult.REMOVED);
        return loader;
    }

    private static VersionRuntimeManager manager(Map<ProcessRef.Version, ProcessArtifact> artifacts,
            List<ProcessRef.Version> reads, ProcessArtifactRuntimeLoader loader) {
        return VersionRuntimeManager.withOwnedRetryScheduler(key -> {
                    reads.add(key);
                    return Objects.requireNonNull(artifacts.get(key), "Missing test artifact");
                }, loader, Runnable::run, new LocalRoutingState(), Duration.ofHours(1), 1);
    }

    private static void assertExpansionFailure(CompletableFuture<?> future, String message) {
        assertThatThrownBy(() -> await(future))
            .isInstanceOf(ExecutionException.class)
            .hasCauseInstanceOf(DeploymentException.class)
            .cause()
            .hasMessageContaining(message);
    }

    private static <T> T await(CompletableFuture<T> future) throws Exception {
        return future.get(15, TimeUnit.SECONDS);
    }

    private static ProcessRef.Version ref(String code) {
        return ref(code, "v1");
    }

    private static ProcessRef.Version ref(String code, String version) {
        return ProcessRef.version(NAMESPACE, code, version);
    }

    private static DesiredRoutingState route(String version, long revision) {
        return DesiredRoutingState
            .builder()
            .namespace(NAMESPACE)
            .code("root")
            .alias("production")
            .stableVersion(version)
            .revision(revision)
            .actor("test")
            .updatedAt(revision)
            .build();
    }

    private static ProcessArtifact artifact(ProcessRef.Version ref, ProcessRef.Version... children) {
        StringBuilder xml = new StringBuilder("<bpm code=\"")
            .append(ref.code())
            .append("\"><start id=\"start\"><transition to=\"")
            .append(children.length == 0 ? "end" : "call0")
            .append("\"/></start>");
        List<ProcessCallBinding> bindings = new ArrayList<>();
        Map<String, ProcessRef.Version> targets = new LinkedHashMap<>();
        for (int index = 0; index < children.length; index++) {
            String id = "call" + index;
            ProcessRef.Version child = children[index];
            xml
                .append("<bpmCall id=\"")
                .append(id)
                .append("\" code=\"")
                .append(child.code())
                .append("\" version=\"")
                .append(child.version())
                .append("\"><transition to=\"")
                .append(index + 1 == children.length ? "end" : "call" + (index + 1))
                .append("\"/></bpmCall>");
            bindings.add(new ProcessCallBinding(id, child));
            targets.put(id, child);
        }
        xml.append("<end id=\"end\"/></bpm>");
        ProcessDefinition.Inline definition =
                ProcessDefinition.inline(ProcessModelType.TBBPM, ref.code(), xml.toString());
        return new ProcessArtifact(ref, definition, ProcessArtifactDigest.compute(definition, targets), bindings);
    }

    private static final class Fixture implements AutoCloseable {
        private final Map<ProcessRef.Version, ProcessArtifact> artifacts = new HashMap<>();
        private final List<ProcessRef.Version> reads = new ArrayList<>();
        private final LocalRoutingState routing = new LocalRoutingState();
        private final ProcessEngine engine;
        private final VersionRuntimeManager manager;
        private final LocalRoutingReconciler reconciler;

        private Fixture(ProcessRuntimeMode mode, int maxDepth) {
            ProcessEngineConfig config = ProcessEngineConfig
                .builder()
                .runtimeMode(mode)
                .maxCallDepth(maxDepth)
                .build();
            engine = EngineAssembly.create(config, EngineAssembly.assemble(config, routing));
            manager = VersionRuntimeManager.withOwnedRetryScheduler(key -> {
                        reads.add(key);
                        return Objects.requireNonNull(artifacts.get(key), "Missing test artifact");
                    }, new ProcessArtifactRuntimeLoader(engine), Runnable::run, routing, Duration.ofHours(1), 1);
            reconciler = new LocalRoutingReconciler(manager, routing, Set.of());
        }

        private void add(ProcessRef.Version ref, ProcessRef.Version... children) {
            artifacts.put(ref, artifact(ref, children));
        }

        @Override
        public void close() {
            manager.close();
            engine.close();
        }
    }
}
