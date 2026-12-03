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
package com.alibaba.compileflow.script.qlexpress;

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.DefaultProcessEngine;
import com.alibaba.compileflow.engine.core.assembly.EngineAssembly;
import com.alibaba.compileflow.engine.core.EngineDependencies;
import com.alibaba.compileflow.engine.core.controlflow.StructuredControlFlowAnalyzer;
import com.alibaba.compileflow.engine.core.model.action.EffectiveInvocationPolicy;
import com.alibaba.compileflow.engine.core.runtime.compiled.CompiledProcessRuntimeFactory;
import com.alibaba.compileflow.engine.core.runtime.interpreted.InterpretedProcessRuntimeFactory;
import com.alibaba.compileflow.engine.core.runtime.call.ProcessCallGraph;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntime;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeEntry;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeFactory;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeIdentity;
import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompiler.ProcessSemanticCompilation;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionInvocation;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan.NodeKind;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan.NodePlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan.TransitionPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan.VariablePlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan.VariableRole;
import com.alibaba.compileflow.engine.core.source.ProcessDefinitionSnapshot;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class ScriptTypeNameCollisionTest {
    @ParameterizedTest
    @CsvSource({"COMPILED, java, false", "COMPILED, java, true", "INTERPRETED, java, false", "INTERPRETED, java, true",
            "COMPILED, qlexpress, false", "COMPILED, qlexpress, true",
            "INTERPRETED, qlexpress, false", "INTERPRETED, qlexpress, true"})
    void scriptInputMetadataSurvivesAProcessVariableNamedAfterItsType(ProcessRuntimeMode mode, String language,
            boolean longInputName) {
        String inputName = longInputName ? "argument".repeat(16) : "value";
        String expression = inputName + " + 1";
        String source = language.equals("java") ? "return " + expression + ";" : expression;
        Map<String, VariablePlan> variables = Map.of("ScriptProgramSpec",
                new VariablePlan("ScriptProgramSpec", "int", VariableRole.PARAM, null), "result",
                new VariablePlan("result", "int", VariableRole.RETURN, null));
        ActionPlan action = new ActionPlan(null, new ActionInvocation.Script(language, source),
                List.of(ActionPlan.Input.expression("ScriptProgramSpec", inputName, "int")),
                new ActionPlan.Output("result", "int", "int"), EffectiveInvocationPolicy.defaults(), null);
        Map<String, NodePlan> nodes = new LinkedHashMap<>();
        nodes.put("start",
                new NodePlan("start", NodeKind.START, ProcessSemanticPlan.ROOT_SCOPE_ID, null,
                        List.of(new TransitionPlan("action", null, false)), null, null, null));
        nodes.put("action",
                new NodePlan("action", NodeKind.ACTIVITY, ProcessSemanticPlan.ROOT_SCOPE_ID, null,
                        List.of(new TransitionPlan("end", null, false)), null, action, null));
        nodes.put("end",
                new NodePlan("end", NodeKind.END, ProcessSemanticPlan.ROOT_SCOPE_ID, null, List.of(), null, null, null));
        ProcessSemanticPlan plan = new ProcessSemanticPlan("script.type.collision", variables, nodes);

        assertThat(execute(mode, plan, Map.of("ScriptProgramSpec", 41))).containsEntry("result", 42);
    }

    private Map<String, Object> execute(ProcessRuntimeMode mode, ProcessSemanticPlan plan, Map<String, Object> inputs) {
        ProcessEngineConfig config =
                ProcessEngineConfig.builder().classLoader(getClass().getClassLoader()).runtimeMode(mode).build();
        EngineDependencies dependencies = EngineAssembly.assemble(config);
        try (DefaultProcessEngine engine = EngineAssembly.create(config, dependencies)) {
            ProcessRuntimeFactory factory = mode == ProcessRuntimeMode.COMPILED
                    ? new CompiledProcessRuntimeFactory(dependencies.scriptExecutors(), dependencies.javaCompiler(),
                            config.getJavaDiagnostics())
                    : new InterpretedProcessRuntimeFactory(dependencies.javaCompiler(), config.getJavaDiagnostics(),
                            dependencies.componentResolver(), dependencies.scriptExecutors());
            ProcessRuntime runtime = factory.createRuntime(new ProcessSemanticCompilation(plan,
                            new StructuredControlFlowAnalyzer().analyze(plan)), config.getClassLoader());
            ProcessDefinitionSnapshot source = ProcessDefinitionSnapshot.of(ProcessModelType.TBBPM, "tenant",
                    plan.getProcessCode(), "v1", plan.getDigest().getBytes(StandardCharsets.UTF_8), "collision test");
            ProcessRuntimeIdentity identity =
                    ProcessRuntimeIdentity.of(source, ProcessRuntimeIdentity.newPipelineIdentity(),
                            config.getClassLoader());
            ProcessCallGraph.ProcessNode root = new ProcessCallGraph.ProcessNode(plan.getProcessCode(), "tenant",
                    plan.getProcessCode(), ProcessRef.version("tenant", plan.getProcessCode(), "v1"),
                    new ProcessRuntimeEntry(runtime, identity));
            return engine.invoke(new ProcessCallGraph(root, Map.of()), root, inputs).orElseThrow();
        }
    }
}
