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
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.api.artifact.ProcessCallBinding;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.assembly.EngineAssembly;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class VersionRuntimeManagerRootReservationTest {
    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void failedParentCannotReleaseAnInFlightDirectRoot(ProcessRuntimeMode mode) throws Exception {
        ProcessRef.Version direct = ProcessRef.version("root-reservation", "direct", "v1");
        ProcessRef.Version parent = ProcessRef.version("root-reservation", "parent", "v1");
        ProcessRef.Version missing = ProcessRef.version("root-reservation", "missing", "v1");
        ProcessArtifact directArtifact = artifact(direct);
        ProcessArtifact parentArtifact = artifact(parent, direct, missing);
        LocalRoutingState routing = new LocalRoutingState();
        ProcessEngineConfig config = ProcessEngineConfig.builder().runtimeMode(mode).build();
        ProcessEngine engine = EngineAssembly.create(config, EngineAssembly.assemble(config, routing));
        ProcessArtifactRuntimeLoader loader = spy(new ProcessArtifactRuntimeLoader(engine));
        CountDownLatch directPrepared = new CountDownLatch(1);
        CountDownLatch finishDirectPreparation = new CountDownLatch(1);
        CountDownLatch installationsFinished = new CountDownLatch(2);
        AtomicInteger preparations = new AtomicInteger();
        doAnswer(invocation -> {
            invocation.callRealMethod();
            if (preparations.incrementAndGet() == 1) {
                directPrepared.countDown();
                assertThat(finishDirectPreparation.await(10, TimeUnit.SECONDS)).isTrue();
            }
            return null;
        }).when(loader).prepare(direct);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        VersionRuntimeManager manager = VersionRuntimeManager.withOwnedRetryScheduler(ref -> {
                    if (ref.equals(direct)) {
                        return directArtifact;
                    }
                    if (ref.equals(parent)) {
                        return parentArtifact;
                    }
                    throw new IllegalStateException("expected dependency resolution failure");
                }, loader, task -> executor.execute(() -> {
                    try {
                        task.run();
                    } finally {
                        installationsFinished.countDown();
                    }
                }), routing, Duration.ofHours(1), 2);
        try {
            CompletableFuture<VersionRuntimeLease> directInstallation = manager.acquireInstallation(direct);
            assertThat(directPrepared.await(10, TimeUnit.SECONDS)).isTrue();
            CompletableFuture<VersionRuntimeLease> parentInstallation = manager.acquireInstallation(parent);
            assertThatThrownBy(() -> parentInstallation.get(10, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasCauseInstanceOf(IllegalStateException.class)
                .hasRootCauseMessage("expected dependency resolution failure");
            assertThat(preparations).hasValue(2);

            verify(loader, times(0)).release(direct.namespace(), direct.code(), direct.version());
            // Close the lease from the completion callback while the installation task still
            // owns its root reservation. Completing the Future does not end that task.
            CompletableFuture<Void> execution = directInstallation.thenAccept(lease -> {
                try (lease) {
                    assertThat(engine.execute(direct, Map.of()).isSuccess())
                        .as("A successful direct-root installation lease must retain an executable runtime")
                        .isTrue();
                    assertThat(manager.snapshot().getRetainedRuntimeCount()).isEqualTo(1);
                    verify(loader, times(0)).release(direct.namespace(), direct.code(), direct.version());
                }
            });
            finishDirectPreparation.countDown();
            execution.get(10, TimeUnit.SECONDS);
            // Observe cleanup after both installation tasks have released their reservations.
            assertThat(installationsFinished.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(manager.snapshot().getRetainedRuntimeCount()).isZero();
            verify(loader, times(1)).release(direct.namespace(), direct.code(), direct.version());
        } finally {
            finishDirectPreparation.countDown();
            manager.close();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
            engine.close();
        }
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
}
