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
package com.alibaba.compileflow.engine.test.quality.boundary;

import com.alibaba.compileflow.engine.test.support.helpers.ProcessEngineTestFactory;
import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.spi.script.ScriptExecutor;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import com.alibaba.compileflow.engine.test.support.mocks.Dollar$Value;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class JavaSourceTypeIntegrationTest {
    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void configuredApplicationLoaderIsIndependentOfTheCallingThreadContext(ProcessRuntimeMode mode) {
        ClassLoader applicationLoader = getClass().getClassLoader();
        ClassLoader unrelatedLoader = ClassLoader.getPlatformClassLoader();
        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(unrelatedLoader);
            try (ProcessEngine engine = ProcessEngineFactory.create(ProcessEngineConfig
                .builder()
                .runtimeMode(mode)
                .classLoader(applicationLoader)
                .build())) {
                List<Dollar$Value> input = List.of(new Dollar$Value("application-loader"));
                String type = "java.util.List<" + Dollar$Value.class.getName() + ">";
                assertThat(engine.execute(definition("class", type), Map.of("value", input)).orElseThrow())
                    .containsEntry("result", input);
                assertThat(thread.getContextClassLoader()).isSameAs(unrelatedLoader);
                assertThat(engine.execute(definition("class", "missing.Type"), Map.of("value", input)).isFailure()).isTrue();
                assertThat(thread.getContextClassLoader()).isSameAs(unrelatedLoader);
            }
            assertThat(thread.getContextClassLoader()).isSameAs(unrelatedLoader);
        } finally {
            thread.setContextClassLoader(original);
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void preservesDollarSignsAndMemberNamesAcrossTypedActionBoundaries(ProcessRuntimeMode mode) {
        Dollar$Value value = new Dollar$Value("value");
        Dollar$Value.Member$Value member = new Dollar$Value.Member$Value("member");
        Map<String, Object> typedValues = Map.of(Dollar$Value.class.getName(), value,
                Dollar$Value.class.getName() + "[]", new Dollar$Value[] {value},
                "java.util.List<? extends " + Dollar$Value.class.getName() + ">", List.of(value),
                "java.util.Map$Entry<String, " + Dollar$Value.class.getName() + ">", Map.entry("key", value),
                Dollar$Value.Member$Value.class.getName(), member, Dollar$Value.Member$Value.class.getCanonicalName(),
                member);
        try (ProcessEngine engine = ProcessEngineTestFactory.create(ProcessEngineConfig
                    .builder()
                    .runtimeMode(mode)
                    .build(), ProcessEngineTestFactory.componentResolver(new ProcessComponentResolver() {
                    @Override
                    public <T> T resolve(String name, Class<T> type) {
                        return type.cast(new Actions());
                    }
                }), new IdentityScriptExecutor())) {
            for (String kind : List.of("class", "bean", "script")) {
                typedValues.forEach((type, input) -> {
                    var result = engine.execute(definition(kind, type), Map.of("value", input));
                    assertThat(result.isSuccess()).as("%s %s %s: %s", mode, kind, type, result.getError()).isTrue();
                    assertThat(result.getOutput().get("result")).isSameAs(input);
                });
            }
        }
    }

    private static ProcessDefinition definition(String kind, String type) {
        String code = "test.java.source-types";
        String action = kind.equals("script")
                ? "type=\"script\" language=\"identity\""
                : "type=\"" + kind + "\" class=\"" + Actions.class.getName() + "\" method=\"identity\""
                + (kind.equals("bean") ? " bean=\"actions\"" : "");
        String node = kind.equals("script") ? "scriptTask" : "autoTask";
        String xmlType = type.replace("<", "&lt;").replace(">", "&gt;");
        return ProcessDefinition.inline(ProcessModelType.TBBPM, code,
                """
                <bpm code="%s">
                    <var name="value" dataType="%s" inOutType="param"/>
                    <var name="result" dataType="%s" inOutType="return"/>
                    <start id="s"><transition to="a"/></start>
                    <%s id="a"><action %s>
                        <input source="(value)" target="value" dataType="%s"/>
                        <output target="result" dataType="%s"/>
                        %s
                    </action><transition to="e"/></%s>
                    <end id="e"/>
                </bpm>
                """
                    .formatted(code, xmlType, xmlType, node, action, xmlType, xmlType,
                            kind.equals("script") ? "<code>value</code>" : "", node));
    }

    public static class Actions {
        public <T> T identity(T value) {
            return value;
        }
    }

    private static final class IdentityScriptExecutor implements ScriptExecutor {
        @Override
        public String language() {
            return "identity";
        }

        @Override
        public void validate(ScriptProgramSpec spec) {}

        @Override
        public ScriptProgram compile(ScriptProgramSpec spec) {
            return this::language;
        }

        @Override
        public Object evaluate(ScriptProgram script, Map<String, ?> context) {
            return context.get("value");
        }
    }
}
