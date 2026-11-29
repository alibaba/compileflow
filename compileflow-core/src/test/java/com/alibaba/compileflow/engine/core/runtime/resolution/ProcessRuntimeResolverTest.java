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
package com.alibaba.compileflow.engine.core.runtime.resolution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessAliasTarget;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.routing.AliasAdmission;
import com.alibaba.compileflow.engine.core.routing.AliasSelection;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeEntry;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeRequest;
import com.alibaba.compileflow.engine.core.runtime.cache.ProcessRuntimeCache;
import com.alibaba.compileflow.engine.core.runtime.cache.RuntimeCacheKeys;
import com.alibaba.compileflow.engine.core.runtime.loading.ProcessRuntimeLoader;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasRoute;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ProcessRuntimeResolverTest {
    private static final ProcessRef.Alias ALIAS = ProcessRef.alias("ns", "route.test", "live");

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void retriesBothInstallationAndCacheMissDuringAliasHandoff(boolean missingInstallation) {
        LocalRoutingState local = new LocalRoutingState();
        local.getInstalledVersionState().markInstalled("ns", "route.test", "v2");
        if (!missingInstallation) {
            local.getInstalledVersionState().markInstalled("ns", "route.test", "v1");
        }
        ProcessRuntimeCache cache = mock(ProcessRuntimeCache.class);
        ProcessRuntimeEntry entry = mock(ProcessRuntimeEntry.class);
        when(cache.getIfPresent(RuntimeCacheKeys.forProcess("ns", "route.test", "v2"))).thenReturn(entry);
        AtomicInteger reads = new AtomicInteger();
        AliasAdmission admission = new AliasAdmission(alias -> Optional.of(ProcessAliasRoute.stable(alias,
                reads.incrementAndGet() == 1 ? "v1" : "v2", reads.get() == 1 ? 1 : 2)));
        ProcessRuntimeResolver resolver =
                new ProcessRuntimeResolver(cache, mock(ProcessRuntimeLoader.class), local, admission);
        ProcessRuntimeResolution result =
                resolver.resolve(getClass().getClassLoader(), ProcessRuntimeRequest.from(ALIAS));
        assertThat(result.entry()).isSameAs(entry);
        assertThat(result.aliasSelection().version().version()).isEqualTo("v2");
        assertThat(reads).hasValue(3);
    }

    @Test
    void retriesTheCompleteGraphOnlyAfterConfirmedRouteHandoff() {
        LocalRoutingState local = new LocalRoutingState();
        ProcessRuntimeCache cache = mock(ProcessRuntimeCache.class);
        for (String version : List.of("v1", "v2")) {
            local.getInstalledVersionState().markInstalled("ns", "route.test", version);
            when(cache.getIfPresent(RuntimeCacheKeys.forProcess("ns", "route.test", version)))
                .thenReturn(mock(ProcessRuntimeEntry.class));
        }
        AtomicInteger reads = new AtomicInteger();
        AliasAdmission admission = new AliasAdmission(alias -> Optional.of(ProcessAliasRoute.stable(alias,
                reads.incrementAndGet() == 1 ? "v1" : "v2", reads.get() == 1 ? 1 : 2)));
        ProcessRuntimeResolver resolver =
                new ProcessRuntimeResolver(cache, mock(ProcessRuntimeLoader.class), local, admission);
        AtomicInteger bindings = new AtomicInteger();
        ProcessRuntimeResolution result =
                resolver.resolve(getClass().getClassLoader(), ProcessRuntimeRequest.from(ALIAS), root -> {
            if (bindings.incrementAndGet() == 1) {
                throw new CompileFlowException(ErrorCode.CF_EXEC_012, "Retired child");
            }
            return root;
        });
        assertThat(result.version()).isEqualTo("v2");
        assertThat(result.aliasSelection().aliasRevision()).isEqualTo(2);
        assertThat(bindings).hasValue(2);
        assertThat(reads).hasValue(3);
    }

    @Test
    void rootAndGraphAcquisitionShareOneHandoffBudget() {
        LocalRoutingState local = new LocalRoutingState();
        local.getInstalledVersionState().markInstalled("ns", "route.test", "v2");
        ProcessRuntimeCache cache = mock(ProcessRuntimeCache.class);
        when(cache.getIfPresent(RuntimeCacheKeys.forProcess("ns", "route.test", "v2")))
            .thenReturn(mock(ProcessRuntimeEntry.class));
        AtomicInteger reads = new AtomicInteger();
        AliasAdmission admission = new AliasAdmission(alias -> Optional.of(ProcessAliasRoute.stable(alias,
                reads.incrementAndGet() == 1 ? "v1" : "v2", reads.get() == 1 ? 1 : 2)));
        ProcessRuntimeResolver resolver =
                new ProcessRuntimeResolver(cache, mock(ProcessRuntimeLoader.class), local, admission);
        AtomicInteger bindings = new AtomicInteger();
        assertThatThrownBy(() -> resolver.resolve(getClass().getClassLoader(), ProcessRuntimeRequest.from(ALIAS), root -> {
            bindings.incrementAndGet();
            throw new CompileFlowException(ErrorCode.CF_EXEC_012, "Second handoff");
        }))
            .hasMessageContaining("Second handoff");
        assertThat(bindings).hasValue(1);
        assertThat(reads).hasValue(3);
    }

    @Test
    void stableMissingChildAndNonAvailabilityFailuresAreNotRetried() {
        for (ErrorCode error : List.of(ErrorCode.CF_EXEC_012, ErrorCode.CF_CONFIG_001)) {
            LocalRoutingState local = new LocalRoutingState();
            local.getInstalledVersionState().markInstalled("ns", "route.test", "v1");
            ProcessRuntimeCache cache = mock(ProcessRuntimeCache.class);
            when(cache.getIfPresent(RuntimeCacheKeys.forProcess("ns", "route.test", "v1")))
                .thenReturn(mock(ProcessRuntimeEntry.class));
            AtomicInteger reads = new AtomicInteger();
            AliasAdmission admission = new AliasAdmission(alias -> {
                reads.incrementAndGet();
                return Optional.of(ProcessAliasRoute.stable(alias, "v1", 1));
            });
            ProcessRuntimeResolver resolver =
                    new ProcessRuntimeResolver(cache, mock(ProcessRuntimeLoader.class), local, admission);
            AtomicInteger bindings = new AtomicInteger();
            CompileFlowException original = new CompileFlowException(error, "Original failure");
            assertThatThrownBy(() -> resolver.resolve(getClass().getClassLoader(), ProcessRuntimeRequest.from(ALIAS), root -> {
                bindings.incrementAndGet();
                throw original;
            }))
                .isSameAs(original);
            assertThat(bindings).hasValue(1);
            assertThat(reads).hasValue(error == ErrorCode.CF_EXEC_012 ? 2 : 1);
        }
    }

    @Test
    void explicitAndPinnedSelectionsNeverReroute() {
        AtomicInteger reads = new AtomicInteger();
        AliasAdmission admission = new AliasAdmission(alias -> {
            reads.incrementAndGet();
            return Optional.of(ProcessAliasRoute.stable(alias, "v2", 2));
        });
        ProcessRuntimeResolver resolver = new ProcessRuntimeResolver(mock(ProcessRuntimeCache.class),
                mock(ProcessRuntimeLoader.class), new LocalRoutingState(), admission);
        ProcessRef.Version version = ProcessRef.version("ns", "route.test", "v1");
        for (ProcessRuntimeRequest request :
                List.of(ProcessRuntimeRequest.from(version),
                        ProcessRuntimeRequest.forAliasSelection(ALIAS,
                                new AliasSelection(version, ProcessAliasTarget.STABLE, 1)))) {
            assertThatThrownBy(() -> resolver.resolve(getClass().getClassLoader(), request))
                .isInstanceOfSatisfying(CompileFlowException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(ErrorCode.CF_EXEC_012));
        }
        assertThat(reads).hasValue(0);
    }

    @Test
    void unchangedAuthorityAndRepeatedHandoffsAreBounded() {
        for (boolean changing : new boolean[] {false, true}) {
            AtomicInteger reads = new AtomicInteger();
            AliasAdmission admission = new AliasAdmission(alias -> {
                int revision = reads.incrementAndGet();
                return Optional.of(ProcessAliasRoute.stable(alias, "v" + (changing ? revision : 1),
                        changing ? revision : 1));
            });
            ProcessRuntimeResolver resolver = new ProcessRuntimeResolver(mock(ProcessRuntimeCache.class),
                    mock(ProcessRuntimeLoader.class), new LocalRoutingState(), admission);
            assertThatThrownBy(() -> resolver.resolve(getClass().getClassLoader(), ProcessRuntimeRequest.from(ALIAS)))
                .isInstanceOfSatisfying(CompileFlowException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(ErrorCode.CF_EXEC_012));
            assertThat(reads).hasValue(changing ? 3 : 2);
        }
    }
}
