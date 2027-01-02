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
package com.alibaba.compileflow.engine.core.java;

import java.util.Objects;
import java.util.StringJoiner;
import org.apache.commons.text.StringEscapeUtils;

/**
 * Produces Java source expressions for string values without exceeding the
 * class-file UTF-8 limit for one constant.
 *
 * @author yusu
 */
public final class JavaSourceLiteral {
    private static final int MAX_CHARS_PER_LITERAL = 16_000;
    private static final int MAX_ESCAPED_LINE_CHARS = 96;

    private JavaSourceLiteral() {
    }

    /**
     * Returns a Java expression that reconstructs the supplied string exactly.
     *
     * <p>Short values use one readable literal. Long values use non-constant
     * {@link StringBuilder} appends so {@code javac} cannot fold the chunks back
     * into one oversized constant-pool entry.</p>
     *
     * @param value source string
     * @return Java source expression
     */
    public static String stringExpression(String value) {
        return expression(value, "");
    }

    /**
     * Wraps long script literals across source lines at the given indentation.
     *
     * @param value source string
     * @param continuationIndent number of four-space indentation levels
     * @return Java source expression
     */
    public static String readableStringExpression(String value, int continuationIndent) {
        return expression(value, "\n" + "    ".repeat(continuationIndent));
    }

    private static String expression(String source, String lineBreak) {
        Objects.requireNonNull(source, "value");
        if (source.length() <= MAX_CHARS_PER_LITERAL) {
            return literal(source, lineBreak);
        }
        // Let javac fold the display lines of each safe constant. One append per
        // line would make the compiler recurse through the entire fluent chain.
        StringBuilder expression = new StringBuilder(source.length());
        expression.append("new StringBuilder(").append(source.length()).append(')');
        String continuation = lineBreak.isEmpty() ? "" : lineBreak + "    ";
        for (int from = 0; from < source.length(); ) {
            int to = chunkEnd(source, from, MAX_CHARS_PER_LITERAL);
            expression
                .append(lineBreak)
                .append(".append(")
                .append(literal(source.substring(from, to), continuation))
                .append(')');
            from = to;
        }
        return expression.append(lineBreak).append(".toString()").toString();
    }

    private static int chunkEnd(String value, int from, int size) {
        int to = from + Math.min(size, value.length() - from);
        if (to < value.length() && Character.isSurrogatePair(value.charAt(to - 1), value.charAt(to))) {
            to--;
        }
        return to;
    }

    /**
     * Returns one valid Java character literal.
     *
     * <p>A Java string literal and a Java character literal do not have the
     * same delimiter rules: in particular, an apostrophe must be escaped only
     * in the latter. Keeping that rule here prevents callers from accidentally
     * generating an invalid {@code '''} token.</p>
     *
     * @param value source UTF-16 code unit
     * @return Java source character literal
     */
    public static String characterLiteral(char value) {
        String escaped = StringEscapeUtils.escapeJava(String.valueOf(value)).replace("'", "\\'");
        return "'" + escaped + "'";
    }

    private static String literal(String value, String lineBreak) {
        if (lineBreak.isEmpty() || value.isEmpty()) {
            return "\"" + StringEscapeUtils.escapeJava(value) + "\"";
        }
        StringJoiner lines = new StringJoiner("\"" + lineBreak + "+ \"", "\"", "\"");
        for (int from = 0; from < value.length(); ) {
            int to = chunkEnd(value, from, MAX_ESCAPED_LINE_CHARS);
            String escaped = StringEscapeUtils.escapeJava(value.substring(from, to));
            while (escaped.length() > MAX_ESCAPED_LINE_CHARS) {
                to = chunkEnd(value, from, (to - from) / 2);
                escaped = StringEscapeUtils.escapeJava(value.substring(from, to));
            }
            lines.add(escaped);
            from = to;
        }
        return lines.toString();
    }
}
