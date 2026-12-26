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
package com.alibaba.compileflow.engine.core.java.codegen;

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.engine.core.java.compiler.GeneratedClassCompiler;
import org.junit.jupiter.api.Test;

class JavaSourceFormattingTest {
    @Test
    void keepsShortStringsInline() {
        StringBuilder methods = new StringBuilder();

        assertThat(JavaSourceFormatting.stringInitializer(methods, "script", "")).isEqualTo("\"\"");
        assertThat(JavaSourceFormatting.stringInitializer(methods, "script", "return \"ok\";"))
            .isEqualTo("\"return \\\"ok\\\";\"");
        assertThat(methods).isEmpty();
    }

    @Test
    void compilesLargeEscapedStringsWithoutNestedAppends() throws Exception {
        String value =
                "x".repeat(95) + Character.toString(0x1f642) + "x".repeat(70_000) + "流程\"\\\r\n\\u000a".repeat(2_000);
        StringBuilder methods = new StringBuilder();
        String expression = JavaSourceFormatting.stringInitializer(methods, "script", value);
        String source = """
                package com.alibaba.compileflow.generated;
                public final class LargeString {
                %s
                    public static String result() {
                        return %s;
                    }
                }
                """
            .formatted(methods, expression);

        assertThat(source.lines()).allMatch(line -> line.length() <= 120);
        assertThat(source.lines().filter(line -> line.contains(".append(")))
            .hasSizeGreaterThan(1)
            .allMatch(line -> line.strip().equals("source.append("));
        Class<?> generated = new GeneratedClassCompiler()
            .compile("com.alibaba.compileflow.generated.LargeString", source, getClass().getClassLoader());

        assertThat(generated.getMethod("result").invoke(null)).isEqualTo(value);
    }
}
