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
package com.alibaba.compileflow.durable.runtime.program;

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.durable.runtime.action.DurableActionInvoker;
import com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializer;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryCompletion;
import com.alibaba.compileflow.durable.runtime.kernel.BoundaryKind;
import com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshot;
import com.alibaba.compileflow.durable.runtime.kernel.FrontierStepResult;
import com.alibaba.compileflow.durable.runtime.kernel.MachineTurnResult;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceKey;
import com.alibaba.compileflow.durable.runtime.kernel.OccurrenceResult;
import com.alibaba.compileflow.durable.runtime.kernel.TurnBudget;
import com.alibaba.compileflow.durable.runtime.machine.DurableMachinePlan;
import com.alibaba.compileflow.durable.runtime.machine.DurableProcessCompiler;
import com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProvider;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompilerRegistry;
import com.alibaba.compileflow.engine.core.source.FlowSource;
import com.alibaba.compileflow.engine.core.source.ProcessDefinitionSnapshot;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.tbbpm.model.TbbpmModel;
import com.alibaba.compileflow.engine.tbbpm.parser.TbbpmXmlParser;
import java.io.IOException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TbbpmDurableGeneratedSourceQualityTest {
    @TempDir
    Path debugDirectory;

    @Test
    void emitsDeterministicReadableAndCompilableProcessSpecialization() {
        TbbpmModel model = parse(flow());
        DurableJavaProgramCompiler compiler = new DurableJavaProgramCompiler(JavaDiagnosticsConfig.defaults());
        DurableMachinePlan machinePlan = DurableCompilerTestSupport.lower(model);

        String first = compiler.generateSource(machinePlan);
        String second = compiler.generateSource(DurableCompilerTestSupport.lower(parse(flow())));

        assertThat(second).isEqualTo(first);
        assertThat(first)
            .startsWith("package com.alibaba.compileflow.generated.durable.process;")
            .contains("@Generated(value = \"compileflow.durable-java/v3\"")
            .contains("MachineTurnScheduler.Selection _cf$selection")
            .contains("private FrontierStepResult advanceFrontier(")
            .contains("private static final class _cf$FrontierCursor")
            .contains("private FrontierStepResult _cf$stepChunk0(")
            .contains("List<OccurrenceKey> _cf$consumed")
            .contains("// Node: routeDecision (ChooseOne)")
            .containsPattern("expressionRouteDecisionTransition0_[0-9a-f]{12}\\(")
            .contains("// Node: reminder (Timer)")
            .contains("new FrontierStepResult.Completed(context.processOutput(_cf$state), _cf$state)")
            .doesNotContain("List<com.alibaba.compileflow.durable.runtime.kernel.OccurrenceKey>")
            .doesNotEndWith("\n\n}\n");
        assertThat(first.lines()).allMatch(line -> line.equals(line.stripTrailing()));

        assertThat(compiler.compile(machinePlan, getClass().getClassLoader())).isNotNull();
    }

    @Test
    void emitsReadableInterpretedExpressionSource() throws Exception {
        DurableMachinePlan machinePlan = DurableCompilerTestSupport.lower(parse(flow()));
        DurableInterpretedProgramCompiler compiler = new DurableInterpretedProgramCompiler(JavaDiagnosticsConfig
            .builder()
            .debugOutputDirectory(debugDirectory)
            .build());

        assertThat(compiler.compile(machinePlan, getClass().getClassLoader())).isNotNull();

        Path sourcePath;
        try (var sources = Files.walk(debugDirectory)) {
            sourcePath = sources
                .filter(path -> path.toString().endsWith(".java"))
                .findFirst()
                .orElseThrow();
        }
        String source = Files.readString(sourcePath);
        assertThat(source)
            .startsWith("package com.alibaba.compileflow.generated.durable.expression;")
            .contains("@Generated(value = \"compileflow.durable-expressions/v1\")")
            .contains("        java.lang.Boolean route = (java.lang.Boolean) _cf$arguments[0];")
            .contains("        return (\nroute\n);")
            .doesNotEndWith("\n\n}\n");
        assertThat(source.lines().mapToInt(String::length).max().orElseThrow()).isLessThanOrEqualTo(120);
    }

    @Test
    void keepsInvisibleStateDataOutsideGeneratedSource() throws Exception {
        String bidiOverride = Character.toString(0x202e);
        TbbpmModel model = parse(flow()
            .replace("<var name=\"route\"",
                    "<var name=\"marker\" dataType=\"java.lang.String\" inOutType=\"inner\" defaultValue=\""
                    + bidiOverride + "\"/>\n  <var name=\"route\""));
        DurableJavaProgramCompiler compiler = new DurableJavaProgramCompiler(JavaDiagnosticsConfig.defaults());
        DurableMachinePlan machinePlan = DurableCompilerTestSupport.lower(model);

        String source = compiler.generateSource(machinePlan);

        assertThat(source).doesNotContain(bidiOverride, "\\u202E");
        ClassLoader loader = getClass().getClassLoader();
        DurableProgram program = compiler.compile(machinePlan, loader);
        DurableExecutionContext context = DurableCompilerTestSupport.context(machinePlan,
                new DurableActionInvoker(ProcessComponentResolver.disabled(), ScriptExecutorRegistry.from(List.of()),
                        loader), DurableWaitDescriptionProvider.defaults(), new DurableValueSerializer(machinePlan),
                loader);
        var turn = program.advance(ContinuationSnapshot.start(Map.of("route", false)), List.of(), TurnBudget.defaults(),
                context);
        assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Completed.class);
        assertThat(((FrontierStepResult.Completed) turn.outcome()).state()).containsEntry("marker", bidiOverride);
    }

    @Test
    void compilesWhenTheParentLoaderDoesNotExposePackageDirectories() {
        DurableMachinePlan machinePlan = DurableCompilerTestSupport.lower(parse(flow()));
        ClassLoader parent = getClass().getClassLoader();
        ClassLoader directoryBlindLoader = new ClassLoader(parent) {
            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                if (name.equals("com/alibaba/compileflow/durable/runtime/kernel")
                        || name.equals("com/alibaba/compileflow/durable/runtime/kernel/")
                        || name.equals("com/alibaba/compileflow/durable/runtime/program")
                        || name.equals("com/alibaba/compileflow/durable/runtime/program/")) {
                    return Collections.emptyEnumeration();
                }
                return super.getResources(name);
            }
        };

        assertThat(new DurableJavaProgramCompiler().compile(machinePlan, directoryBlindLoader)).isNotNull();
    }

    @Test
    void compilesAndResumesManySequentialLoopsInBothRealizations() throws Exception {
        int loopCount = 1000;
        byte[] definition = sequentialLoopFlow(loopCount).getBytes(StandardCharsets.UTF_8);
        ClassLoader loader = getClass().getClassLoader();
        var semantic = new ProcessSemanticCompilerRegistry(loader)
            .compile(ProcessDefinitionSnapshot.of(ProcessModelType.TBBPM, ProcessRef.DEFAULT_NAMESPACE,
                    "durable.generated.many-loops", null, definition, "loop-capacity-test"));
        DurableMachinePlan plan = new DurableProcessCompiler().lower(semantic.semanticPlan());
        DurableValueSerializer serializer = new DurableValueSerializer(plan);
        DurableExecutionContext context = DurableCompilerTestSupport.context(plan,
                new DurableActionInvoker(ProcessComponentResolver.disabled(), ScriptExecutorRegistry.from(List.of()),
                        loader), DurableWaitDescriptionProvider.defaults(), serializer, loader);

        for (DurableProgramCompiler compiler :
                List.of(new DurableJavaProgramCompiler(), new DurableInterpretedProgramCompiler())) {
            DurableProgram program = compiler.compile(plan, loader);
            var input = serializer.encodeInput(Map.of("items", List.of("first", "second")));
            ContinuationSnapshot continuation = serializer.decode(serializer.encodeStart(input));
            List<OccurrenceResult> completions = List.of();
            for (int index = 0; index < loopCount * 2; index++) {
                MachineTurnResult turn = program.advance(continuation, completions, new TurnBudget(100, 1), context);
                assertThat(turn.outcome()).isInstanceOf(FrontierStepResult.Waiting.class);
                String boundary = "wait" + index / 2;
                assertThat(((FrontierStepResult.Waiting) turn.outcome()).waitRequest().boundaryId()).isEqualTo(boundary);
                continuation = serializer.decode(serializer.encode(turn.continuation()));
                completions = List.of(
                        new OccurrenceResult(new OccurrenceKey(BoundaryKind.WAIT, UUID.randomUUID()), turn.frontierId(),
                                new BoundaryCompletion.WaitCompleted(index + 1, boundary, null, Map.of(), Instant.EPOCH)));
            }
            assertThat(program.advance(continuation, completions, new TurnBudget(100, 1), context).outcome())
                .isInstanceOf(FrontierStepResult.Completed.class);
        }
    }

    private static String sequentialLoopFlow(int count) {
        StringBuilder xml = new StringBuilder(
                """
            <bpm code="durable.generated.many-loops">
              <var name="items" dataType="java.util.List&lt;java.lang.String&gt;" inOutType="param"/>
              <start id="start"><transition to="loop0"/></start>
            """);
        for (int index = 0; index < count; index++) {
            xml.append("""
                <foreach id="loop%s" collection="items" item="item" itemType="java.lang.String">
                  <transition to="%s"/>
                  <start id="bodyStart%s"><transition to="wait%s"/></start>
                  <waitTask id="wait%s"><transition to="bodyEnd%s"/></waitTask>
                  <end id="bodyEnd%s"/>
                </foreach>
                """
                .formatted(index, index + 1 < count ? "loop" + (index + 1) : "done", index, index, index, index, index));
        }
        return xml.append("<end id=\"done\"/></bpm>").toString();
    }

    private static TbbpmModel parse(String xml) {
        return TbbpmXmlParser
            .getInstance()
            .parse(FlowSource.of("generated-source-quality", xml.getBytes(StandardCharsets.UTF_8)));
    }

    private static String flow() {
        return """
            <bpm code="durable.generated.quality">
              <var name="route" dataType="java.lang.Boolean" inOutType="param"/>
              <start id="start" g="0,0,32,32"><transition to="routeDecision"/></start>
              <exclusive id="routeDecision" g="60,0,100,40">
                <transition to="reminder" condition="route"/>
                <transition to="done"/>
              </exclusive>
              <timerTask id="reminder" duration="PT1M" g="200,0,100,40">
                <transition to="done"/>
              </timerTask>
              <end id="done" g="340,0,32,32"/>
            </bpm>
            """;
    }
}
