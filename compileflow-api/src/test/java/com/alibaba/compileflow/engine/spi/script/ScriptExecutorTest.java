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
package com.alibaba.compileflow.engine.spi.script;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.CompileFlowException;
import java.util.List;
import org.junit.jupiter.api.Test;

class ScriptExecutorTest {
    @Test
    void requiresCanonicalLanguageNamesAtEveryExtensionBoundary() {
        assertThat(ScriptExecutor.requireCanonicalLanguage("custom-script")).isEqualTo("custom-script");

        assertThatThrownBy(() -> ScriptExecutor.requireCanonicalLanguage(" \t "))
            .isInstanceOf(CompileFlowException.ConfigurationException.class)
            .hasMessageContaining("must not be blank");
        assertThatThrownBy(() -> ScriptExecutor.requireCanonicalLanguage("Custom-Script"))
            .isInstanceOf(CompileFlowException.ConfigurationException.class)
            .hasMessageContaining("lowercase kebab-case");
        assertThatThrownBy(() -> ScriptExecutor.requireCanonicalLanguage("x".repeat(257)))
            .isInstanceOf(CompileFlowException.ConfigurationException.class)
            .hasMessageContaining("must not exceed 256 characters");
    }

    @Test
    void scriptProgramIdentityRejectsSurroundingWhitespace() {
        assertThatThrownBy(() -> new ScriptProgramSpec("java", "return value;",
                List.of(new ScriptProgramSpec.Input(" value ", "java.lang.String")), null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("name must not contain surrounding whitespace");
        assertThatThrownBy(() -> new ScriptProgramSpec("java", "return value;", List.of(), " "))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("expectedOutputType must not be blank");
    }

    @Test
    void scriptProgramRequiresUniqueInputNamesIndependentlyOfLanguage() {
        for (String language : List.of("java", "mvel", "qlexpress", "custom-script")) {
            var first = new ScriptProgramSpec.Input("value", "java.lang.String");
            for (var duplicate : List.of(first, new ScriptProgramSpec.Input("value", "java.lang.Integer"))) {
                assertThatThrownBy(() -> new ScriptProgramSpec(language, "value", List.of(first, duplicate), null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("Script input names must be unique: value");
            }
            var second = new ScriptProgramSpec.Input("other", "java.lang.String");
            var spec = new ScriptProgramSpec(language, "value", List.of(first, second), null);
            assertThat(spec.inputs()).containsExactly(first, second);
        }
    }

    @Test
    void scriptDiagnosticsRedactSourceWithoutChangingSpecEquality() {
        var first = new ScriptProgramSpec("java", "return \"private-source\";", List.of(), "java.lang.String");
        var second = new ScriptProgramSpec("java", "return \"other-source\";", List.of(), "java.lang.String");
        assertThat(first.toString()).contains("source=<redacted>").doesNotContain("private-source");
        assertThat(first.toString()).isEqualTo(second.toString());
        assertThat(first).isNotEqualTo(second);
        assertThat(first.source()).isEqualTo("return \"private-source\";");
    }

    @Test
    void scriptProgramRejectsNonCanonicalUnicode() {
        assertThatThrownBy(() -> new ScriptProgramSpec("java", "\uD800", List.of(), null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("source must be valid Unicode");
        assertThatThrownBy(() -> new ScriptProgramSpec("java", ("" + (char) 0x00a0), List.of(), null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("source must not be blank");
        assertThatThrownBy(() -> new ScriptProgramSpec("java", "return value;",
                List.of(new ScriptProgramSpec.Input(("val" + (char) 0x202e + "ue"), "java.lang.String")), null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("name must not contain control characters or Unicode format characters");
    }
}
