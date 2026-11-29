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
import java.util.ArrayList;
import java.util.List;

/**
 * Small source-formatting primitives shared by Java code generators.
 *
 * @author yusu
 */
final class JavaSourceFormatting {
    private JavaSourceFormatting() {
    }

    static String literal(String value) {
        return JavaSourceLiteral.stringExpression(value);
    }

    static String readableStringExpression(String value, int continuationIndent) {
        final int readableChunkSize = 96;
        if (value.length() <= readableChunkSize) {
            return JavaSourceLiteral.stringExpression(value);
        }
        List<String> chunks = new ArrayList<>();
        for (int from = 0; from < value.length(); ) {
            int to = Math.min(from + readableChunkSize, value.length());
            if (to < value.length() && Character.isHighSurrogate(value.charAt(to - 1))) {
                to--;
            }
            chunks.add(JavaSourceLiteral.stringExpression(value.substring(from, to)));
            from = to;
        }
        String padding = "    ".repeat(continuationIndent);
        if (value.length() <= 16_000) {
            return String.join("\n" + padding + "+ ", chunks);
        }
        StringBuilder expression = new StringBuilder("new StringBuilder(" + value.length() + ")");
        chunks.forEach(chunk -> expression
            .append('\n')
            .append(padding)
            .append(".append(")
            .append(chunk)
            .append(')'));
        return expression.append('\n').append(padding).append(".toString()").toString();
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
