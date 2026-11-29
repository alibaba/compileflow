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
package com.alibaba.compileflow.durable.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import com.alibaba.compileflow.engine.spi.script.ScriptExecutor;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class DurableScriptExtensionSelectionTest {
    @TempDir
    Path directory;

    @BeforeEach
    void resetCompilations() {
        RecordingScript.COMPILATIONS.clear();
    }

    @Test
    void higherPrioritySelectsTheExecutorUsedDuringPreparation() throws Exception {
        try (URLClassLoader loader =
                DurableExtensionTestLoader.create(directory, SecondaryScript.class, PreferredScript.class)) {
            prepare(loader);
        }
        assertThat(compilations(PreferredScript.class)).isPositive();
        assertThat(compilations(SecondaryScript.class)).isZero();
    }

    @Test
    void equalHighestPriorityRejectsAmbiguousScriptRegardlessOfDeclarationOrder() throws Exception {
        for (Class<?>[] order :
                new Class<?>[][] {{TiedScript.class, PreferredScript.class},
                {PreferredScript.class, TiedScript.class}}) {
            try (URLClassLoader loader = DurableExtensionTestLoader.create(directory, order)) {
                assertThatThrownBy(() -> prepare(loader))
                    .isInstanceOf(CompileFlowException.ConfigurationException.class)
                    .hasMessageContaining("Ambiguous highest-priority extension")
                    .hasMessageContaining("choice")
                    .hasMessageContaining(PreferredScript.class.getName())
                    .hasMessageContaining(TiedScript.class.getName());
            }
        }
        assertThat(RecordingScript.COMPILATIONS).isEmpty();
    }

    private void prepare(ClassLoader loader) {
        DurableProcessEngineConfig config = DurableProcessEngineConfig
            .builder(mock(DurableStore.class))
            .classLoader(loader)
            .runtimeMode(ProcessRuntimeMode.INTERPRETED)
            .build();
        try (var engine = DurableProcessEngineFactory.create(config)) {
            engine
                .tooling()
                .prepare(ProcessDefinition.inline(ProcessModelType.TBBPM, "extension.choice",
                        """
                <bpm code="extension.choice">
                  <var name="result" dataType="java.lang.String" inOutType="return"/>
                  <start id="start"><transition to="script"/></start>
                  <scriptTask id="script">
                    <action type="script" execution="replayable" language="choice">
                      <output dataType="java.lang.String" target="result"/>
                      <code>selected</code>
                    </action>
                    <transition to="end"/>
                  </scriptTask>
                  <end id="end"/>
                </bpm>
                """));
        }
    }

    private static int compilations(Class<?> implementation) {
        return RecordingScript.COMPILATIONS.getOrDefault(implementation, new AtomicInteger()).get();
    }

    private abstract static class RecordingScript implements ScriptExecutor {
        static final Map<Class<?>, AtomicInteger> COMPILATIONS = new ConcurrentHashMap<>();

        @Override
        public String language() {
            return "choice";
        }

        @Override
        public void validate(ScriptProgramSpec spec) {}

        @Override
        public ScriptProgram compile(ScriptProgramSpec spec) {
            COMPILATIONS
                .computeIfAbsent(getClass(), ignored -> new AtomicInteger())
                .incrementAndGet();
            return () -> "choice";
        }

        @Override
        public Object evaluate(ScriptProgram script, Map<String, ?> context) {
            throw new UnsupportedOperationException("Preparation must not evaluate scripts");
        }
    }

    @ExtensionRealization(priority = 600)
    public static final class PreferredScript extends RecordingScript {
    }

    @ExtensionRealization(priority = 400)
    public static final class SecondaryScript extends RecordingScript {
    }

    @ExtensionRealization(priority = 600)
    public static final class TiedScript extends RecordingScript {
    }
}
