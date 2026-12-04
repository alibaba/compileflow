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

import com.alibaba.compileflow.engine.core.assembly.EngineAssembly;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import org.mockito.ArgumentCaptor;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogRecord;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogService;
import com.alibaba.compileflow.deploy.api.runtime.ProcessVersionRuntime;
import com.alibaba.compileflow.engine.ProcessAliasTarget;
import com.alibaba.compileflow.engine.AliasRoutingOptions;
import com.alibaba.compileflow.common.extension.Extension;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import com.alibaba.compileflow.engine.spi.routing.AliasTargeting;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasTargetingPolicy;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasTargetingContext;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.io.TempDir;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessExecutionOptions;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.routing.AliasAdmission;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasRoute;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasRouteSource;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;

public class PublishedProcessExecutionBoundaryTest {
    private static final ProcessRef.Alias ALIAS = ProcessRef.alias("default", "test.execution.boundary", "production");
    private static final ProcessRef.Version VERSION = ProcessRef.version("default", ALIAS.code(), "v1");

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void dynamicallyMissingChildDoesNotReplayBusinessActions(ProcessRuntimeMode mode) {
        Actions actions = new Actions();
        AtomicInteger admissionReads = new AtomicInteger();
        ExecutionLogService logs = mock(ExecutionLogService.class);
        ProcessAliasRouteSource routes = routes(admissionReads);
        try (ProcessEngine engine = engine(mode, actions, routes)) {
            engine.runtime().load(VERSION, definition(false));
            PublishedProcessExecutionService service = service(engine, logs);
            var response = service.execute(ALIAS, Map.of(), ProcessExecutionOptions.defaults());
            assertThat(response.success()).isFalse();
            assertThat(response.errorCode()).isEqualTo("CF_EXEC_012");
            assertThat(actions.calls.get()).isEqualTo(1);
            assertThat(admissionReads.get()).isEqualTo(1);

            actions.calls.set(0);
            admissionReads.set(0);
            var pin =
                    new PublishedProcessExecutionService.AliasPin(ALIAS, VERSION.version(), 1, ProcessAliasTarget.STABLE);
            assertThat(service.execute(pin, Map.of(), ProcessExecutionOptions.defaults()).errorCode()).isEqualTo(
                    "CF_EXEC_012");
            assertThat(actions.calls.get()).isEqualTo(1);
            assertThat(admissionReads.get()).isZero();

            actions.calls.set(0);
            assertThat(engine.execute(VERSION, Map.of()).getError().getCode()).isEqualTo("CF_EXEC_012");
            assertThat(actions.calls.get()).isEqualTo(1);
            assertThat(admissionReads.get()).isZero();

            actions.calls.set(0);
            assertThat(engine.execute(ALIAS, Map.of()).getError().getCode()).isEqualTo("CF_EXEC_012");
            assertThat(actions.calls.get()).isEqualTo(1);
            assertThat(admissionReads.get()).isEqualTo(1);
            ArgumentCaptor<ExecutionLogRecord> records = ArgumentCaptor.forClass(ExecutionLogRecord.class);
            verify(logs, times(2)).persist(records.capture());
            assertThat(records.getAllValues()).allSatisfy(record -> {
                assertThat(record.processCode()).isEqualTo(ALIAS.code());
                assertThat(record.status()).isEqualTo("failed");
                assertThat(record.routeAlias()).isEqualTo(ALIAS.alias());
                assertThat(record.routeRevision()).isEqualTo(1L);
            });
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void declaredMissingChildFailsBeforeAnyBusinessAction(ProcessRuntimeMode mode) {
        Actions actions = new Actions();
        AtomicInteger admissionReads = new AtomicInteger();
        ExecutionLogService logs = mock(ExecutionLogService.class);
        ProcessAliasRouteSource routes = routes(admissionReads);
        try (ProcessEngine engine = engine(mode, actions, routes)) {
            engine.runtime().load(VERSION, definition(true));
            var response = service(engine, logs).execute(ALIAS, Map.of(), ProcessExecutionOptions.defaults());
            assertThat(response.success()).isFalse();
            assertThat(response.errorCode()).isEqualTo("CF_EXEC_012");
            assertThat(actions.calls.get()).isZero();
            assertThat(admissionReads.get()).isEqualTo(1);
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void declaredTargetingControlsWorkbenchExecutionAndQueuedPins(ProcessRuntimeMode mode, @TempDir Path root)
            throws Exception {
        Path serviceDeclaration = root.resolve("META-INF/services/" + Extension.class.getName());
        Files.createDirectories(serviceDeclaration.getParent());
        Files.writeString(serviceDeclaration, CandidateTargetingPolicy.class.getName() + "\n");
        AliasRoutingOptions routing = new AliasRoutingOptions("user-1");
        ProcessAliasRoute baseline = ProcessAliasRoute.canary(ALIAS, "v1", "v2", 5_000, 9L);
        assertThat(new AliasAdmission(alias -> Optional.of(baseline)).admit(ALIAS, routing).target())
            .isEqualTo(ProcessAliasTarget.STABLE);

        ProcessAliasRoute targeted =
                ProcessAliasRoute.canary(ALIAS, "v1", "v2", 5_000, new AliasTargeting("test-force-candidate"), 9L);
        AliasAdmission hostAdmission = new AliasAdmission(alias -> Optional.of(targeted));
        ExecutionLogService logs = mock(ExecutionLogService.class);
        try (URLClassLoader loader = new URLClassLoader(new URL[] {root.toUri().toURL()}, getClass().getClassLoader())) {
            ProcessEngineConfig config = ProcessEngineConfig.builder().runtimeMode(mode).classLoader(loader).build();
            try (ProcessEngine engine =
                    EngineAssembly.create(config,
                            EngineAssembly.assemble(config, new LocalRoutingState(), hostAdmission))) {
                engine.runtime().load(VERSION, markerDefinition("stable"));
                engine.runtime().load(ProcessRef.version(ALIAS.namespace(), ALIAS.code(), "v2"),
                        markerDefinition("candidate"));
                PublishedProcessExecutionService service = new PublishedProcessExecutionService(engine,
                        new DefaultListableBeanFactory().getBeanProvider(ProcessVersionRuntime.class), logs);
                ProcessExecutionOptions options = ProcessExecutionOptions.builder().aliasRouting(routing).build();
                var response = service.execute(ALIAS, Map.of(), options);
                assertThat(response.success()).isTrue();
                assertThat(response.result()).containsEntry("marker", "candidate");
                assertThat(response.routing().effectiveVersion()).isEqualTo("v2");
                assertThat(response.routing().target()).isEqualTo(ProcessAliasTarget.CANDIDATE);
                assertThat(response.routing().routeRevision()).isEqualTo("9");

                var pin = service.resolveAliasPin(ALIAS.code(), ALIAS.namespace(), ALIAS.alias(), routing);
                assertThat(pin.version()).isEqualTo("v2");
                assertThat(pin.target()).isEqualTo(ProcessAliasTarget.CANDIDATE);
                assertThat(pin.routeRevision()).isEqualTo(9L);
                var queuedResponse = service.execute(pin, Map.of(), ProcessExecutionOptions.defaults());
                assertThat(queuedResponse.success()).isTrue();
                assertThat(queuedResponse.result()).containsEntry("marker", "candidate");
                assertThat(queuedResponse.routing().target()).isEqualTo(ProcessAliasTarget.CANDIDATE);

                ArgumentCaptor<ExecutionLogRecord> records = ArgumentCaptor.forClass(ExecutionLogRecord.class);
                verify(logs, times(2)).persist(records.capture());
                assertThat(records.getAllValues())
                    .extracting(ExecutionLogRecord::invocationId)
                    .containsExactly(response.invocationId(), queuedResponse.invocationId());
                assertThat(records.getAllValues()).allSatisfy(record -> {
                    assertThat(record.status()).isEqualTo("success");
                    assertThat(record.effectiveVersion()).isEqualTo("v2");
                    assertThat(record.requestedVersion()).isNull();
                    assertThat(record.routingSource()).isEqualTo("alias");
                    assertThat(record.routeAlias()).isEqualTo(ALIAS.alias());
                    assertThat(record.routeRevision()).isEqualTo(9L);
                });
            }
        }
    }

    private static ProcessDefinition markerDefinition(String marker) {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, ALIAS.code(),
                """
                <bpm code="%s">
                  <var name="marker" dataType="java.lang.String" inOutType="return" defaultValue="%s"/>
                  <start id="start"><transition to="end"/></start>
                  <end id="end"/>
                </bpm>
                """
                    .formatted(ALIAS.code(), marker));
    }

    @ExtensionRealization
    public static final class CandidateTargetingPolicy implements ProcessAliasTargetingPolicy {
        @Override
        public String name() {
            return "test-force-candidate";
        }

        @Override
        public Optional<ProcessAliasTarget> target(ProcessAliasTargetingContext context) {
            return Optional.of(ProcessAliasTarget.CANDIDATE);
        }
    }

    private static ProcessAliasRouteSource routes(AtomicInteger admissionReads) {
        return alias -> {
            admissionReads.incrementAndGet();
            return Optional.of(ProcessAliasRoute.stable(alias, VERSION.version(), 1));
        };
    }

    private static ProcessEngine engine(ProcessRuntimeMode mode, Actions actions, ProcessAliasRouteSource routes) {
        ProcessEngineConfig config = ProcessEngineConfig
            .builder()
            .runtimeMode(mode)
            .aliasRouteSource(routes)
            .build();
        ProcessEngine engine = EngineAssembly.create(config,
                EngineAssembly.assemble(config, new LocalRoutingState(), null, new ActionsResolver(actions)));
        actions.engine = engine;
        return engine;
    }

    private record ActionsResolver(Actions actions) implements ProcessComponentResolver {
        @Override
        public <T> T resolve(String name, Class<T> requiredType) {
            assertThat(name).isEqualTo("actions");
            return requiredType.cast(actions);
        }
    }

    private static PublishedProcessExecutionService service(ProcessEngine engine, ExecutionLogService logs) {
        return new PublishedProcessExecutionService(engine,
                new DefaultListableBeanFactory().getBeanProvider(ProcessVersionRuntime.class), logs);
    }

    private static ProcessDefinition definition(boolean declaredCall) {
        String child = declaredCall
                ? """
                  <bpmCall id="child" code="missing.child" version="v99"><transition to="end"/></bpmCall>
                  """
                : """
                  <autoTask id="child"><action type="bean" bean="actions" class="%s"
                    method="missingChild"/><transition to="end"/></autoTask>
                  """
            .formatted(Actions.class.getName());
        return ProcessDefinition.inline(ProcessModelType.TBBPM, ALIAS.code(),
                """
                <bpm code="%s">
                  <start id="start"><transition to="a"/></start>
                  <autoTask id="a"><action type="bean" bean="actions" class="%s"
                    method="businessAction"/><transition to="child"/></autoTask>
                  %s
                  <end id="end"/>
                </bpm>
                """
                    .formatted(ALIAS.code(), Actions.class.getName(), child));
    }

    public static final class Actions {
        private final AtomicInteger calls = new AtomicInteger();
        private ProcessEngine engine;

        public void businessAction() {
            calls.incrementAndGet();
        }

        public void missingChild() {
            engine.execute(ProcessRef.version("default", "missing.child", "v99"), Map.of()).orElseThrow();
        }
    }
}
