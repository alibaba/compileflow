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
package com.alibaba.compileflow.script.mvel;

import com.alibaba.compileflow.engine.spi.script.ScriptException;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the supported expression grammar without resolving host types or invoking MVEL.
 */
final class MvelExpression {
    private static final Pattern TOKEN = Pattern.compile(
            "\\p{javaJavaIdentifierStart}[\\p{javaJavaIdentifierPart}&&[^\\p{javaIdentifierIgnorable}]]*|"
            + "[0-9]+(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?|"
            + "\"(?:[^\"\\\\\\r\\n]++|\\\\[\"'\\\\nrt])*+\"|'(?:[^'\\\\\\r\\n]++|\\\\[\"'\\\\nrt])*+'|"
            + "==|!=|<=|>=|&&|\\|\\||\\+\\+|--|[+*/%<>()\\[\\].,:?!;-]");
    private static final Set<String> BINARY =
            Set.of("+", "-", "*", "/", "%", "==", "!=", "<", "<=", ">", ">=", "&&", "||", "contains");
    private static final int MAX_DEPTH = 128;
    private final Matcher matcher;
    private final String source;
    private final Map<String, String> inputs = new HashMap<>();
    private final Map<String, String> referenced = new LinkedHashMap<>();
    private final StringBuilder expression = new StringBuilder();
    private final ScriptException.Kind failureKind;
    private String token;
    private int position;

    record Prepared(String source, Map<String, String> bindings) {}

    private MvelExpression(ScriptProgramSpec spec, ScriptException.Kind failureKind) {
        this.failureKind = failureKind;
        source = spec.source();
        matcher = TOKEN.matcher(source);
        List<ScriptProgramSpec.Input> signature = spec.inputs();
        for (int index = 0; index < signature.size(); index++) {
            inputs.put(signature.get(index).name(), "__cfInput" + index);
        }
        advance();
    }

    static Prepared prepare(ScriptProgramSpec spec, ScriptException.Kind failureKind) {
        if (spec == null || !"mvel".equals(spec.language())) {
            throw new ScriptException(failureKind, "MVEL requires a program in language 'mvel'");
        }
        MvelExpression parser = new MvelExpression(spec, failureKind);
        parser.expression(0);
        if (";".equals(parser.token)) {
            parser.advance();
        }
        if (!parser.token.isEmpty()) {
            throw parser.invalid();
        }
        return new Prepared(parser.expression.toString(), Map.copyOf(parser.referenced));
    }

    // MVEL applies precedence to the emitted operator sequence. This pass checks operand boundaries.
    private void expression(int depth) {
        operand(depth);
        while (BINARY.contains(token)) {
            expression.append(' ').append(token).append(' ');
            advance();
            operand(depth);
        }
        if (take("?")) {
            expression(depth + 1);
            require(":");
            expression(depth + 1);
        }
    }

    private void operand(int depth) {
        if (depth > MAX_DEPTH) {
            throw new ScriptException(failureKind, "MVEL expression nesting exceeds " + MAX_DEPTH);
        }
        if ("!".equals(token) || "-".equals(token)) {
            boolean minus = "-".equals(token);
            expression.append('(').append(token);
            advance();
            if (minus && isNumber()) {
                number(true);
            } else {
                operand(depth + 1);
            }
            expression.append(')');
        } else if (take("(")) {
            expression(depth + 1);
            require(")");
        } else if (isNumber()) {
            number(false);
        } else if (isLiteral()) {
            expression.append(token);
            advance();
        } else {
            String alias = inputs.get(token);
            if (alias == null) {
                throw invalid();
            }
            referenced.put(token, alias);
            expression.append(alias);
            advance();
        }
        while (true) {
            if (take(".")) {
                if (token.isEmpty() || !Character.isJavaIdentifierStart(token.codePointAt(0))) {
                    throw invalid();
                }
                expression.append(token);
                advance();
                if (take("(") && !take(")")) {
                    do {
                        expression(depth + 1);
                    } while (take(","));
                    require(")");
                }
            } else if (take("[")) {
                expression(depth + 1);
                require("]");
            } else {
                return;
            }
        }
    }

    private boolean isNumber() {
        return !token.isEmpty() && Character.isDigit(token.charAt(0));
    }

    private void number(boolean negative) {
        // MVEL treats a leading zero followed by anything but a decimal point as an octal prefix.
        if (token.length() > 1 && token.charAt(0) == '0' && token.charAt(1) != '.') {
            throw invalid();
        }
        if (token.indexOf('.') < 0 && token.indexOf('e') < 0 && token.indexOf('E') < 0) {
            try {
                Long.parseLong(negative ? "-" + token : token);
            } catch (NumberFormatException outOfRange) {
                throw invalid();
            }
        }
        expression.append(token);
        advance();
    }

    private boolean isLiteral() {
        if (token.isEmpty()) {
            return false;
        }
        char first = token.charAt(0);
        return first == '"' || first == '\'' || "null".equals(token) || "true".equals(token) || "false".equals(token);
    }

    private boolean take(String expected) {
        if (!expected.equals(token)) {
            return false;
        }
        expression.append(expected);
        advance();
        return true;
    }

    private void require(String expected) {
        if (!take(expected)) {
            throw invalid();
        }
    }

    private void advance() {
        while (position < source.length() && Character.isWhitespace(source.charAt(position))) {
            position++;
        }
        if (position == source.length()) {
            token = "";
        } else if (matcher.region(position, source.length()).lookingAt()) {
            token = matcher.group();
            position = matcher.end();
        } else {
            throw invalid();
        }
    }

    private ScriptException invalid() {
        return new ScriptException(failureKind, "Invalid or unsupported MVEL expression near offset " + position);
    }
}
