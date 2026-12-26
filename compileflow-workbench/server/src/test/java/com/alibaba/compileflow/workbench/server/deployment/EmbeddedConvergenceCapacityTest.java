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
package com.alibaba.compileflow.workbench.server.deployment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.api.command.CreateRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.PublishProcessVersionCommand;
import com.alibaba.compileflow.deploy.controlplane.outbox.RoutingOutboxDispatcher;
import com.alibaba.compileflow.deploy.runtime.routing.DesiredRoutingState;
import com.alibaba.compileflow.deploy.runtime.routing.LocalRoutingReconciler;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.SmartLifecycle;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@SpringBootTest(properties = "compileflow.deploy.outbox.dispatch-batch-size=1")
@ActiveProfiles("test")
@MockitoBean(name = "routingOutboxSchedulerLifecycle", types = SmartLifecycle.class, enforceOverride = true)
class EmbeddedConvergenceCapacityTest {
    @Autowired
    private ProcessDeploymentService deployments;
    @Autowired
    private RoutingOutboxDispatcher outbox;
    @Autowired
    private LocalRoutingState routing;
    @MockitoSpyBean
    private LocalRoutingReconciler reconciler;

    @Test
    void replacementConvergesWhileAnOutboxDeliveryIsPending() throws Exception {
        String code = "capacity-" + UUID.randomUUID();
        ProcessRef.Alias alias = ProcessRef.alias(code, "production");
        long revision = deploy(alias, "v1", 0L);
        // Deliver an older routing record explicitly so the periodic scheduler cannot race this test.
        CountDownLatch admitted = new CountDownLatch(1);
        CountDownLatch resume = new CountDownLatch(1);
        doAnswer(invocation -> {
            DesiredRoutingState change = invocation.getArgument(0);
            if (change.getRevision() == revision && code.equals(change.getCode())) {
                admitted.countDown();
                assertThat(resume.await(25, TimeUnit.SECONDS)).isTrue();
            }
            return invocation.callRealMethod();
        }).when(reconciler).apply(any());

        var worker = Executors.newSingleThreadExecutor();
        try {
            var delivery = worker.submit(outbox::dispatch);
            assertThat(admitted.await(10, TimeUnit.SECONDS)).isTrue();
            long replacement = deploy(alias, "v2", revision);
            assertThat(routing.getAliasRouteState().resolve(alias)).hasValueSatisfying(route -> {
                assertThat(route.revision()).isEqualTo(replacement);
                assertThat(route.stableVersion().version()).isEqualTo("v2");
            });
            resume.countDown();
            assertThat(delivery.get(10, TimeUnit.SECONDS).delivered()).isEqualTo(1);
            assertThat(routing.getAliasRouteState().resolve(alias))
                .hasValueSatisfying(route -> assertThat(route.revision()).isEqualTo(replacement));
        } finally {
            resume.countDown();
            worker.shutdownNow();
            assertThat(worker.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private long deploy(ProcessRef.Alias alias, String version, long revision) {
        var ref = ProcessRef.version(alias.namespace(), alias.code(), version);
        String source = """
                <bpm code="%s" name="%s"><start id="s"><transition to="e"/></start><end id="e"/></bpm>
                """
            .formatted(alias.code(), version);
        deployments.publish(
                new PublishProcessVersionCommand(ref,
                        ProcessDefinition.inline(ProcessModelType.TBBPM, alias.code(), source), "test", Map.of()));
        return deployments
            .createRollout(CreateRolloutCommand
                .allAtOnce(alias, ref, revision)
                .actor("test")
                .idempotencyKey(UUID.randomUUID().toString())
                .build())
            .getAliasRevision();
    }
}
