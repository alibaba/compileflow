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
package com.alibaba.compileflow.engine.core.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.engine.AliasRoutingOptions;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessAliasTarget;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessExecutorConfig;
import com.alibaba.compileflow.engine.core.concurrent.ProcessEngineExecutors;
import com.alibaba.compileflow.engine.core.routing.AliasSelection;
import com.alibaba.compileflow.engine.core.routing.InstalledVersionState;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.runtime.cache.ProcessRuntimeCache;
import com.alibaba.compileflow.engine.core.runtime.cache.RuntimeCacheKeys;
import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallGraph;
import com.alibaba.compileflow.engine.core.runtime.context.EngineExecutionContext;
import com.alibaba.compileflow.engine.core.runtime.loading.ProcessRuntimeLoader;
import com.alibaba.compileflow.engine.core.runtime.resolution.ProcessRuntimeResolver;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class RuntimeAdmissionIdentityTest {
    private static final ProcessRef.Version VERSION = ProcessRef.version("tenant", "order.flow", "v1");
    private static final ProcessRef.Alias ALIAS = ProcessRef.alias("tenant", "order.flow", "live");

    @Test
    void exactRequestsReuseTheValidatedIdentityWithoutChangingDefinitionOrBindingKey() {
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, VERSION.code(), "<flow/>");
        ProcessRuntimeRequest source = ProcessRuntimeRequest.versioned(VERSION, definition);
        for (ProcessRuntimeRequest request :
                List.of(ProcessRuntimeRequest.from(VERSION), source,
                        ProcessRuntimeRequest.forProcessIdentity(VERSION.namespace(), VERSION.code(), VERSION))) {
            assertThat(request.getVersionRef()).isSameAs(VERSION);
            assertThat(request.withVersion("v1")).isSameAs(request);
            assertThat(request.withAliasRouting(AliasRoutingOptions.defaults())).isSameAs(request);
            assertThatThrownBy(() -> request.withAliasRouting(new AliasRoutingOptions("customer")))
                .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(source.withVersion("v2").getDefinition()).isSameAs(definition);
        assertThat(source.getVersion()).isEqualTo("v1");
        assertThat(RuntimeCacheKeys.forProcess(VERSION))
            .isEqualTo("tenant#order.flow#v1")
            .isEqualTo(RuntimeCacheKeys.forProcess("tenant", "order.flow", "v1"));
    }

    @Test
    void aliasRoutingAndPinnedAttributionAreScopedToTheOriginalRequest() {
        AliasRoutingOptions options = new AliasRoutingOptions("customer");
        AliasSelection selection = new AliasSelection(VERSION, ProcessAliasTarget.STABLE, 3);
        ProcessRuntimeRequest request =
                ProcessRuntimeRequest.forAliasSelection(ALIAS, selection).withAliasRouting(options);
        assertThat(request.getVersionRef()).isSameAs(VERSION);
        assertThat(request.getAliasRef()).isSameAs(ALIAS);
        assertThat(request.getAliasSelection()).isSameAs(selection);
        assertThat(request.getAliasRouting()).isSameAs(options);
        ProcessRuntimeRequest exact = request.withVersion("v1");
        assertThat(exact.getAliasRef()).isNull();
        assertThat(exact.getAliasSelection()).isNull();
        assertThat(exact.getAliasRouting()).isEqualTo(AliasRoutingOptions.defaults());
        assertThatThrownBy(() -> ProcessRuntimeRequest.forAliasSelection(ProcessRef.alias("other", VERSION.code(),
                        ALIAS.alias()), selection))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rawIdentityBoundariesStillRejectInvalidAndMismatchedKeys() {
        InstalledVersionState state = new InstalledVersionState();
        assertThatThrownBy(() -> ProcessRuntimeRequest.forProcessIdentity("other", VERSION.code(), VERSION))
            .isInstanceOf(IllegalArgumentException.class);
        for (String invalid : List.of(" ", "a#b", " leading", "a​b")) {
            assertThatThrownBy(() -> ProcessRuntimeRequest.forProcessIdentity(invalid, "flow", null))
                .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> ProcessRuntimeRequest.forProcessIdentity("tenant", invalid, null))
                .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> ProcessRuntimeRequest.from(VERSION).withVersion(invalid))
                .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> state.list("tenant", invalid)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> state.getIfInstalled("tenant", "flow", invalid, () -> true))
                .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> RuntimeCacheKeys.forProcess(invalid, "flow", "v1"))
                .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void warmReferenceDoesNotBypassReadinessAfterWithdrawalEvenIfTheCacheStillHits() {
        LocalRoutingState local = new LocalRoutingState();
        InstalledVersionState versions = local.getInstalledVersionState();
        versions.markInstalled("tenant", "order.flow", "v1");
        versions.markInstalled("tenant", "order.flow", "v2");
        versions.markInstalled("other", "order.flow", "v1");
        ProcessRuntimeCache cache = mock(ProcessRuntimeCache.class);
        ProcessRuntimeEntry entry = mock(ProcessRuntimeEntry.class);
        when(cache.getIfPresent("tenant#order.flow#v1")).thenReturn(entry);
        ProcessRuntimeResolver resolver = new ProcessRuntimeResolver(cache, mock(ProcessRuntimeLoader.class), local);
        ProcessRuntimeRequest request = ProcessRuntimeRequest.from(VERSION);
        assertThat(resolver.resolve(getClass().getClassLoader(), request).entry()).isSameAs(entry);
        versions.markUninstalled("tenant", "order.flow", "v1");
        assertThatThrownBy(() -> resolver.resolve(getClass().getClassLoader(), request))
            .isInstanceOfSatisfying(CompileFlowException.class, error -> assertThat(error.getErrorCode())
                .isEqualTo(ErrorCode.CF_EXEC_012));
        verify(cache).getIfPresent("tenant#order.flow#v1");
    }

    @Test
    void executionMetadataUsesTheBoundVersionAndPreservesTheRequestedVersionBeforeBinding() {
        ProcessRuntimeEntry entry = mock(ProcessRuntimeEntry.class);
        when(entry.getRuntimeIdentity())
            .thenReturn(RuntimeTestFixtures.runtimeIdentity(RuntimeTestFixtures.versioned("tenant", "order.flow", "v1",
                            "<flow/>"), getClass().getClassLoader()));
        ProcessCallGraph.ProcessNode root =
                new ProcessCallGraph.ProcessNode("root", VERSION.namespace(), VERSION.code(), VERSION, entry);
        try (ProcessEngineExecutors executors = ProcessEngineExecutors.create("version-test",
                ProcessExecutorConfig.builder().runtimeLoadMaxConcurrency(1).actionTimeoutMaxConcurrency(1).build())) {
            EngineExecutionContext context = EngineExecutionContext
                .builder()
                .traceId("trace-1")
                .invocationId("invocation-1")
                .namespace(VERSION.namespace())
                .processCode(VERSION.code())
                .processVersion("v1")
                .processCallInvoker(RuntimeTestFixtures.rejectingProcessCallInvoker())
                .executors(executors)
                .componentResolver(ProcessComponentResolver.disabled())
                .scriptExecutors(ScriptExecutorRegistry.from(List.of()))
                .build();
            assertThat(context.processExecution().getProcessVersion()).isEqualTo(VERSION);
            context.bindInvocation(new ProcessCallGraph(root, Map.of()), root, null);
            assertThat(context.processExecution().getProcessVersion()).isSameAs(VERSION);
        }
    }
}
