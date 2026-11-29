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
import com.alibaba.compileflow.engine.core.semantic.plan.ReconcilePlan;
import com.alibaba.compileflow.engine.core.type.DataTypeException;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

public class ProcessActionInvokerTest {
    private static final AtomicInteger STATIC_INITIALIZATIONS = new AtomicInteger();
    private final ProcessActionInvoker invoker = new ProcessActionInvoker(ProcessComponentResolver.disabled(),
            ScriptExecutorRegistry.from(List.of()), getClass().getClassLoader());

    @Test
    void reconcileReadsPersistedSourceFieldInsteadOfInvocationTarget() throws Exception {
        ReconcilePlan plan = new ReconcilePlan(new ActionInvocation.ClassMethod(ReconcileTarget.class.getName(),
                        "lookup"), List.of(ReconcilePlan.Input.requestField("request_id", "id", String.class.getName())));

        assertThat(invoker.invokeRaw(plan, Map.of("request_id", "order-42"), "effect-1")).isEqualTo("found:order-42");
    }

    @Test
    void reconcileRejectsMissingPersistedSourceField() {
        ReconcilePlan plan = new ReconcilePlan(new ActionInvocation.ClassMethod(ReconcileTarget.class.getName(),
                        "lookup"), List.of(ReconcilePlan.Input.requestField("request_id", "id", String.class.getName())));

        assertThatThrownBy(() -> invoker.invokeRaw(plan, Map.of("id", "wrong-field"), "effect-1"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Persisted Effect input is missing: request_id");
    }

    @Test
    void deterministicReconcileInputFailuresDoNotConsumeAnInvocationPermit() throws Exception {
        AtomicInteger permits = new AtomicInteger();
        ProcessActionInvoker guarded = invoker.withInvocationGuard(permits::incrementAndGet);
        ReconcilePlan plan = new ReconcilePlan(new ActionInvocation.ClassMethod(ReconcileTarget.class.getName(),
                        "lookupNumber"), List.of(ReconcilePlan.Input.requestField("requested", "id", "int")));

        assertThatThrownBy(() -> guarded.invokeRaw(plan, Map.of(), "effect-1")).hasMessageContaining("missing");
        assertThatThrownBy(() -> guarded.invokeRaw(plan, Map.of("requested", "not a number"), "effect-1"))
            .isInstanceOf(ProcessActionInvoker.InvalidInvocationInputException.class);
        assertThatThrownBy(() -> guarded.invokeRaw(plan, Collections.singletonMap("requested", null), "effect-1"))
            .hasMessageContaining("primitive");
        assertThat(permits).hasValue(0);
        assertThat(guarded.invokeRaw(plan, Map.of("requested", "17"), "effect-1")).isEqualTo(17);
        assertThat(permits).hasValue(1);
    }

    @Test
    void rejectedInvocationGuardPreventsActionAndReconcileArgumentConversion() {
        AtomicInteger conversions = new AtomicInteger();
        Object input = new Object() {
            @Override
            public String toString() {
                conversions.incrementAndGet();
                return "order-42";
            }
        };
        RuntimeException rejected = new IllegalStateException("lease lost");
        ProcessActionInvoker guarded = invoker.withInvocationGuard(() -> {
            throw rejected;
        });
        ReconcilePlan reconcile = new ReconcilePlan(new ActionInvocation.ClassMethod(ReconcileTarget.class.getName(),
                        "lookup"), List.of(ReconcilePlan.Input.requestField("request_id", "id", String.class.getName())));

        assertThatThrownBy(() -> guarded.invokeRaw(oneInput("choice", String.class.getName()), Map.of("value", input),
                null))
            .isSameAs(rejected);
        assertThatThrownBy(() -> guarded.invokeRaw(reconcile, Map.of("request_id", input), "effect-1")).isSameAs(
                rejected);
        assertThat(conversions).hasValue(0);
    }

    @Test
    void argumentConversionStartsAfterAdmissionEvenWhenConversionFails() throws Exception {
        List<String> events = new ArrayList<>();
        ProcessActionInvoker guarded = invoker.withInvocationGuard(() -> events.add("admitted"));
        Object input = new Object() {
            @Override
            public String toString() {
                events.add("converted");
                return "order-42";
            }
        };
        ReconcilePlan reconcile = new ReconcilePlan(new ActionInvocation.ClassMethod(ReconcileTarget.class.getName(),
                        "lookup"), List.of(ReconcilePlan.Input.requestField("request_id", "id", String.class.getName())));

        assertThat(guarded.invokeRaw(oneInput("choice", String.class.getName()), Map.of("value", input), null))
            .isEqualTo("order-42");
        assertThat(events).containsExactly("admitted", "converted");
        events.clear();
        assertThat(guarded.invokeRaw(reconcile, Map.of("request_id", input), "effect-1")).isEqualTo("found:order-42");
        assertThat(events).containsExactly("admitted", "converted");

        events.clear();
        RuntimeException failed = new IllegalStateException("conversion entered application code");
        Object failingInput = new Object() {
            @Override
            public String toString() {
                events.add("converted");
                throw failed;
            }
        };
        assertThatThrownBy(() -> guarded.invokeRaw(oneInput("choice", String.class.getName()),
                Map.of("value", failingInput), null))
            .isInstanceOf(DataTypeException.ConversionException.class);
        assertThat(events).containsExactly("admitted", "converted");
    }

    @Test
    void structuralReadinessValidatesDeclaredActionResultType() {
        ActionInvocation invocation = new ActionInvocation.ClassMethod(ActionTarget.class.getName(), "text");

        assertThat(invoker.isStructurallyReady(action(invocation, String.class.getName()))).isTrue();
        assertThat(invoker.isStructurallyReady(action(invocation, Object.class.getName()))).isTrue();
        assertThat(invoker.isStructurallyReady(action(invocation, Integer.class.getName()))).isFalse();
    }

    @Test
    void adapterUnboxingFailureRetainsKnownBusinessReturn() {
        ReturnedValueTarget.CALLS.set(0);
        ActionPlan plan =
                action(new ActionInvocation.ClassMethod(ReturnedValueTarget.class.getName(), "nullable"), "int");
        assertThat(invoker.isStructurallyReady(plan)).isTrue();
        assertThat(ReturnedValueTarget.CALLS).hasValue(0);
        AtomicInteger returned = new AtomicInteger();
        var observed = invoker.withInvocationBoundary(observeReturn(returned));
        assertThatThrownBy(() -> observed.invokeRaw(plan, Map.of(), null)).isInstanceOf(NullPointerException.class);
        assertThat(returned).hasValue(1);
        assertThat(ReturnedValueTarget.CALLS).hasValue(1);
    }

    @Test
    void adapterGenericCastFailureRetainsKnownBusinessReturn() {
        ReturnedValueTarget.CALLS.set(0);
        ActionPlan plan = action(new ActionInvocation.ClassMethod(ReturnedValueTarget.class.getName(), "generic"),
                "java.lang.Integer");
        assertThat(invoker.isStructurallyReady(plan)).isTrue();
        AtomicInteger returned = new AtomicInteger();
        var observed = invoker.withInvocationBoundary(observeReturn(returned));
        assertThatThrownBy(() -> observed.invokeRaw(plan, Map.of(), null)).isInstanceOf(ClassCastException.class);
        assertThat(returned).hasValue(1);
        assertThat(ReturnedValueTarget.CALLS).hasValue(1);
    }

    @Test
    void declaredTargetPreservesGenericVarargsRuntimeArrayType() throws Exception {
        for (String method : List.of("array", "componentName")) {
            String resultType = method.equals("array") ? "java.lang.String[]" : "java.lang.String";
            ActionPlan plan = new ActionPlan(null,
                    new ActionInvocation.ClassMethod(ReturnedValueTarget.class.getName(), method),
                    List.of(ActionPlan.Input.expression("items", "values", "java.lang.String[]")),
                    new ActionPlan.Output("result", resultType, resultType), EffectiveInvocationPolicy.defaults(), null);
            String[] items = {"one", "two"};
            Object result = invoker.invokeRaw(plan, Map.of("values", items), null);
            assertThat(result).isEqualTo(method.equals("array") ? items : "java.lang.String");
        }
    }

    @Test
    void declaredPrimitiveResultPreservesJavaWideningAndUnboxing() throws Exception {
        for (String method : List.of("character", "boxedByte")) {
            ActionPlan plan =
                    action(new ActionInvocation.ClassMethod(ReturnedValueTarget.class.getName(), method), "int");
            assertThat(invoker.isStructurallyReady(plan)).as(method).isTrue();
            assertThat(invoker.invokeRaw(plan, Map.of(), null)).as(method).isEqualTo(
                    method.equals("character") ? 65 : 7);
        }
        ReturnedValueTarget.CALLS.set(0);
        ActionPlan nullable =
                action(new ActionInvocation.ClassMethod(ReturnedValueTarget.class.getName(), "nullableByte"), "int");
        assertThat(invoker.isStructurallyReady(nullable)).isTrue();
        assertThatThrownBy(() -> invoker.invokeRaw(nullable, Map.of(), null)).isInstanceOf(NullPointerException.class);
        assertThat(ReturnedValueTarget.CALLS).hasValue(1);
    }

    @Test
    void businessNullPointerExceptionRemainsAnAdapterFailure() {
        ReturnedValueTarget.CALLS.set(0);
        ActionPlan plan = action(new ActionInvocation.ClassMethod(ReturnedValueTarget.class.getName(), "businessFailure"),
                "java.lang.Integer");
        AtomicInteger returned = new AtomicInteger();
        assertThatThrownBy(() -> invoker
            .withInvocationBoundary(observeReturn(returned))
            .invokeRaw(plan, Map.of(), null))
            .isSameAs(ReturnedValueTarget.BUSINESS_FAILURE);
        assertThat(returned).hasValue(0);
        assertThat(ReturnedValueTarget.CALLS).hasValue(1);
    }

    private static InvocationBoundary observeReturn(AtomicInteger returned) {
        return new InvocationBoundary() {
            @Override
            public void beginInvocation() {}

            @Override
            public void invocationReturned() {
                returned.incrementAndGet();
            }
        };
    }

    @Test
    void structuralReadinessIgnoresReturnTypeWithoutOutputMapping() {
        ActionPlan action = new ActionPlan(null, new ActionInvocation.ClassMethod(ActionTarget.class.getName(), "text"),
                List.of(), null, EffectiveInvocationPolicy.defaults(), null);

        assertThat(invoker.isStructurallyReady(action)).isTrue();
    }

    @Test
    void javacChoosesConversionsAndMostSpecificOverloads() throws Exception {
        for (String method : List.of("wider", "choice", "inherited")) {
            ActionPlan plan = oneInput(method, "java.lang.String");
            assertThat(invoker.isStructurallyReady(plan)).as(method).isTrue();
            assertThat(invoker.invokeRaw(plan, Map.of("value", "text"), null)).as(method).isEqualTo("text");
        }
        assertThat(invoker.invokeRaw(oneInput("number", "java.lang.Integer"), Map.of("value", 42), null)).isEqualTo(
                "42");
        assertThat(invoker.invokeRaw(oneInput("boxed", "int"), Map.of("value", 42), null)).isEqualTo("boxed:42");
        assertThat(invoker.invokeRaw(oneInput("choice", "java.lang.String"), Collections.singletonMap("value", null),
                null))
            .isEqualTo("null");
    }

    @Test
    void preparationDoesNotConstructBusinessTargets() throws Exception {
        ConversionTarget.CONSTRUCTIONS.set(0);
        ActionPlan plan = oneInput("choice", "java.lang.String");
        assertThat(invoker.isStructurallyReady(plan)).isTrue();
        assertThat(ConversionTarget.CONSTRUCTIONS).hasValue(0);
        assertThat(invoker.invokeRaw(plan, Map.of("value", "text"), null)).isEqualTo("text");
        assertThat(ConversionTarget.CONSTRUCTIONS).hasValue(1);
    }

    @Test
    void preparationDoesNotInitializeBusinessClasses() throws Exception {
        ActionPlan plan =
                action(new ActionInvocation.ClassMethod(InitializationTarget.class.getName(), "text"),
                        "java.lang.String");
        assertThat(STATIC_INITIALIZATIONS).hasValue(0);
        assertThat(invoker.isStructurallyReady(plan)).isTrue();
        assertThat(STATIC_INITIALIZATIONS).hasValue(0);
        assertThat(invoker.invokeRaw(plan, Map.of(), null)).isEqualTo("initialized");
        assertThat(STATIC_INITIALIZATIONS).hasValue(1);
    }

    @Test
    void rebindingScriptCatalogRetainsDeploymentJavaCompilationCache() throws Exception {
        AtomicInteger compilations = new AtomicInteger();
        var jdk = new JdkJavaCompiler();
        var compiler = new GeneratedClassCompiler(JavaDiagnosticsConfig.defaults(), (source, options) -> {
            compilations.incrementAndGet();
            return jdk.compile(source, options);
        });
        ProcessActionInvoker deployment = new ProcessActionInvoker(ProcessComponentResolver.disabled(),
                ScriptExecutorRegistry.from(List.of()), getClass().getClassLoader(), Map.of(), compiler);
        ActionPlan plan = oneInput("choice", "java.lang.String");
        for (int claim = 0; claim < 3; claim++) {
            ProcessActionInvoker bound = deployment.withScriptPrograms(Map.of());
            assertThat(bound.isStructurallyReady(plan)).isTrue();
            assertThat(bound.invokeRaw(plan, Map.of("value", "claim-" + claim), null)).isEqualTo("claim-" + claim);
        }
        assertThat(compilations).hasValue(1);
    }

    @Test
    void cachedAdaptersDistinguishInputNamesWithIdenticalTypes() throws Exception {
        JavaActionCompiler compiler = bindingCompiler(new AtomicInteger(), 2);
        var invocation = new ActionInvocation.ClassMethod(ConversionTarget.class.getName(), "address");
        var types = List.of("String", "String");
        JavaActionProgram normal = compiler.bind(invocation, List.of("to", "body"), types, "String");
        JavaActionProgram reversed = compiler.bind(invocation, List.of("body", "to"), types, "String");

        assertThat(normal.invoke(null, new Object[] {"alice", "hello"}, InvocationBoundary.NONE)).isEqualTo(
                "alice: hello");
        assertThat(reversed.invoke(null, new Object[] {"hello", "alice"}, InvocationBoundary.NONE)).isEqualTo(
                "alice: hello");
        assertThat(compiler.bind(invocation, List.of("to", "body"), types, "String")).isSameAs(normal);
    }

    @Test
    void deploymentBindingCacheEvictsUnusedAdapters() {
        AtomicInteger compilations = new AtomicInteger();
        JavaActionCompiler compiler = bindingCompiler(compilations, 2);
        ActionInvocation first = new ActionInvocation.ClassMethod(ConversionTarget.class.getName(), "wider");
        ActionInvocation second = new ActionInvocation.ClassMethod(ConversionTarget.class.getName(), "choice");
        ActionInvocation third = new ActionInvocation.ClassMethod(ConversionTarget.class.getName(), "varargs");
        List<String> types = List.of("java.lang.String");
        JavaActionProgram retained = compiler.bind(first, List.of("value"), types, "java.lang.String");
        compiler.bind(second, List.of("value"), types, "java.lang.String");
        assertThat(compiler.bind(first, List.of("value"), types, "java.lang.String")).isSameAs(retained);
        assertThat(compilations).hasValue(2);
        compiler.bind(third, List.of("values"), List.of("java.lang.String[]"), "java.lang.String");
        compiler.bind(second, List.of("value"), types, "java.lang.String");
        assertThat(compilations).hasValue(4);
    }

    @Test
    void componentsWithTheSameSignatureShareCodeButKeepTheirOwnReceiver() throws Exception {
        var compilations = new AtomicInteger();
        JavaActionCompiler compiler = bindingCompiler(compilations, 8);
        var first = compiler.bind(new ActionInvocation.Bean("first", StringBuilder.class.getName(), "toString"),
                List.of(), List.of(), "java.lang.String");
        var second = compiler.bind(new ActionInvocation.Bean("second", StringBuilder.class.getName(), "toString"),
                List.of(), List.of(), "java.lang.String");
        assertThat(second).isSameAs(first);
        assertThat(first.invoke(new StringBuilder("first value"), new Object[0], InvocationBoundary.NONE))
            .isEqualTo("first value");
        assertThat(second.invoke(new StringBuilder("second value"), new Object[0], InvocationBoundary.NONE))
            .isEqualTo("second value");
        assertThat(compilations).hasValue(1);
        compiler.clear();
        assertThat(compiler.bind(new ActionInvocation.Bean("first", StringBuilder.class.getName(), "toString"),
                List.of(), List.of(), "java.lang.String"))
            .isNotSameAs(first);
        assertThat(compilations).hasValue(2);
    }

    @Test
    void concurrentClaimsCompileTheSameBindingOnce() throws Exception {
        AtomicInteger compilations = new AtomicInteger();
        JavaActionCompiler compiler = bindingCompiler(compilations, 2);
        var workers = Executors.newFixedThreadPool(16);
        var ready = new CountDownLatch(16);
        var start = new CountDownLatch(1);
        try {
            var futures = new ArrayList<Future<JavaActionProgram>>();
            for (int worker = 0; worker < 16; worker++) {
                futures.add(workers.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("start timed out");
                    }
                    return compiler.bind(new ActionInvocation.ClassMethod(ConversionTarget.class.getName(), "wider"),
                            List.of("value"), List.of("java.lang.String"), "java.lang.String");
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            JavaActionProgram first = futures.get(0).get(10, TimeUnit.SECONDS);
            for (var future : futures) {
                assertThat(future.get(10, TimeUnit.SECONDS)).isSameAs(first);
            }
            assertThat(compilations).hasValue(1);
        } finally {
            start.countDown();
            workers.shutdownNow();
        }
    }

    private JavaActionCompiler bindingCompiler(AtomicInteger compilations, int capacity) {
        var jdk = new JdkJavaCompiler();
        var compiler = new GeneratedClassCompiler(JavaDiagnosticsConfig.defaults(), (source, options) -> {
            compilations.incrementAndGet();
            return jdk.compile(source, options);
        });
        return new JavaActionCompiler(getClass().getClassLoader(), compiler, capacity);
    }

    @Test
    void ambiguousOverloadIsRejectedBeforeConstruction() {
        ConversionTarget.CONSTRUCTIONS.set(0);
        assertThat(invoker.isStructurallyReady(oneInput("ambiguous", "java.lang.String"))).isFalse();
        assertThat(ConversionTarget.CONSTRUCTIONS).hasValue(0);
    }

    @Test
    void noOutputMappingPreservesRawValuesAndSupportsVoid() throws Exception {
        ActionPlan value = new ActionPlan(null, new ActionInvocation.ClassMethod(ActionTarget.class.getName(), "text"),
                List.of(), null, EffectiveInvocationPolicy.defaults(), null);
        ActionPlan nothing = new ActionPlan(null,
                new ActionInvocation.ClassMethod(ActionTarget.class.getName(), "nothing"), List.of(), null,
                EffectiveInvocationPolicy.defaults(), null);
        assertThat(invoker.invokeRaw(value, Map.of(), null)).isEqualTo("value");
        assertThat(invoker.invokeRaw(nothing, Map.of(), null)).isNull();
    }

    @Test
    void preparationDoesNotResolveComponentsAndInvocationUsesDeclaredInterface() throws Exception {
        AtomicInteger resolutions = new AtomicInteger();
        ProcessComponentResolver resolver = new ProcessComponentResolver() {
            @Override
            public <T> T resolve(String name, Class<T> requiredType) {
                resolutions.incrementAndGet();
                return requiredType.cast((ValueService) value -> value.toString());
            }
        };
        ProcessActionInvoker componentInvoker =
                new ProcessActionInvoker(resolver, ScriptExecutorRegistry.from(List.of()), getClass().getClassLoader());
        ActionPlan plan = new ActionPlan(null,
                new ActionInvocation.Bean("service", ValueService.class.getName(), "value"),
                List.of(ActionPlan.Input.expression("value", "value", "java.lang.String")),
                new ActionPlan.Output("result", "java.lang.String", "java.lang.String"),
                EffectiveInvocationPolicy.defaults(), null);
        assertThat(componentInvoker.isStructurallyReady(plan)).isTrue();
        assertThat(resolutions).hasValue(0);
        assertThat(componentInvoker.invokeRaw(plan, Map.of("value", "proxy"), null)).isEqualTo("proxy");
        assertThat(resolutions).hasValue(1);
    }

    @Test
    void canonicalMemberBeanTypesPreserveActionAndReconcileAdmission() throws Exception {
        AtomicInteger resolutions = new AtomicInteger();
        ProcessComponentResolver resolver = new ProcessComponentResolver() {
            @Override
            public <T> T resolve(String name, Class<T> requiredType) {
                assertThat(name).isEqualTo("service");
                assertThat(requiredType).isEqualTo(ValueService.class);
                resolutions.incrementAndGet();
                return requiredType.cast((ValueService) value -> value.toString());
            }
        };
        ProcessActionInvoker componentInvoker =
                new ProcessActionInvoker(resolver, ScriptExecutorRegistry.from(List.of()), getClass().getClassLoader());
        ActionInvocation.Bean invocation =
                new ActionInvocation.Bean("service", ValueService.class.getCanonicalName(), "value");
        ActionPlan action = new ActionPlan(null, invocation,
                List.of(ActionPlan.Input.expression("value", "value", "java.lang.String")),
                new ActionPlan.Output("result", "java.lang.String", "java.lang.String"),
                EffectiveInvocationPolicy.defaults(), null);
        ReconcilePlan reconcile = new ReconcilePlan(invocation,
                List.of(ReconcilePlan.Input.requestField("request_id", "value", "java.lang.String")));

        assertThat(componentInvoker.isStructurallyReady(action)).isTrue();
        assertThat(componentInvoker.isStructurallyReady(reconcile)).isTrue();
        assertThat(resolutions).hasValue(0);
        assertThat(componentInvoker.invokeRaw(action, Map.of("value", "action"), null)).isEqualTo("action");
        assertThat(componentInvoker.invokeRaw(reconcile, Map.of("request_id", "reconcile"), "effect-1")).isEqualTo(
                "reconcile");
        assertThat(resolutions).hasValue(2);

        IllegalStateException rejected = new IllegalStateException("admission rejected");
        ProcessActionInvoker guarded = componentInvoker.withInvocationGuard(() -> {
            throw rejected;
        });
        assertThatThrownBy(() -> guarded.invokeRaw(action, Map.of("value", "unused"), null)).isSameAs(rejected);
        assertThatThrownBy(() -> guarded.invokeRaw(reconcile, Map.of("request_id", "unused"), "effect-1")).isSameAs(
                rejected);
        assertThat(resolutions).hasValue(2);
    }

    private static ActionPlan oneInput(String method, String type) {
        return new ActionPlan(null, new ActionInvocation.ClassMethod(ConversionTarget.class.getName(), method),
                List.of(ActionPlan.Input.expression("value", "value", type)),
                new ActionPlan.Output("result", "java.lang.String", "java.lang.String"),
                EffectiveInvocationPolicy.defaults(), null);
    }

    public interface ValueService {
        String value(CharSequence value);
    }

    public static final class InitializationTarget {
        static {
            STATIC_INITIALIZATIONS.incrementAndGet();
        }

        public String text() {
            return "initialized";
        }
    }

    public static class ParentTarget {
        public String inherited(CharSequence value) {
            return value.toString();
        }
    }

    public static final class ConversionTarget extends ParentTarget {
        static final AtomicInteger CONSTRUCTIONS = new AtomicInteger();

        public ConversionTarget() {
            CONSTRUCTIONS.incrementAndGet();
        }

        public String address(String to, String body) {
            return to + ": " + body;
        }

        public String wider(CharSequence value) {
            return value.toString();
        }

        public String choice(Object value) {
            return "wrong";
        }

        public String choice(CharSequence value) {
            return String.valueOf(value);
        }

        public String varargs(String... values) {
            return values[0];
        }

        public String number(long value) {
            return Long.toString(value);
        }

        public String boxed(Integer value) {
            return "boxed:" + value;
        }

        public String ambiguous(CharSequence value) {
            return "sequence";
        }

        public String ambiguous(Serializable value) {
            return "serializable";
        }
    }

    private static ActionPlan action(ActionInvocation invocation, String resultType) {
        return new ActionPlan(null, invocation, List.of(), new ActionPlan.Output("result", resultType, resultType),
                EffectiveInvocationPolicy.defaults(), null);
    }

    public static final class ReconcileTarget {
        public int lookupNumber(int id) {
            return id;
        }

        public String lookup(String id) {
            return "found:" + id;
        }
    }

    public static final class ReturnedValueTarget {
        static final AtomicInteger CALLS = new AtomicInteger();
        static final NullPointerException BUSINESS_FAILURE = new NullPointerException("business failure");

        @SafeVarargs
        @SuppressWarnings("varargs")
        public final <T> T[] array(T... values) {
            return values;
        }

        @SafeVarargs
        @SuppressWarnings("unchecked")
        public final <T> T componentName(T... values) {
            return (T) values.getClass().getComponentType().getName();
        }

        public char character() {
            return 'A';
        }

        public Byte boxedByte() {
            return (byte) 7;
        }

        public Byte nullableByte() {
            CALLS.incrementAndGet();
            return null;
        }

        public Integer businessFailure() {
            CALLS.incrementAndGet();
            throw BUSINESS_FAILURE;
        }

        public Integer nullable() {
            CALLS.incrementAndGet();
            return null;
        }

        @SuppressWarnings("unchecked")
        public <T> T generic() {
            CALLS.incrementAndGet();
            return (T) "not-an-integer";
        }
    }

    public static final class ActionTarget {
        public void nothing() {}

        public String text() {
            return "value";
        }
    }
}
