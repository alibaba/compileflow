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

import com.alibaba.compileflow.engine.core.java.JavaSourceLiteral;
import java.util.List;

/**
 * Small source-formatting primitives shared by Java code generators.
 *
 * @author yusu
 */
final class JavaSourceFormatting {
    // Limit the number of escaped source lines folded by javac in each append.
    private static final int CHARS_PER_APPEND = 1_024;

    private JavaSourceFormatting() {
    }

    static String literal(String value) {
        return JavaSourceLiteral.stringExpression(value);
    }

    static String stringInitializer(StringBuilder code, String methodName, String value) {
        if (value.length() <= CHARS_PER_APPEND) {
            return JavaSourceLiteral.readableStringExpression(value, 3);
        }
        // javac recursively attributes fluent calls. Keep each append a separate statement.
        line(code, 1, "private static String " + methodName + "() {");
        line(code, 2, "StringBuilder source = new StringBuilder(" + value.length() + ");");
        for (int from = 0; from < value.length(); ) {
            int to = from + Math.min(CHARS_PER_APPEND, value.length() - from);
            if (to < value.length() && Character.isSurrogatePair(value.charAt(to - 1), value.charAt(to))) {
                to--;
            }
            line(code, 2, "source.append(");
            line(code, 3, JavaSourceLiteral.readableStringExpression(value.substring(from, to), 3) + ");");
            from = to;
        }
        line(code, 2, "return source.toString();");
        line(code, 1, "}");
        line(code, 1, "");
        return methodName + "()";
    }

    static void methodDeclaration(StringBuilder code, int indent, String modifiersAndReturnType, String name,
            List<String> parameters, String throwsClause) {
        String head = modifiersAndReturnType + " " + name;
        String tail = ")" + throwsClause + " {";
        String parameterList = String.join(", ", parameters);
        if (head.length() + parameterList.length() + tail.length() + 1 + indent * 4 <= 120) {
            line(code, indent, head + "(" + parameterList + tail);
            return;
        }
        if (parameters.isEmpty() || head.length() + 1 + indent * 4 > 120) {
            line(code, indent, modifiersAndReturnType);
            head = name;
            indent++;
        }
        if (head.length() + parameterList.length() + tail.length() + 1 + indent * 4 <= 120) {
            line(code, indent, head + "(" + parameterList + tail);
            return;
        }
        line(code, indent, head + "(");
        for (int index = 0; index < parameters.size(); index++) {
            line(code, indent + 1, parameters.get(index) + (index + 1 < parameters.size() ? "," : ""));
        }
        line(code, indent, tail);
    }

    static void assignment(StringBuilder code, int indent, String target, String value) {
        String statement = target + " = " + value + ";";
        int firstLineEnd = statement.indexOf('\n');
        int firstLineLength = firstLineEnd < 0 ? statement.length() : firstLineEnd;
        if (firstLineLength + indent * 4 <= 120) {
            line(code, indent, statement);
        } else {
            line(code, indent, target + " =");
            line(code, indent + 1, value + ";");
        }
    }

    static void line(StringBuilder code, int indent, String line) {
        if (!line.isEmpty()) {
            code.append("    ".repeat(indent)).append(line);
        }
        code.append('\n');
    }
}
