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
package com.alibaba.compileflow.deploy.spring.boot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.runtime.artifact.ProcessArtifactResolver;
import com.alibaba.compileflow.deploy.runtime.observability.DeploymentRuntimeMetrics;
import com.alibaba.compileflow.deploy.runtime.routing.DesiredRoutingStateSubscriber;
import com.alibaba.compileflow.deploy.runtime.version.ProcessArtifactRuntimeLoader;
import com.alibaba.compileflow.deploy.runtime.version.VersionRuntimeManager;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.core.runtime.ProcessExecutionGraphPreparer;
import com.alibaba.compileflow.engine.spring.boot.autoconfigure.CompileFlowEnginePropertiesAutoConfiguration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class DeploymentRuntimeShutdownOwnershipTest {
    @Test
    void interruptedContextShutdownWaitsForBorrowedResolverBeforeDestroyingIt() {
        BlockingArtifactResolver resolver = new BlockingArtifactResolver();
        ProcessArtifactRuntimeLoader loader = mock(ProcessArtifactRuntimeLoader.class);
        when(loader.graphLimits()).thenReturn(new ProcessExecutionGraphPreparer.Limits(32, 128));
        when(loader.release("default", "order.flow", "v1")).thenReturn(
                ProcessArtifactRuntimeLoader.ReleaseResult.REMOVED);
        DesiredRoutingStateSubscriber subscriber = mock(DesiredRoutingStateSubscriber.class);
        doAnswer(invocation -> {
            // Interrupt after Spring has entered shutdown, immediately before the manager drain.
            Thread.currentThread().interrupt();
            return null;
        })
            .when(subscriber)
            .close();
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowEnginePropertiesAutoConfiguration.class,
                    CompileFlowDeployPropertiesAutoConfiguration.class, CompileFlowDeployRoutingAutoConfiguration.class,
                    CompileFlowDeployRuntimeAutoConfiguration.class))
            .withPropertyValues("compileflow.deploy.enabled=true", "compileflow.deploy.topology=DISTRIBUTED",
                    "compileflow.deploy.control-plane-enabled=false", "compileflow.deploy.runtime-worker-enabled=true",
                    "compileflow.deploy.artifact.mode=SOURCE", "compileflow.deploy.routing.codes[0]=order.flow")
            .withBean(ProcessEngineConfig.class, ProcessEngineConfig::defaults)
            .withBean(DeploymentRuntimeMetrics.class, DeploymentRuntimeMetrics::new)
            .withBean(ProcessArtifactRuntimeLoader.class, () -> loader)
            .withBean(DesiredRoutingStateSubscriber.class, () -> subscriber)
            .withBean(BlockingArtifactResolver.class, () -> resolver)
            .run(context -> {
                assertThat(context).hasNotFailed();
                VersionRuntimeManager manager = context.getBean(VersionRuntimeManager.class);
                var installation = manager.acquireInstallation(ProcessRef.version("default", "order.flow", "v1"));
                assertThat(resolver.entered.await(5, TimeUnit.SECONDS)).isTrue();

                var applicationContext = context.getSourceApplicationContext();
                CompletableFuture<Boolean> shutdown = new CompletableFuture<>();
                Thread closer = new Thread(() -> {
                    try {
                        applicationContext.close();
                        shutdown.complete(Thread.currentThread().isInterrupted());
                    } catch (Throwable failure) {
                        shutdown.completeExceptionally(failure);
                    }
                }, "deployment-context-close-test");
                closer.start();
                boolean returnedBeforeResolution;
                try {
                    try {
                        shutdown.get(1, TimeUnit.SECONDS);
                        returnedBeforeResolution = true;
                    } catch (TimeoutException stillDraining) {
                        returnedBeforeResolution = false;
                    }
                } finally {
                    resolver.finishResolution.countDown();
                    closer.join(5_000L);
                }

                assertThat(resolver.closedWhileResolving)
                    .as("Spring must not destroy a borrowed resolver while installation still uses it")
                    .isFalse();
                assertThat(returnedBeforeResolution).as("context close must wait for physical resolver exit").isFalse();
                assertThat(shutdown.get(5, TimeUnit.SECONDS)).as("shutdown must restore interruption after draining").isTrue();
                assertThat(resolver.closeCount).hasValue(1);
                assertThat(installation).isCompletedExceptionally();
            });
    }

    static final class BlockingArtifactResolver implements ProcessArtifactResolver, AutoCloseable {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch finishResolution = new CountDownLatch(1);
        private final AtomicBoolean resolving = new AtomicBoolean();
        private final AtomicBoolean closedWhileResolving = new AtomicBoolean();
        private final AtomicInteger closeCount = new AtomicInteger();

        @Override
        public ProcessArtifact resolve(ProcessRef.Version ref) throws Exception {
            resolving.set(true);
            entered.countDown();
            try {
                assertThat(finishResolution.await(5, TimeUnit.SECONDS)).isTrue();
                ProcessDefinition.Inline definition =
                        ProcessDefinition.inline(ProcessModelType.TBBPM, ref.code(), "<flow/>");
                return new ProcessArtifact(ref, definition, ProcessArtifactDigest.compute(definition, Map.of()));
            } finally {
                resolving.set(false);
            }
        }

        @Override
        public void close() {
            closeCount.incrementAndGet();
            closedWhileResolving.set(resolving.get());
        }
    }
}
