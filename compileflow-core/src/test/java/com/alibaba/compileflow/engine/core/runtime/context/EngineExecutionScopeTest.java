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
package com.alibaba.compileflow.engine.core.runtime.context;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.mockStatic;
import static com.alibaba.compileflow.engine.core.runtime.RuntimeTestFixtures.rejectingProcessCallInvoker;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessExecutorConfig;
import com.alibaba.compileflow.engine.core.concurrent.ProcessEngineExecutors;
import com.alibaba.compileflow.engine.core.observability.LogContext;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

class EngineExecutionScopeTest {
    private ProcessEngineExecutors executors;

    @AfterEach
    void clearThreadState() {
        EngineExecutionContextHolder.clear();
        LogContext.setContext(null);
        if (executors != null) {
            executors.close();
        }
    }

    @Test
    void restoresCallerMdcAndOuterEngineContextAfterNestedExecution() {
        EngineExecutionContext outer = context("outer", "outer-trace");
        EngineExecutionContext inner = context("inner", "inner-trace");
        EngineExecutionContextHolder.set(outer);
        LogContext.setContext(Map.of("traceId", "caller-trace", "processCode", "caller-process", "requestId",
                "request-1"));

        try (EngineExecutionScope scope = EngineExecutionScope.open(inner)) {
            assertThat(scope.context()).isSameAs(inner);
            assertThat(EngineExecutionContextHolder.current()).isSameAs(inner);
            assertThat(MDC.getCopyOfContextMap())
                .containsExactlyInAnyOrderEntriesOf(Map.of("traceId", "inner-trace", "processCode", "inner", "requestId",
                        "request-1"));
        }

        assertThat(EngineExecutionContextHolder.current()).isSameAs(outer);
        assertThat(MDC.getCopyOfContextMap())
            .containsExactlyInAnyOrderEntriesOf(Map.of("traceId", "caller-trace", "processCode", "caller-process",
                    "requestId", "request-1"));
    }

    @Test
    void leavesCallerMdcUntouchedWhenItsSnapshotCannotBeRead() {
        EngineExecutionContext inner = context("inner", "inner-trace");
        LogContext.setContext(Map.of("traceId", "caller-trace", "requestId", "request-1"));
        try (var mdc = mockStatic(MDC.class, CALLS_REAL_METHODS)) {
            mdc.when(MDC::getCopyOfContextMap).thenThrow(new IllegalStateException("capture failed"));
            try (EngineExecutionScope scope = EngineExecutionScope.open(inner)) {
                assertThat(scope.context()).isSameAs(inner);
                assertThat(LogContext.getTraceId()).isEqualTo("caller-trace");
            }
        }
        assertThat(EngineExecutionContextHolder.current()).isNull();
        assertThat(MDC.getCopyOfContextMap())
            .containsExactlyInAnyOrderEntriesOf(Map.of("traceId", "caller-trace", "requestId", "request-1"));
    }

    @Test
    void rejectsClosingOnAnotherThreadWithoutDestroyingOwnerState() throws InterruptedException {
        EngineExecutionContext context = context("owner", "trace");
        EngineExecutionScope scope = EngineExecutionScope.open(context);
        Throwable[] failure = new Throwable[1];
        Thread thread = new Thread(() -> {
            try {
                scope.close();
            } catch (Throwable thrown) {
                failure[0] = thrown;
            }
        });

        thread.start();
        thread.join();

        assertThatThrownBy(() -> {
            if (failure[0] != null) {
                throw failure[0];
            }
        }).isInstanceOf(IllegalStateException.class);
        assertThat(EngineExecutionContextHolder.current()).isSameAs(context);
        scope.close();
        assertThat(EngineExecutionContextHolder.current()).isNull();
    }

    @Test
    void removesMissingExecutionMetadataWithoutLeakingCallerValues() {
        EngineExecutionContext context = context("inner", null);
        LogContext.setTraceId("caller-trace");
        LogContext.setProcessCode("caller-process");

        try (EngineExecutionScope scope = EngineExecutionScope.open(context)) {
            assertThat(scope.context()).isSameAs(context);
            assertThat(LogContext.getTraceId()).isNull();
            assertThat(LogContext.getProcessCode()).isEqualTo("inner");
        }

        assertThat(LogContext.getTraceId()).isEqualTo("caller-trace");
        assertThat(LogContext.getProcessCode()).isEqualTo("caller-process");
    }

    @Test
    void rejectsOutOfOrderCloseWithoutCorruptingTheActiveScope() {
        EngineExecutionScope outer = EngineExecutionScope.open(context("outer", "outer-trace"));
        EngineExecutionScope inner = EngineExecutionScope.open(context("inner", "inner-trace"));

        assertThatThrownBy(outer::close).isInstanceOf(IllegalStateException.class).hasMessageContaining("LIFO");
        assertThat(EngineExecutionContextHolder.current()).isSameAs(inner.context());

        inner.close();
        outer.close();
        assertThat(EngineExecutionContextHolder.current()).isNull();
    }

    @Test
    void rejectsOutOfOrderScopesForTheSameContextAndPreservesMdc() {
        EngineExecutionContext context = context("same", "trace");
        LogContext.setContext(Map.of("requestId", "caller"));
        try (EngineExecutionScope outer = EngineExecutionScope.open(context)) {
            LogContext.setContext(Map.of("requestId", "outer"));
            try (EngineExecutionScope inner = EngineExecutionScope.open(context)) {
                assertThat(inner.context()).isSameAs(context);
                assertThatThrownBy(outer::close).isInstanceOf(IllegalStateException.class).hasMessageContaining("LIFO");
                assertThat(EngineExecutionContextHolder.current()).isSameAs(context);
                assertThat(MDC.getCopyOfContextMap()).containsEntry("requestId", "outer");
            }
            assertThat(EngineExecutionContextHolder.current()).isSameAs(context);
            assertThat(MDC.getCopyOfContextMap()).containsExactlyEntriesOf(Map.of("requestId", "outer"));
        }
        assertThat(EngineExecutionContextHolder.current()).isNull();
        assertThat(MDC.getCopyOfContextMap()).containsExactlyEntriesOf(Map.of("requestId", "caller"));
    }

    @Test
    void rejectsOutOfOrderScriptScopesWithTheSameImmutableCatalog() {
        EngineExecutionContext context = context("scripts", "trace");
        try (EngineExecutionContext.ScriptProgramsScope outer = context.openScriptPrograms(Map.of())) {
            try (EngineExecutionContext.ScriptProgramsScope inner = context.openScriptPrograms(Map.of())) {
                assertThat(inner).isNotSameAs(outer);
                assertThatThrownBy(outer::close).isInstanceOf(IllegalStateException.class).hasMessageContaining(
                        "invocation order");
            }
        }
    }

    private EngineExecutionContext context(String processCode, String traceId) {
        if (executors == null) {
            executors = ProcessEngineExecutors.create("execution-scope-test",
                    ProcessExecutorConfig.builder().runtimeLoadMaxConcurrency(1).actionTimeoutMaxConcurrency(1).build());
        }
        return EngineExecutionContext
            .builder()
            .namespace("default")
            .processCode(processCode)
            .modelType(ProcessModelType.TBBPM)
            .traceId(traceId)
            .processCallInvoker(rejectingProcessCallInvoker())
            .executors(executors)
            .componentResolver(ProcessComponentResolver.disabled())
            .scriptExecutors(ScriptExecutorRegistry.from(List.of()))
            .build();
    }
}
