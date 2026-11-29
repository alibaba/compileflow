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
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class JavaSourceCommentTest {
    @ParameterizedTest(name = "comment boundary {index}")
    @MethodSource("commentText")
    void preservesJavaBoundariesForLineAndBlockComments(String text) throws Exception {
        String comment = JavaSourceComment.safeComment(text);
        String source = """
                package com.alibaba.compileflow.generated.comment;
                public final class CommentBoundary {
                    // %s
                    /* %s */
                    public static int result() { return 42; }
                }
                """
            .formatted(comment, comment);

        Class<?> generated = new GeneratedClassCompiler()
            .compile("com.alibaba.compileflow.generated.comment.CommentBoundary", source, getClass().getClassLoader());

        assertThat(generated.getMethod("result").invoke(null)).isEqualTo(42);
        assertThat(comment.codePoints())
            .noneMatch(codePoint -> Character.isISOControl(codePoint)
                    || Character.getType(codePoint) == Character.FORMAT
                    || Character.getType(codePoint) == Character.LINE_SEPARATOR
                    || Character.getType(codePoint) == Character.PARAGRAPH_SEPARATOR);
    }

    private static Stream<String> commentText() {
        return Stream.of("start\\unit", "start\\u000a", "start\\\\u000a", "start*/boundary", "line\r\nnext\tvalue",
                "invisible" + Character.toString(0) + Character.toString(0x202e),
                "separator" + Character.toString(0x2028) + Character.toString(0x2029) + "end",
                "readable流程" + Character.toString(0x1f642));
    }
}
