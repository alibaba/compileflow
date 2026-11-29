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
package com.alibaba.compileflow.engine.core.runtime.action;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.core.java.compiler.GeneratedClassCompiler;
import com.alibaba.compileflow.engine.core.java.compiler.JdkJavaCompiler;
import com.alibaba.compileflow.engine.core.model.action.EffectiveInvocationPolicy;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionInvocation;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionPlan;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.spi.script.ScriptExecutor;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

public class ProcessActionInvokerGuardTest {
    private static final AtomicInteger CONSTRUCTIONS = new AtomicInteger();

    @Test
    void guardRunsAfterRebindingAndBeforeBusinessConstructionWithoutChangingBaseInvoker() throws Exception {
        CONSTRUCTIONS.set(0);
        AtomicInteger compilations = new AtomicInteger();
        AtomicInteger checks = new AtomicInteger();
        var jdk = new JdkJavaCompiler();
        var compiler = new GeneratedClassCompiler(JavaDiagnosticsConfig.defaults(), (source, options) -> {
            compilations.incrementAndGet();
            return jdk.compile(source, options);
        });
        ProcessActionInvoker base = new ProcessActionInvoker(ProcessComponentResolver.disabled(),
                ScriptExecutorRegistry.from(List.of()), getClass().getClassLoader(), Map.of(), compiler);
        ActionPlan plan = action(new ActionInvocation.ClassMethod(Target.class.getName(), "value"));
        RuntimeException rejected = new IllegalStateException("lease lost");
        ProcessActionInvoker guarded = base
            .withInvocationGuard(() -> {
                checks.incrementAndGet();
                assertThat(compilations).hasValue(2);
                assertThat(CONSTRUCTIONS).hasValue(0);
                throw rejected;
            })
            .withScriptPrograms(Map.of());

        assertThat(guarded.isStructurallyReady(plan)).isTrue();
        assertThat(checks).hasValue(0);
        base.clearJavaBindings();
        assertThatThrownBy(() -> guarded.invokeRaw(plan, Map.of(), null)).isSameAs(rejected);
        assertThat(checks).hasValue(1);
        assertThat(CONSTRUCTIONS).hasValue(0);
        assertThat(base.invokeRaw(plan, Map.of(), null)).isEqualTo("ok");
        assertThat(compilations).hasValue(2);
        assertThat(CONSTRUCTIONS).hasValue(1);
        assertThat(checks).hasValue(1);
    }

    @Test
    void componentResolutionRemainsInsideTheAdmittedInvocation() throws Exception {
        CountDownLatch resolving = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger checks = new AtomicInteger();
        Target target = new Target();
        ProcessComponentResolver components = new ProcessComponentResolver() {
            @Override
            public <T> T resolve(String name, Class<T> type) {
                resolving.countDown();
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("resolution was not released");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
                return type.cast(target);
            }
        };
        ProcessActionInvoker guarded = new ProcessActionInvoker(components, ScriptExecutorRegistry.from(List.of()),
                getClass().getClassLoader())
            .withInvocationGuard(checks::incrementAndGet);
        ActionPlan plan = action(new ActionInvocation.Bean("target", Target.class.getName(), "value"));
        FutureTask<Object> invocation = new FutureTask<>(() -> guarded.invokeRaw(plan, Map.of(), null));
        Thread worker = new Thread(invocation, "component-admission-probe");
        worker.setDaemon(true);
        worker.start();
        try {
            assertThat(resolving.await(10, TimeUnit.SECONDS)).isTrue();
            assertThat(checks).hasValue(1);
            assertThat(target.invocations).hasValue(0);
            release.countDown();
            assertThat(invocation.get(10, TimeUnit.SECONDS)).isEqualTo("ok");
            assertThat(checks).hasValue(1);
            assertThat(target.invocations).hasValue(1);
        } finally {
            release.countDown();
            worker.interrupt();
            worker.join(10_000);
            assertThat(worker.isAlive()).isFalse();
        }
    }

    @Test
    void componentResolutionFailureConsumesInvocationAdmission() {
        AtomicInteger checks = new AtomicInteger();
        RuntimeException unavailable = new IllegalStateException("component unavailable");
        ProcessComponentResolver components = new ProcessComponentResolver() {
            @Override
            public <T> T resolve(String name, Class<T> type) {
                throw unavailable;
            }
        };
        ProcessActionInvoker guarded = new ProcessActionInvoker(components, ScriptExecutorRegistry.from(List.of()),
                getClass().getClassLoader())
            .withInvocationGuard(checks::incrementAndGet);
        ActionPlan plan = action(new ActionInvocation.Bean("target", Target.class.getName(), "value"));
        assertThatThrownBy(() -> guarded.invokeRaw(plan, Map.of(), null)).isSameAs(unavailable);
        assertThat(checks).hasValue(1);
    }

