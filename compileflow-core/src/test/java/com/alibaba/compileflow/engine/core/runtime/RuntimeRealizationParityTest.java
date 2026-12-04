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
import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallGraph;
import com.alibaba.compileflow.engine.core.runtime.compiled.CompiledProcessRuntimeFactory;
import com.alibaba.compileflow.engine.core.runtime.interpreted.InterpretedProcessRuntimeFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessExecutionException;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.DefaultProcessEngine;
import com.alibaba.compileflow.engine.core.assembly.EngineAssembly;
import com.alibaba.compileflow.engine.core.EngineDependencies;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.controlflow.StructuredControlFlowAnalyzer;
import com.alibaba.compileflow.engine.core.model.action.EffectiveInvocationPolicy;
import com.alibaba.compileflow.engine.core.model.action.RetryJitter;
import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompiler.ProcessSemanticCompilation;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionInvocation;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.IterationPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan.NodeKind;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan.NodePlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan.TransitionPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan.VariablePlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan.VariableRole;
import com.alibaba.compileflow.engine.core.source.ProcessDefinitionSnapshot;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class RuntimeRealizationParityTest {
    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void primitiveForeachItemsAreBoxedForSnapshotValidation(ProcessRuntimeMode mode) {
        Map<String, VariablePlan> variables = Map.of("items",
                new VariablePlan("items", "java.util.List<java.lang.Integer>", VariableRole.PARAM, null), "element",
                new VariablePlan("element", "java.lang.Integer", VariableRole.INNER, null), "results",
                new VariablePlan("results", "java.util.List<java.lang.Integer>", VariableRole.RETURN, null));
        ActionPlan action = new ActionPlan(null, new ActionInvocation.ClassMethod(IntIdentity.class.getName(), "apply"),
                List.of(ActionPlan.Input.expression("item", "value", "int")),
                new ActionPlan.Output("element", "java.lang.Integer", "java.lang.Integer"),
                EffectiveInvocationPolicy.defaults(), null);
        IterationPlan.ForEach loop = new IterationPlan.ForEach("items", "item", "int", null,
                IterationPlan.Execution.SEQUENTIAL, "element", "results");

        Map<String, Object> result = execute(mode, plan(variables, action, loop), Map.of("items", List.of(3, 1, 2)));
        assertThat(result).containsEntry("results", List.of(3, 1, 2));
        assertThatThrownBy(() -> ((List<?>) result.get("results")).clear()).isInstanceOf(
                UnsupportedOperationException.class);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void primitiveForeachOutputsAreBoxedForCollectionType(ProcessRuntimeMode mode) {
        Map<String, VariablePlan> variables = Map.of("items",
                new VariablePlan("items", "java.util.List<java.lang.Integer>", VariableRole.PARAM, null), "element",
                new VariablePlan("element", "int", VariableRole.INNER, null), "results",
                new VariablePlan("results", "java.util.List<java.lang.Integer>", VariableRole.RETURN, null));
        ActionPlan action = new ActionPlan(null, new ActionInvocation.ClassMethod(IntIdentity.class.getName(), "apply"),
                List.of(ActionPlan.Input.expression("item", "value", "int")),
                new ActionPlan.Output("element", "java.lang.Integer", "int"), EffectiveInvocationPolicy.defaults(), null);
        IterationPlan.ForEach loop = new IterationPlan.ForEach("items", "item", "int", null,
                IterationPlan.Execution.SEQUENTIAL, "element", "results");

        assertThat(execute(mode, plan(variables, action, loop), Map.of("items", List.of(3, 1, 2))))
            .containsEntry("results", List.of(3, 1, 2));
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void parameterizedForeachItemsRetainTheirDeclaredElementType(ProcessRuntimeMode mode) {
        Map<String, VariablePlan> variables = Map.of("items",
                new VariablePlan("items", "java.util.List<java.util.List<java.lang.Integer>>", VariableRole.PARAM, null),
                "element", new VariablePlan("element", "java.lang.Integer", VariableRole.INNER, null), "results",
                new VariablePlan("results", "java.util.List<java.lang.Integer>", VariableRole.RETURN, null));
        ActionPlan action = new ActionPlan(null, new ActionInvocation.ClassMethod(IntIdentity.class.getName(), "apply"),
                List.of(ActionPlan.Input.expression("item.get(0)", "value", "int")),
                new ActionPlan.Output("element", "java.lang.Integer", "java.lang.Integer"),
                EffectiveInvocationPolicy.defaults(), null);
        IterationPlan.ForEach loop = new IterationPlan.ForEach("items", "item", "java.util.List<java.lang.Integer>",
                null, IterationPlan.Execution.SEQUENTIAL, "element", "results");

        assertThat(
                execute(mode, plan(variables, action, loop),
                        Map.of("items", List.of(List.of(3), List.of(1), List.of(2)))))
            .containsEntry("results", List.of(3, 1, 2));
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void primitiveForeachRejectsNullItemsEvenWhenTheBodyDoesNotReadThem(ProcessRuntimeMode mode) {
        var variables =
                Map.of("items", new VariablePlan("items", "java.util.List<java.lang.Integer>", VariableRole.PARAM, null));
        IterationPlan.ForEach loop =
                new IterationPlan.ForEach("items", "item", "int", null, IterationPlan.Execution.SEQUENTIAL, null, null);

        assertThatThrownBy(() -> execute(mode, plan(variables, null, loop),
                Map.of("items", Collections.singletonList(null))))
            .isInstanceOfSatisfying(ProcessExecutionException.class, failure -> assertThat(failure
                .getError()
                .getCode())
                .isEqualTo("CF_EXEC_008"));
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void referenceForeachItemsPreserveNull(ProcessRuntimeMode mode) {
        var variables =
                Map.of("items", new VariablePlan("items", "java.util.List<java.lang.Integer>", VariableRole.PARAM, null));
        IterationPlan.ForEach loop = new IterationPlan.ForEach("items", "item", "java.lang.Integer", null,
                IterationPlan.Execution.SEQUENTIAL, null, null);

        assertThat(execute(mode, plan(variables, null, loop), Map.of("items", Collections.singletonList(null)))).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void foreachAggregationPreservesNullOutputs(ProcessRuntimeMode mode) {
        Map<String, VariablePlan> variables = Map.of("items",
                new VariablePlan("items", "java.util.List<java.lang.Integer>", VariableRole.PARAM, null), "element",
                new VariablePlan("element", "java.lang.Integer", VariableRole.INNER, null), "results",
                new VariablePlan("results", "java.util.List<java.lang.Integer>", VariableRole.RETURN, null));
        IterationPlan.ForEach loop = new IterationPlan.ForEach("items", "item", "java.lang.Integer", null,
                IterationPlan.Execution.SEQUENTIAL, "element", "results");

        Map<String, Object> result = execute(mode, plan(variables, null, loop), Map.of("items", List.of(1)));
        assertThat(result).containsEntry("results", Collections.singletonList(null));
        assertThatThrownBy(() -> ((List<?>) result.get("results")).clear()).isInstanceOf(
                UnsupportedOperationException.class);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void primitiveArrayVariablesProduceValidSource(ProcessRuntimeMode mode) {
        var variables = Map.of("items", new VariablePlan("items", "int[]", VariableRole.PARAM, null));

        assertThat(execute(mode, plan(variables, null, null), Map.of("items", new int[] {3, 1, 2}))).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void actionInputEvaluationObeysContinuePolicy(ProcessRuntimeMode mode) {
        EffectiveInvocationPolicy policy =
                EffectiveInvocationPolicy.of(0L, 0L, 1, 0L, 1.0d, 0L, RetryJitter.NONE, "never", "continue");
        ActionPlan action = new ActionPlan(null, new ActionInvocation.ClassMethod(IntIdentity.class.getName(), "apply"),
                List.of(ActionPlan.Input.expression("Integer.parseInt(\"bad\")", "value", "int")), null, policy, null);

        assertThat(execute(mode, plan(Map.of(), action, null), Map.of())).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void expressionBindingsRetainGenericElementTypes(ProcessRuntimeMode mode) {
        var variables = Map.of("items",
                new VariablePlan("items", "java.util.List<java.lang.Integer>", VariableRole.PARAM, null), "result",
                new VariablePlan("result", "java.lang.Integer", VariableRole.RETURN, null));
        ActionPlan action = new ActionPlan(null, new ActionInvocation.ClassMethod(IntIdentity.class.getName(), "apply"),
                List.of(ActionPlan.Input.expression("items.get(0).intValue()", "value", "int")),
                new ActionPlan.Output("result", "java.lang.Integer", "java.lang.Integer"),
                EffectiveInvocationPolicy.defaults(), null);

        assertThat(execute(mode, plan(variables, action, null), Map.of("items", List.of(42)))).containsEntry("result",
                42);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void constructorErrorsCannotBeSwallowedByContinuePolicy(ProcessRuntimeMode mode) {
        EffectiveInvocationPolicy policy =
                EffectiveInvocationPolicy.of(0L, 0L, 1, 0L, 1.0d, 0L, RetryJitter.NONE, "never", "continue");
        ActionPlan action = new ActionPlan(null,
                new ActionInvocation.ClassMethod(FailingConstructor.class.getName(), "run"), List.of(), null, policy,
                null);

        assertThatThrownBy(() -> execute(mode, plan(Map.of(), action, null), Map.of()))
            .isInstanceOf(AssertionError.class)
            .hasMessage("constructor failure");
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void indirectProcessReceiverPreservesParallelBranchInputs(ProcessRuntimeMode mode) {
        Map<String, VariablePlan> variables = Map.of("input", new VariablePlan("input", "int", VariableRole.PARAM, null),
                "result", new VariablePlan("result", "int", VariableRole.RETURN, null));
        ActionPlan action = new ActionPlan(null, new ActionInvocation.ClassMethod(IntIdentity.class.getName(), "apply"),
                List.of(ActionPlan.Input.expression("java.util.Objects.requireNonNull(this).input", "value", "int")),
                new ActionPlan.Output("result", "java.lang.Integer", "int"), EffectiveInvocationPolicy.defaults(), null);
        assertThat(execute(mode, parallelPlan("parallel.receiver", variables, action), Map.of("input", 42)))
            .containsEntry("result", 42);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void applicationTypeNamedStringDoesNotShadowGeneratedJavaTypes(ProcessRuntimeMode mode) {
        var variables = Map.of("input",
                new VariablePlan("input", ApplicationTypes.String.class.getName(), VariableRole.PARAM, null));

        assertThat(execute(mode, plan(variables, null, null), Map.of("input", new ApplicationTypes.String()))).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void applicationTypeNamedObjectDoesNotShadowGeneratedJavaTypes(ProcessRuntimeMode mode) {
        var variables = Map.of("input",
                new VariablePlan("input", ApplicationTypes.Object.class.getName(), VariableRole.PARAM, null));

        assertThat(execute(mode, plan(variables, null, null), Map.of("input", new ApplicationTypes.Object()))).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void applicationTypeNamedExceptionDoesNotShadowGeneratedJavaTypes(ProcessRuntimeMode mode) {
        var variables = Map.of("input",
                new VariablePlan("input", ApplicationTypes.Exception.class.getName(), VariableRole.PARAM, null));

        assertThat(execute(mode, plan(variables, null, null), Map.of("input", new ApplicationTypes.Exception()))).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void applicationTypeNamedIllegalStateExceptionDoesNotShadowGeneratedGatewayTypes(ProcessRuntimeMode mode) {
        var variables = Map.of("input",
                new VariablePlan("input", ApplicationTypes.IllegalStateException.class.getName(), VariableRole.PARAM,
                        null), "result", new VariablePlan("result", "int", VariableRole.RETURN, null));
        ActionPlan action = new ActionPlan(null, new ActionInvocation.ClassMethod(IntIdentity.class.getName(), "apply"),
                List.of(ActionPlan.Input.expression("42", "value", "int")),
                new ActionPlan.Output("result", "java.lang.Integer", "int"), EffectiveInvocationPolicy.defaults(), null);

        assertThat(
                execute(mode, parallelPlan("parallel.type.collision", variables, action),
                        Map.of("input", new ApplicationTypes.IllegalStateException())))
            .containsEntry("result", 42);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void applicationImportsDoNotChangeAuthoredExpressionTypeResolution(ProcessRuntimeMode mode) {
        var variables = Map.of("input",
                new VariablePlan("input", ApplicationTypes.Math.class.getName(), VariableRole.PARAM, null), "result",
                new VariablePlan("result", "int", VariableRole.RETURN, null));
        ActionPlan action = new ActionPlan(null, new ActionInvocation.ClassMethod(IntIdentity.class.getName(), "apply"),
                List.of(ActionPlan.Input.expression("Math.abs(-7)", "value", "int")),
                new ActionPlan.Output("result", "java.lang.Integer", "int"), EffectiveInvocationPolicy.defaults(), null);

        assertThat(execute(mode, plan(variables, action, null), Map.of("input", new ApplicationTypes.Math())))
            .containsEntry("result", 7);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void applicationTypeSuffixDoesNotBecomeAGeneratedImport(ProcessRuntimeMode mode) {
        var variables = Map.of("input",
                new VariablePlan("input", ApplicationTypes.java.util.Map.class.getName(), VariableRole.PARAM, null));

        assertThat(execute(mode, plan(variables, null, null), Map.of("input", new ApplicationTypes.java.util.Map()))).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void generatedImportsDoNotExposeTypeNamesToAuthoredExpressions(ProcessRuntimeMode mode) {
        var variables = Map.of("result", new VariablePlan("result", "int", VariableRole.RETURN, null));
        ActionPlan action = new ActionPlan(null, new ActionInvocation.ClassMethod(IntIdentity.class.getName(), "apply"),
                List.of(ActionPlan.Input.expression("Map.of(\"answer\", 7).get(\"answer\")", "value", "int")),
                new ActionPlan.Output("result", "java.lang.Integer", "int"), EffectiveInvocationPolicy.defaults(), null);

        assertThatThrownBy(() -> execute(mode, plan(variables, action, null), Map.of()))
            .isInstanceOf(com.alibaba.compileflow.engine.CompileFlowException.class);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void authoredExpressionsCanUseFullyQualifiedJdkTypes(ProcessRuntimeMode mode) {
        var variables = Map.of("result", new VariablePlan("result", "int", VariableRole.RETURN, null));
        ActionPlan action = new ActionPlan(null, new ActionInvocation.ClassMethod(IntIdentity.class.getName(), "apply"),
                List.of(ActionPlan.Input.expression("java.util.Map.of(\"answer\", 7).get(\"answer\")", "value", "int")),
                new ActionPlan.Output("result", "java.lang.Integer", "int"), EffectiveInvocationPolicy.defaults(), null);

        assertThat(execute(mode, plan(variables, action, null), Map.of())).containsEntry("result", 7);
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void canonicalMemberBeanTypesHaveTheSameRuntimeMeaning(ProcessRuntimeMode mode) {
        AtomicInteger resolutions = new AtomicInteger();
        ProcessComponentResolver resolver = new ProcessComponentResolver() {
            @Override
            public <T> T resolve(String name, Class<T> requiredType) {
                assertThat(name).isEqualTo("identity");
                assertThat(requiredType).isEqualTo(IntIdentity.class);
                resolutions.incrementAndGet();
                return requiredType.cast(new IntIdentity());
            }
        };
        var variables = Map.of("result", new VariablePlan("result", "java.lang.Integer", VariableRole.RETURN, null));
        ActionPlan action = new ActionPlan(null,
                new ActionInvocation.Bean("identity", IntIdentity.class.getCanonicalName(), "apply"),
                List.of(ActionPlan.Input.literal("42", "value", "int")),
                new ActionPlan.Output("result", "java.lang.Integer", "java.lang.Integer"),
                EffectiveInvocationPolicy.defaults(), null);

        assertThat(execute(mode, plan(variables, action, null), Map.of(), resolver)).containsEntry("result", 42);
        assertThat(resolutions).hasValue(1);
    }

    private Map<String, Object> execute(ProcessRuntimeMode mode, ProcessSemanticPlan plan, Map<String, Object> inputs) {
        return execute(mode, plan, inputs, ProcessComponentResolver.disabled());
    }

    private Map<String, Object> execute(ProcessRuntimeMode mode, ProcessSemanticPlan plan, Map<String, Object> inputs,
            ProcessComponentResolver components) {
        ProcessEngineConfig config =
                ProcessEngineConfig.builder().classLoader(getClass().getClassLoader()).runtimeMode(mode).build();
        EngineDependencies dependencies = EngineAssembly.assemble(config, new LocalRoutingState(), null, components);
        try (DefaultProcessEngine engine = EngineAssembly.create(config, dependencies)) {
            ProcessRuntimeFactory factory = mode == ProcessRuntimeMode.COMPILED
                    ? new CompiledProcessRuntimeFactory(dependencies.scriptExecutors(), dependencies.javaCompiler(),
                            config.getJavaDiagnostics())
                    : new InterpretedProcessRuntimeFactory(dependencies.javaCompiler(), config.getJavaDiagnostics(),
                            dependencies.componentResolver(), dependencies.scriptExecutors());
            ProcessRuntime runtime = factory.createRuntime(new ProcessSemanticCompilation(plan,
                            new StructuredControlFlowAnalyzer().analyze(plan)), config.getClassLoader());
            ProcessDefinitionSnapshot source = ProcessDefinitionSnapshot.of(ProcessModelType.TBBPM, "tenant",
                    plan.getProcessCode(), "v1", plan.getDigest().getBytes(StandardCharsets.UTF_8), "parity test");
            ProcessRuntimeIdentity identity =
                    ProcessRuntimeIdentity.of(source, ProcessRuntimeIdentity.newPipelineIdentity(),
                            config.getClassLoader());
            ProcessCallGraph.ProcessNode root = new ProcessCallGraph.ProcessNode(plan.getProcessCode(), "tenant",
                    plan.getProcessCode(), ProcessRef.version("tenant", plan.getProcessCode(), "v1"),
                    new ProcessRuntimeEntry(runtime, identity));
            return engine.invoke(new ProcessCallGraph(root, Map.of()), root, inputs).orElseThrow();
        }
    }

    private static ProcessSemanticPlan parallelPlan(String processCode, Map<String, VariablePlan> variables,
            ActionPlan action) {
        LinkedHashMap<String, NodePlan> nodes = new LinkedHashMap<>();
        nodes.put("start",
                new NodePlan("start", NodeKind.START, ProcessSemanticPlan.ROOT_SCOPE_ID, null,
                        List.of(new TransitionPlan("split", null, false)), null, null, null));
        nodes.put("split",
                new NodePlan("split", NodeKind.PARALLEL_GATEWAY, ProcessSemanticPlan.ROOT_SCOPE_ID, null,
                        List.of(new TransitionPlan("left", null, false), new TransitionPlan("right", null, false)), null,
                        null, null));
        nodes.put("left",
                new NodePlan("left", NodeKind.ACTIVITY, ProcessSemanticPlan.ROOT_SCOPE_ID, null,
                        List.of(new TransitionPlan("join", null, false)), null, action, null));
        nodes.put("right",
                new NodePlan("right", NodeKind.ACTIVITY, ProcessSemanticPlan.ROOT_SCOPE_ID, null,
                        List.of(new TransitionPlan("join", null, false)), null, null, null));
        nodes.put("join",
                new NodePlan("join", NodeKind.PARALLEL_GATEWAY, ProcessSemanticPlan.ROOT_SCOPE_ID, null,
                        List.of(new TransitionPlan("end", null, false)), null, null, null));
        nodes.put("end",
                new NodePlan("end", NodeKind.END, ProcessSemanticPlan.ROOT_SCOPE_ID, null, List.of(), null, null, null));

        return new ProcessSemanticPlan(processCode, variables, nodes);
    }

    private static ProcessSemanticPlan plan(Map<String, VariablePlan> variables, ActionPlan action,
            IterationPlan iteration) {
        LinkedHashMap<String, NodePlan> nodes = new LinkedHashMap<>();
        nodes.put("start",
                new NodePlan("start", NodeKind.START, ProcessSemanticPlan.ROOT_SCOPE_ID, null,
                        List.of(new TransitionPlan("action", null, false)), null, null, null));
        nodes.put("action",
                new NodePlan("action", NodeKind.ACTIVITY, ProcessSemanticPlan.ROOT_SCOPE_ID, null,
                        List.of(new TransitionPlan("end", null, false)), null, action, iteration));
        nodes.put("end",
                new NodePlan("end", NodeKind.END, ProcessSemanticPlan.ROOT_SCOPE_ID, null, List.of(), null, null, null));
        return new ProcessSemanticPlan("parity", variables, nodes);
    }

    public static final class ApplicationTypes {
        public static final class String {
        }

        public static final class Object {
        }

        public static final class Exception {
        }

        public static final class IllegalStateException {
        }

        public static final class Math {
        }

        public static final class java {
            public static final class util {
                public static final class Map {
                }
            }
        }
    }

    public static final class IntIdentity {
        public Integer apply(int value) {
            return value;
        }
    }

    public static final class FailingConstructor {
        public FailingConstructor() {
            throw new AssertionError("constructor failure");
        }

        public void run() {}
    }
}
