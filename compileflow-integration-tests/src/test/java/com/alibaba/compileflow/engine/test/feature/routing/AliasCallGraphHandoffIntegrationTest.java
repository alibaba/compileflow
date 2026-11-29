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
package com.alibaba.compileflow.engine.test.feature.routing;

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.api.artifact.ProcessCallBinding;
import com.alibaba.compileflow.deploy.runtime.routing.DesiredRoutingState;
import com.alibaba.compileflow.deploy.runtime.routing.LocalRoutingReconciler;
import com.alibaba.compileflow.deploy.runtime.version.ProcessArtifactRuntimeLoader;
import com.alibaba.compileflow.deploy.api.runtime.VersionRuntimeLease;
import com.alibaba.compileflow.deploy.runtime.version.VersionRuntimeManager;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.DefaultProcessEngine;
import com.alibaba.compileflow.engine.core.assembly.EngineAssembly;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.runtime.cache.ProcessRuntimeCache;
import com.alibaba.compileflow.engine.core.runtime.cache.RuntimeCacheKeys;
import com.google.common.cache.Cache;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class AliasCallGraphHandoffIntegrationTest {
    private static final String NS = "handoff";
    private static final String ROOT = "handoff.parent";
    private static final String CHILD = "handoff.child";

    private static ProcessDefinition.Inline parent(String cv) {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, ROOT,
                """
            <bpm code="%s">
              <var name="marker" dataType="java.lang.String" inOutType="return"/>
              <start id="s"><transition to="c"/></start>
              <bpmCall id="c" code="%s" version="%s">
                <output source="marker" target="marker"/>
                <transition to="e"/>
              </bpmCall>
              <end id="e"/>
            </bpm>
            """
                    .formatted(ROOT, CHILD, cv));
    }

    private static ProcessDefinition.Inline child(String marker) {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, CHILD,
                """
            <bpm code="%s">
              <var name="marker" dataType="java.lang.String" inOutType="return"/>
              <start id="s"><transition to="m"/></start>
              <scriptTask id="m">
                <action type="script" language="java">
                  <output target="marker" dataType="java.lang.String"/>
                  <code><![CDATA[return "%s";]]></code>
                </action>
                <transition to="e"/>
              </scriptTask>
              <end id="e"/>
            </bpm>
            """
                    .formatted(CHILD, marker));
    }

    private static Object field(Object obj, String name) throws Exception {
        Field f = obj.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(obj);
    }

    private static DesiredRoutingState route(String version, long rev) {
        return DesiredRoutingState
            .builder()
            .namespace(NS)
            .code(ROOT)
            .alias("prod")
            .stableVersion(version)
            .revision(rev)
            .actor("probe")
            .updatedAt(System.currentTimeMillis())
            .build();
    }

    private static ProcessArtifact artifact(ProcessRef.Version ref, ProcessDefinition.Inline def,
            ProcessRef.Version child) {
        var bindings = child == null ? List.<ProcessCallBinding>of() : List.of(new ProcessCallBinding("c", child));
        return new ProcessArtifact(ref, def,
                ProcessArtifactDigest.compute(def, child == null ? Map.of() : Map.of("c", child)), bindings);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void aliasHandoffPreservesAnAcquiredGraphOrReacquiresTheCompleteNewGraph(ProcessRuntimeMode mode) throws Exception {
        run(mode, false, false);
        run(mode, true, false);
        run(mode, false, true);
    }

    private static void run(ProcessRuntimeMode mode, boolean installationLease, boolean sharedChild) throws Exception {
        LocalRoutingState state = new LocalRoutingState();
        ProcessEngineConfig cfg = ProcessEngineConfig.builder().runtimeMode(mode).build();
        DefaultProcessEngine engine = EngineAssembly.create(cfg, EngineAssembly.assemble(cfg, state));
        ExecutorService worker = Executors.newSingleThreadExecutor();
        ExecutorService installs = Executors.newFixedThreadPool(2);
        VersionRuntimeManager manager = null;
        VersionRuntimeLease hold = null;
        CountDownLatch retirementDone = new CountDownLatch(1);

        try {
            var alias = ProcessRef.alias(NS, ROOT, "prod");
            var r1 = ProcessRef.version(NS, ROOT, "v1");
            var r2 = ProcessRef.version(NS, ROOT, "v2");
            var c1 = ProcessRef.version(NS, CHILD, "c1");
            var c2 = ProcessRef.version(NS, CHILD, "c2");
            Map<ProcessRef.Version, ProcessArtifact> artifacts = new HashMap<>();
            artifacts.put(c1, artifact(c1, child("c1"), null));
            artifacts.put(c2, artifact(c2, child("c2"), null));
            artifacts.put(r1, artifact(r1, parent("c1"), c1));
            artifacts.put(r2, artifact(r2, parent(sharedChild ? "c1" : "c2"), sharedChild ? c1 : c2));
            manager = VersionRuntimeManager.withOwnedRetryScheduler(k -> Objects.requireNonNull(artifacts.get(k)),
                    new ProcessArtifactRuntimeLoader(engine), installs, state, Duration.ofSeconds(10), 4);
            LocalRoutingReconciler reconciler = new LocalRoutingReconciler(manager, state, Set.of());
            reconciler.apply(route("v1", 1)).get(5, TimeUnit.SECONDS);
            if (installationLease) {
                hold = manager.acquireInstallation(r1).get(5, TimeUnit.SECONDS);
            }
            assertThat(engine.execute(alias, Map.of()).orElseThrow()).containsEntry("marker", "c1");
            Cache<?, ?> delegate = (Cache<?, ?>) field(engine, "processCallGraphs");
            CountDownLatch rootAcquired = new CountDownLatch(1);
            AtomicBoolean once = new AtomicBoolean(true);
            InvocationHandler handler =
                    (p, m, a) -> {
                // Pause after atomic root admission, before capturing its complete call graph.
                if (m.getName().equals("getIfPresent") && a[0].equals(r1) && once.compareAndSet(true, false)) {
                    rootAcquired.countDown();
                    if (!retirementDone.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("timed out");
                    }
                }
                try {
                    return m.invoke(delegate, a);
                } catch (InvocationTargetException e) {
                    throw e.getCause();
                }
            };
            Cache<?, ?> proxy =
                    (Cache<?, ?>) Proxy.newProxyInstance(Cache.class.getClassLoader(), new Class<?>[] {Cache.class},
                            handler);
            Field cf = DefaultProcessEngine.class.getDeclaredField("processCallGraphs");
            cf.setAccessible(true);
            cf.set(engine, proxy);
            Future<ProcessResult<Map<String, Object>>> request = worker.submit(() -> engine.execute(alias, Map.of()));
            assertThat(rootAcquired.await(5, TimeUnit.SECONDS)).as("root acquired before retirement").isTrue();
            reconciler.apply(route("v2", 2)).get(5, TimeUnit.SECONDS);
            ProcessRuntimeCache realCache = (ProcessRuntimeCache) field(engine, "runtimeCache");
            assertThat(state.getAliasRouteState().resolve(NS, ROOT, "prod").orElseThrow().revision()).isEqualTo(2);
            assertThat(realCache.getIfPresent(RuntimeCacheKeys.forProcess(NS, ROOT, "v1")) != null).isEqualTo(
                    installationLease);
            assertThat(realCache.getIfPresent(RuntimeCacheKeys.forProcess(NS, CHILD, "c1")) != null)
                .isEqualTo(installationLease || sharedChild);
            retirementDone.countDown();
            var result = request.get(5, TimeUnit.SECONDS);
            assertThat(result.isSuccess())
                .as("mode=%s lease=%s shared=%s error=%s", mode, installationLease, sharedChild, result.getError())
                .isTrue();

            assertThat(result.getExecution().getProcessVersion()).isEqualTo(installationLease || sharedChild ? r1 : r2);
            assertThat(result.getOutput()).containsEntry("marker", installationLease || sharedChild ? "c1" : "c2");
            var next = engine.execute(alias, Map.of());
            assertThat(next.orElseThrow()).containsEntry("marker", sharedChild ? "c1" : "c2");
            assertThat(next.getExecution().getProcessVersion()).isEqualTo(r2);
        } finally {
            retirementDone.countDown();
            if (hold != null) {
                hold.close();
            }
            if (manager != null) {
                manager.close();
            }
            worker.shutdownNow();
            installs.shutdownNow();
            engine.close();
        }
    }
}
