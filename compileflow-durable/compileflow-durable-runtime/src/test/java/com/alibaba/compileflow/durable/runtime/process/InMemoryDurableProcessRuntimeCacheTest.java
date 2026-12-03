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
package com.alibaba.compileflow.durable.runtime.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.runtime.mapping.DurableValueMappings;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.MachineTurnResult;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceResult;
import com.alibaba.compileflow.durable.runtime.kernel.TurnBudget;
import com.alibaba.compileflow.durable.runtime.program.DurableCompilerTestSupport;
import com.alibaba.compileflow.durable.runtime.program.DurableExecutionContext;
import com.alibaba.compileflow.durable.runtime.program.DurableProgram;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class InMemoryDurableProcessRuntimeCacheTest {
    @Test
    void evictsLeastRecentlyUsedDisposableRuntimeAtTheBound() {
        InMemoryDurableProcessRuntimeCache cache = new InMemoryDurableProcessRuntimeCache(2);
        DurableProcessRuntime first = runtime("cache.first");
        DurableProcessRuntime second = runtime("cache.second");
        DurableProcessRuntime third = runtime("cache.third");

        cache.cacheExact(first);
        cache.cacheExact(second);
        assertThat(cache.get(first.processId())).contains(first);
        cache.cacheExact(third);

        assertThat(cache.get(first.processId())).contains(first);
        assertThat(cache.get(second.processId())).isEmpty();
        assertThat(cache.get(third.processId())).contains(third);
        assertThat(cache.snapshot()).hasSize(2);
    }

    @Test
    void reusesResidentExactRuntimeAndRejectsConflictingDigest() {
        InMemoryDurableProcessRuntimeCache cache = new InMemoryDurableProcessRuntimeCache(2);
        DurableProcessRuntime first = runtime("cache.same");
        DurableProcessRuntime equivalent = runtime("cache.same");
        assertThat(equivalent).isNotSameAs(first);
        assertThat(cache.cacheExact(first)).isSameAs(first);
        assertThat(cache.cacheExact(equivalent)).isSameAs(first);

        DurableProcessRuntime conflict = new DurableProcessRuntime(first.processId(), first.processCode(),
                first.modelType(), "1".repeat(64), first.machinePlan(), first.program(), first.valueSerializer(),
                first.scriptPrograms(), first.valueMappings());
        assertThatThrownBy(() -> cache.cacheExact(conflict)).isInstanceOf(IllegalStateException.class);
        assertThat(cache.get(first.processId())).containsSame(first);
        assertThat(cache.size()).isEqualTo(1);
    }

    @Test
    void rejectsAnUnboundedOrUnreasonablyLargeCache() {
        assertThatThrownBy(() -> new InMemoryDurableProcessRuntimeCache(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new InMemoryDurableProcessRuntimeCache(10_001)).isInstanceOf(
                IllegalArgumentException.class);
    }

    private DurableProcessRuntime runtime(String code) {
        String xml = """
            <bpm code="%s">
              <start id="start" g="0,0,32,32"><transition to="end"/></start>
              <end id="end" g="80,0,32,32"/>
            </bpm>
            """
            .formatted(code);
        var model = TbbpmXmlParser.getInstance().parse(FlowSource.of(code, xml.getBytes(StandardCharsets.UTF_8)));
        var machinePlan = DurableCompilerTestSupport.lower(model);
        var program = new CompletingProgram();
        return new DurableProcessRuntime(UUID.nameUUIDFromBytes(code.getBytes(StandardCharsets.UTF_8)), code,
                ProcessModelType.TBBPM, "0".repeat(64), machinePlan, program, new DurableValueSerializer(machinePlan),
                Map.of(),
                DurableValueMappings.compile(machinePlan, Thread.currentThread().getContextClassLoader(),
                        JavaDiagnosticsConfig.defaults()));
    }

    private static final class CompletingProgram implements DurableProgram {
        @Override
        public MachineTurnResult advance(ContinuationSnapshot continuation, List<OccurrenceResult> availableResults,
                TurnBudget budget, DurableExecutionContext context) {
            return new MachineTurnResult(new FrontierStepResult.Completed(continuation.variables()), List.of());
        }
    }
}
