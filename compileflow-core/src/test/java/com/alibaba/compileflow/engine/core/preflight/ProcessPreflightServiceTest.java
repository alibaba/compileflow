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
package com.alibaba.compileflow.engine.core.preflight;

import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallGraphResolver;
import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallGraphPreparer;
import com.alibaba.compileflow.engine.ProcessModelType;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeEntry;
import com.alibaba.compileflow.engine.core.runtime.NoOpProcessRuntime;
import com.alibaba.compileflow.engine.core.controlflow.StructuredControlFlowAnalyzer;
import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompiler.ProcessSemanticCompilation;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeRequest;
import com.alibaba.compileflow.engine.core.source.ProcessDefinitionSnapshot;
import com.alibaba.compileflow.engine.core.runtime.loading.ProcessRuntimeLoader;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ProcessPreflightServiceTest {
    private static final ProcessCallGraphResolver CALLS =
            new ProcessCallGraphResolver(new ProcessCallGraphPreparer.Limits(8, 64), version -> null);
    private ExecutorService coordinator;

    private static ProcessSemanticCompilation compilation() {
        ProcessSemanticPlan plan = NoOpProcessRuntime.INSTANCE.getSemanticPlan();
        return new ProcessSemanticCompilation(plan, new StructuredControlFlowAnalyzer().analyze(plan));
    }

    @BeforeEach
    void setUp() {
        coordinator = Executors.newSingleThreadExecutor();
    }

    @AfterEach
    void tearDown() {
        coordinator.shutdownNow();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void scopesSourceLintAndRuntimeCheckToRequestedClassLoader(boolean lintFails) throws Exception {
        ClassLoader requested = new ClassLoader(getClass().getClassLoader()) {
        };
        ClassLoader original =
                coordinator
            .submit(() -> Thread.currentThread().getContextClassLoader())
            .get(1, TimeUnit.SECONDS);
        ProcessSemanticCompilation prepared = compilation();
        NoOpProcessRuntimeLoader loader = new NoOpProcessRuntimeLoader() {
            @Override
            public ProcessDefinitionSnapshot resolveDefinition(ProcessRuntimeRequest request, ClassLoader classLoader) {
                assertThat(Thread.currentThread().getContextClassLoader()).isSameAs(requested);
                assertThat(classLoader).isSameAs(requested);
                return super.resolveDefinition(request, classLoader);
            }

            @Override
            public ProcessRuntimeEntry prepareForPreflight(ProcessDefinitionSnapshot definition, ClassLoader classLoader,
                    ProcessSemanticCompilation preparedCompilation) {
                assertThat(Thread.currentThread().getContextClassLoader()).isSameAs(requested);
                assertThat(classLoader).isSameAs(requested);
                assertThat(preparedCompilation).isSameAs(lintFails ? null : prepared);
                return super.prepareForPreflight(definition, classLoader, preparedCompilation);
            }
        };
        ProcessPreflightService service = new ProcessPreflightService(loader, source -> {
            assertThat(Thread.currentThread().getContextClassLoader()).isSameAs(requested);
            if (lintFails) {
                throw new IllegalArgumentException("lint failed");
            }
            return prepared;
        }, coordinator, CALLS);
        ProcessPreflightReport report = service.preflight(requested,
                ProcessDefinition.inline(ProcessModelType.TBBPM, "order.checkout", "<flow/>"),
                ProcessPreflightOptions.builder().lintEnabled(true).runtimeCheckEnabled(true).build());
        assertThat(report.getItems())
            .extracting(ProcessPreflightReport.Item::getStatus)
            .containsExactly(lintFails ? ProcessPreflightReport.ItemStatus.FAIL : ProcessPreflightReport.ItemStatus.PASS,
                    ProcessPreflightReport.ItemStatus.PASS);
        assertThat(loader.runtimeCheckCalled()).isTrue();
        assertThat(coordinator
            .submit(() -> Thread.currentThread().getContextClassLoader())
            .get(1, TimeUnit.SECONDS))
            .isSameAs(original);
    }

    @Test
    void fatalErrorsFromAStageAreNotConvertedIntoReports() throws Exception {
        ClassLoader requested = new ClassLoader(getClass().getClassLoader()) {
        };
        ClassLoader original =
                coordinator
            .submit(() -> Thread.currentThread().getContextClassLoader())
            .get(1, TimeUnit.SECONDS);
        AssertionError fatal = new AssertionError("fatal linter failure");
        ProcessPreflightService service =
                new ProcessPreflightService(new NoOpProcessRuntimeLoader(), source -> {
            throw fatal;
        }, coordinator, CALLS);

        assertThatThrownBy(() -> service.preflight(requested,
                ProcessDefinition.inline(ProcessModelType.TBBPM, "order.checkout", "<flow/>"),
                ProcessPreflightOptions.fast()))
            .isSameAs(fatal);
        assertThat(coordinator
            .submit(() -> Thread.currentThread().getContextClassLoader())
            .get(1, TimeUnit.SECONDS))
            .isSameAs(original);
    }

    @Test
    void unexpectedFailureMessageDoesNotEnterTheReport() {
        ProcessPreflightService service =
                new ProcessPreflightService(new NoOpProcessRuntimeLoader(), source -> {
            throw new IllegalStateException("credential=do-not-expose");
        }, coordinator, CALLS);

        ProcessPreflightReport report = service.preflight(getClass().getClassLoader(),
                ProcessDefinition.inline(ProcessModelType.TBBPM, "order.checkout", "<flow/>"),
                ProcessPreflightOptions.fast());

        assertThat(report.getCode()).isEqualTo("order.checkout");
        assertThat(report.getItems())
            .singleElement()
            .extracting(ProcessPreflightReport.Item::getMessage)
            .isEqualTo("preflight failed unexpectedly");
    }

    @Test
    void structuredCompileFlowDiagnosticIsPreserved() {
        ProcessPreflightService service =
                new ProcessPreflightService(new NoOpProcessRuntimeLoader(), source -> {
            throw new CompileFlowException(ErrorCode.CF_VALIDATION_005, "Start node is missing");
        }, coordinator, CALLS);

        ProcessPreflightReport report = service.preflight(getClass().getClassLoader(),
                ProcessDefinition.inline(ProcessModelType.TBBPM, "order.checkout", "<flow/>"),
                ProcessPreflightOptions.fast());

        assertThat(report.getItems())
            .singleElement()
            .extracting(ProcessPreflightReport.Item::getMessage)
            .isEqualTo("Start node is missing");
    }

    @Test
    void timeoutInterruptsTheActiveStageAndDoesNotContinueToRuntimeCheck() throws Exception {
        NoOpProcessRuntimeLoader runtimeLoader = new NoOpProcessRuntimeLoader();
        CountDownLatch lintStarted = new CountDownLatch(1);
        CountDownLatch lintInterrupted = new CountDownLatch(1);
        ProcessPreflightService service = new ProcessPreflightService(runtimeLoader, source -> {
            lintStarted.countDown();
            try {
                new CountDownLatch(1).await();
            } catch (InterruptedException interrupted) {
                lintInterrupted.countDown();
                throw new IllegalStateException("lint interrupted", interrupted);
            }
            return compilation();
        }, coordinator, CALLS);
        ProcessPreflightOptions options = ProcessPreflightOptions
            .builder()
            .lintEnabled(true)
            .runtimeCheckEnabled(true)
            .timeout(Duration.ofMillis(100))
            .build();

        ProcessPreflightReport report = service.preflight(getClass().getClassLoader(),
                ProcessDefinition.inline(ProcessModelType.TBBPM, "order.checkout", "<flow/>"), options);

        assertThat(lintStarted.getCount()).isZero();
        assertThat(report.getItems())
            .singleElement()
            .extracting(ProcessPreflightReport.Item::getStatus)
            .isEqualTo(ProcessPreflightReport.ItemStatus.TIMEOUT);
        assertThat(lintInterrupted.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(runtimeLoader.runtimeCheckCalled()).isFalse();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void runtimeTimeoutPreservesCompletedLintDiagnostics(boolean lintFails) throws Exception {
        ProcessSemanticCompilation prepared = compilation();
        CountDownLatch runtimeInterrupted = new CountDownLatch(1);
        NoOpProcessRuntimeLoader loader = new NoOpProcessRuntimeLoader() {
            @Override
            public ProcessRuntimeEntry prepareForPreflight(ProcessDefinitionSnapshot definition, ClassLoader classLoader,
                    ProcessSemanticCompilation preparedCompilation) {
                try {
                    new CountDownLatch(1).await();
                } catch (InterruptedException interrupted) {
                    runtimeInterrupted.countDown();
                    throw new IllegalStateException("runtime check interrupted", interrupted);
                }
                throw new AssertionError("runtime check unexpectedly resumed");
            }
        };
        ProcessPreflightService service = new ProcessPreflightService(loader, source -> {
            if (lintFails) {
                throw new CompileFlowException(ErrorCode.CF_VALIDATION_005, "Start node is missing");
            }
            return prepared;
        }, coordinator, CALLS);

        ProcessPreflightReport report = service.preflight(getClass().getClassLoader(),
                ProcessDefinition.inline(ProcessModelType.TBBPM, "order.checkout", "<flow/>"),
                ProcessPreflightOptions
                    .builder()
                    .lintEnabled(true)
                    .runtimeCheckEnabled(true)
                    .timeout(Duration.ofMillis(500))
                    .build());

        assertThat(report.getItems())
            .extracting(ProcessPreflightReport.Item::getType)
            .containsExactly(ProcessPreflightReport.ItemType.LINT, ProcessPreflightReport.ItemType.RUNTIME_CHECK);
        assertThat(report.getItems())
            .extracting(ProcessPreflightReport.Item::getStatus)
            .containsExactly(lintFails ? ProcessPreflightReport.ItemStatus.FAIL : ProcessPreflightReport.ItemStatus.PASS,
                    ProcessPreflightReport.ItemStatus.TIMEOUT);
        assertThat(report.getItems().get(0).getMessage()).isEqualTo(lintFails ? "Start node is missing" : "lint ok");
        assertThat(report.getItems().get(1).getDurationMs()).isBetween(0L, report.getTotalDurationMs());
        assertThat(runtimeInterrupted.await(5, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void rejectedCoordinatorWorkUsesTheStableExecutorOverloadCode() {
        coordinator.shutdown();
        ProcessPreflightService service =
                new ProcessPreflightService(new NoOpProcessRuntimeLoader(), source -> compilation(), coordinator, CALLS);

        assertThatThrownBy(() -> service.preflight(getClass().getClassLoader(),
                ProcessDefinition.inline(ProcessModelType.TBBPM, "order.checkout", "<flow/>"),
                ProcessPreflightOptions.fast()))
            .isInstanceOfSatisfying(CompileFlowException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(ErrorCode.CF_EXEC_005));
    }

    private static class NoOpProcessRuntimeLoader implements ProcessRuntimeLoader {
        private final AtomicBoolean runtimeCheckCalled = new AtomicBoolean();

        @Override
        public ProcessRuntimeEntry loadExactSync(ProcessRuntimeRequest request, ClassLoader classLoader) {
            return null;
        }

        @Override
        public ProcessDefinitionSnapshot resolveDefinition(ProcessRuntimeRequest request, ClassLoader classLoader) {
            return ProcessDefinitionSnapshot.of(ProcessModelType.TBBPM, request.getNamespace(), request.getCode(),
                    request.getVersion(), "<flow/>".getBytes(StandardCharsets.UTF_8), "test");
        }

        @Override
        public ProcessRuntimeEntry prepareForPreflight(ProcessDefinitionSnapshot definition, ClassLoader classLoader,
                ProcessSemanticCompilation preparedCompilation) {
            runtimeCheckCalled.set(true);
            return null;
        }

        boolean runtimeCheckCalled() {
            return runtimeCheckCalled.get();
        }

        @Override
        public void loadBatch(String ownerId, ClassLoader classLoader, ProcessRuntimeRequest... requests) {}

        @Override
        public void loadExactBatch(ClassLoader classLoader, ProcessRuntimeRequest... requests) {}

        @Override
        public void close() {}
    }
}