    @Test
    void componentInvocationConsumesAdmissionExactlyOnceBeforeResolution() throws Exception {
        AtomicInteger resolutions = new AtomicInteger();
        AtomicInteger checks = new AtomicInteger();
        Target target = new Target();
        ProcessComponentResolver components = new ProcessComponentResolver() {
            @Override
            public <T> T resolve(String name, Class<T> type) {
                resolutions.incrementAndGet();
                return type.cast(target);
            }
        };
        ProcessActionInvoker guarded = new ProcessActionInvoker(components, ScriptExecutorRegistry.from(List.of()),
                getClass().getClassLoader())
            .withInvocationGuard(() -> {
                assertThat(resolutions).hasValue(0);
                checks.incrementAndGet();
            });
        ActionPlan plan = action(new ActionInvocation.Bean("target", Target.class.getName(), "value"));
        assertThat(guarded.isStructurallyReady(plan)).isTrue();
        assertThat(checks).hasValue(0);
        assertThat(resolutions).hasValue(0);
        assertThat(guarded.invokeRaw(plan, Map.of(), null)).isEqualTo("ok");
        assertThat(checks).hasValue(1);
        assertThat(resolutions).hasValue(1);
        assertThat(target.invocations).hasValue(1);
    }

    @Test
    void rejectedInvocationGuardPreventsComponentResolution() {
        AtomicInteger resolutions = new AtomicInteger();
        ProcessComponentResolver components = new ProcessComponentResolver() {
            @Override
            public <T> T resolve(String name, Class<T> type) {
                resolutions.incrementAndGet();
                return type.cast(new Target());
            }
        };
        RuntimeException rejected = new IllegalStateException("lease lost");
        ProcessActionInvoker guarded = new ProcessActionInvoker(components, ScriptExecutorRegistry.from(List.of()),
                getClass().getClassLoader())
            .withInvocationGuard(() -> {
                throw rejected;
            });
        ActionPlan plan = action(new ActionInvocation.Bean("target", Target.class.getName(), "value"));

        assertThatThrownBy(() -> guarded.invokeRaw(plan, Map.of(), null)).isSameAs(rejected);
        assertThat(resolutions).hasValue(0);
    }

    @Test
    void componentResolutionThatEntersApplicationCodeConsumesInvocationAdmission() {
        AtomicInteger checks = new AtomicInteger();
        AtomicInteger applicationEntries = new AtomicInteger();
        RuntimeException failed = new IllegalStateException("component construction failed after an effect");
        ProcessComponentResolver components = new ProcessComponentResolver() {
            @Override
            public <T> T resolve(String name, Class<T> type) {
                applicationEntries.incrementAndGet();
                throw failed;
            }
        };
        ProcessActionInvoker guarded = new ProcessActionInvoker(components, ScriptExecutorRegistry.from(List.of()),
                getClass().getClassLoader())
            .withInvocationGuard(checks::incrementAndGet);
        ActionPlan plan = action(new ActionInvocation.Bean("target", Target.class.getName(), "value"));

        assertThatThrownBy(() -> guarded.invokeRaw(plan, Map.of(), null)).isSameAs(failed);
        assertThat(applicationEntries).hasValue(1);
        assertThat(checks).hasValue(1);
    }

    @Test
    void guardRunsBeforeScriptEvaluationAndSurvivesCatalogBinding() {
        AtomicInteger evaluations = new AtomicInteger();
        AtomicInteger conversions = new AtomicInteger();
        Object input = new Object() {
            @Override
            public String toString() {
                conversions.incrementAndGet();
                return "value";
            }
        };
        ScriptExecutor executor = new ScriptExecutor() {
            @Override
            public String language() {
                return "guard-test";
            }

            @Override
            public void validate(ScriptProgramSpec spec) {
                /* Test provider has no preparation. */
            }

            @Override
            public ScriptProgram compile(ScriptProgramSpec spec) {
                return this::language;
            }

            @Override
            public Object evaluate(ScriptProgram script, Map<String, ?> context) {
                evaluations.incrementAndGet();
                return "ok";
            }
        };
        ActionPlan plan = new ActionPlan(null, new ActionInvocation.Script(executor.language(), "value"),
                List.of(ActionPlan.Input.expression("value", "value", String.class.getName())),
                new ActionPlan.Output("result", String.class.getName(), String.class.getName()),
                EffectiveInvocationPolicy.defaults(), null);
        RuntimeException rejected = new IllegalStateException("lease lost");
        ProcessActionInvoker guarded = new ProcessActionInvoker(ProcessComponentResolver.disabled(),
                ScriptExecutorRegistry.from(List.of(executor)), getClass().getClassLoader())
            .withInvocationGuard(() -> {
                throw rejected;
            })
            .withScriptPrograms(Map.of(plan.scriptProgramSpec(), executor.compile(plan.scriptProgramSpec())));
        assertThat(guarded.isStructurallyReady(plan)).isTrue();
        assertThatThrownBy(() -> guarded.invokeRaw(plan, Map.of("value", input), null)).isSameAs(rejected);
        assertThat(conversions).hasValue(0);
        assertThat(evaluations).hasValue(0);
    }

    private static ActionPlan action(ActionInvocation invocation) {
        return new ActionPlan(null, invocation, List.of(),
                new ActionPlan.Output("result", "java.lang.String", "java.lang.String"),
                EffectiveInvocationPolicy.defaults(), null);
    }

    public static final class Target {
        private final AtomicInteger invocations = new AtomicInteger();

        public Target() {
            CONSTRUCTIONS.incrementAndGet();
        }

        public String value() {
            invocations.incrementAndGet();
            return "ok";
        }
    }
}
