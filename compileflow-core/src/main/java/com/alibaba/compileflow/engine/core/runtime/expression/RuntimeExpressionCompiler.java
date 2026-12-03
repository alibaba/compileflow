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
package com.alibaba.compileflow.engine.core.runtime.expression;

import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.engine.ProcessIdentifiers;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.core.java.compiler.GeneratedClassCompiler;
import com.alibaba.compileflow.engine.core.java.compiler.JavaSourceCompiler;
import com.alibaba.compileflow.engine.core.java.expression.JavaExpressionSource;
import com.alibaba.compileflow.engine.core.java.expression.JavaValueConversion;
import com.alibaba.compileflow.engine.core.runtime.execution.ConditionSemantics;
import com.alibaba.compileflow.engine.core.type.DataTypes;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Compiles only the typed Java expressions needed by an interpreted Process runtime.
 *
 * @author yusu
 */
public final class RuntimeExpressionCompiler {
    public static final String GENERATOR_VERSION = "compileflow.runtime-expressions/v4";
    private static final String GENERATED_PACKAGE = "com.alibaba.compileflow.generated.expression";
    private final GeneratedClassCompiler classCompiler;

    public RuntimeExpressionCompiler(JavaSourceCompiler javaCompiler, JavaDiagnosticsConfig compilationConfig) {
        this.classCompiler = new GeneratedClassCompiler(Objects.requireNonNull(compilationConfig, "compilationConfig"),
                Objects.requireNonNull(javaCompiler, "javaCompiler"));
    }

    public CompiledExpressionEvaluator compile(String processCode, List<RuntimeExpression> expressions,
            ClassLoader classLoader) {
        String code = ProcessIdentifiers.requireCode(processCode);
        ClassLoader loader = Objects.requireNonNull(classLoader, "classLoader");
        List<RuntimeExpression> unique =
                new ArrayList<>(new LinkedHashSet<>(Objects.requireNonNull(expressions, "expressions")));
        if (unique.isEmpty()) {
            return new CompiledExpressionEvaluator(Map.of(), null);
        }

        String digest = digest(unique);
        String simpleName = "ProcessExpressions_" + digest.substring(0, 16);
        String className = GENERATED_PACKAGE + "." + simpleName;
        Class<? extends RuntimeExpressionProgram> type = classCompiler
            .compile(className, source(simpleName, unique, loader), loader,
                    Map.of("generator-version", GENERATOR_VERSION, "process-code", code, "expression-digest", digest))
            .asSubclass(RuntimeExpressionProgram.class);
        RuntimeExpressionProgram program = instantiate(type);
        Map<RuntimeExpression, Integer> indexes = new LinkedHashMap<>();
        for (int index = 0; index < unique.size(); index++) {
            indexes.put(unique.get(index), index);
        }
        return new CompiledExpressionEvaluator(indexes, program);
    }

    private static RuntimeExpressionProgram instantiate(Class<? extends RuntimeExpressionProgram> type) {
        try {
            return type.getConstructor().newInstance();
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Generated Process expression program could not be instantiated", failure);
        }
    }

    private static String source(String simpleName, List<RuntimeExpression> expressions, ClassLoader classLoader) {
        StringBuilder source = new StringBuilder(4_096 + expressions.size() * 512);
        source.append("package ").append(GENERATED_PACKAGE).append(";\n\n");
        source
            .append("@javax.annotation.processing.Generated(value = \"")
            .append(GENERATOR_VERSION)
            .append("\")\n")
            .append("public final class ")
            .append(simpleName)
            .append(" implements ")
            .append(RuntimeExpressionProgram.class.getName())
            .append(" {\n")
            .append("    @Override\n")
            .append("    public Object evaluate(int expressionIndex, Object[] arguments) throws Exception {\n")
            .append("        return switch (expressionIndex) {\n");
        for (int index = 0; index < expressions.size(); index++) {
            source.append("            case ").append(index).append(" -> ");
            boolean condition = expressions.get(index).kind() == RuntimeExpression.Kind.CONDITION;
            if (condition) {
                source.append(ConditionSemantics.class.getName()).append(".isTrue(");
            }
            if (expressions.get(index).declaredSourceType() != null) {
                source.append("mapped").append(index).append("(arguments)");
            } else {
                source.append("new Expression").append(index).append("(arguments).evaluate()");
            }
            if (condition) {
                source.append(')');
            }
            source.append(";\n");
        }
        source
            .append(
                    "            default -> throw new IllegalArgumentException(\"Unknown expression index: \" + expressionIndex);\n")
            .append("        };\n")
            .append("    }\n\n");
        for (int index = 0; index < expressions.size(); index++) {
            RuntimeExpression expression = expressions.get(index);
            if (expression.declaredSourceType() != null) {
                // Conversion helpers live outside binding frames so a Process variable named
                // "com" or "java" cannot shadow generated package-qualified helper references.
                source
                    .append("    private static ")
                    .append(declaredType(expression.resultType(), classLoader))
                    .append(" mapped")
                    .append(index)
                    .append("(Object[] arguments) throws Exception {\n")
                    .append("        return ")
                    .append(JavaValueConversion.expression(loadType(expression.declaredSourceType(), classLoader),
                            loadType(expression.resultType(), classLoader),
                            "new Expression" + index + "(arguments).evaluate()"))
                    .append(";\n    }\n\n");
            }
            appendExpression(source, index, expression, classLoader);
        }
        removeTrailingBlankLines(source);
        return source.append("}\n").toString();
    }

    private static void removeTrailingBlankLines(StringBuilder source) {
        while (source.length() >= 2 && source.charAt(source.length() - 1) == '\n'
                && source.charAt(source.length() - 2) == '\n') {
            source.setLength(source.length() - 1);
        }
    }

    private static void appendExpression(StringBuilder source, int index, RuntimeExpression expression,
            ClassLoader classLoader) {
        Set<String> bindingNames =
                expression.bindings().stream().map(RuntimeExpression.Binding::name).collect(Collectors.toSet());
        String parameter = "arguments";
        while (bindingNames.contains(parameter)) {
            parameter = '_' + parameter;
        }
        String frame = "Expression" + index;
        String[] fields = new String[expression.bindings().size()];
        source.append("    private static final class ").append(frame).append(" {\n");
        for (int argument = 0; argument < expression.bindings().size(); argument++) {
            RuntimeExpression.Binding binding = expression.bindings().get(argument);
            String field = binding.name();
            if (binding.origin() == RuntimeExpression.Origin.LEXICAL) {
                field = "_cf$binding" + argument;
                while (bindingNames.contains(field)) {
                    field = '_' + field;
                }
            }
            fields[argument] = field;
            source
                .append("        private final ")
                .append(bindingType(binding, classLoader))
                .append(' ')
                .append(field)
                .append(";\n");
        }
        source.append("        private ").append(frame).append("(Object[] ").append(parameter).append(") {\n");
        for (int argument = 0; argument < expression.bindings().size(); argument++) {
            RuntimeExpression.Binding binding = expression.bindings().get(argument);
            Class<?> type = loadType(binding.typeName(), classLoader);
            String castType =
                    type.isPrimitive() ? sourceType(DataTypes.getWrapperClass(type)) : bindingType(binding, classLoader);
            source
                .append("            this.")
                .append(fields[argument])
                .append(" = (")
                .append(castType)
                .append(") ")
                .append(parameter)
                .append('[')
                .append(argument)
                .append("];\n");
        }
        String resultType = declaredType(expression.declaredSourceType() == null
                ? expression.resultType()
                : expression.declaredSourceType(), classLoader);
        source.append("        }\n        private ").append(resultType).append(" evaluate() throws Exception {\n");
        for (int argument = 0; argument < expression.bindings().size(); argument++) {
            RuntimeExpression.Binding binding = expression.bindings().get(argument);
            if (binding.origin() == RuntimeExpression.Origin.LEXICAL) {
                source
                    .append("            ")
                    .append(bindingType(binding, classLoader))
                    .append(' ')
                    .append(binding.name())
                    .append(" = this.")
                    .append(fields[argument])
                    .append(";\n");
            }
        }
        source
            .append("            return ")
            .append(JavaExpressionSource.parenthesized(expression.source()))
            .append(";\n        }\n    }\n\n");
    }

    private static String declaredType(String typeName, ClassLoader classLoader) {
        return DataTypes.getJavaSourceTypeName(typeName, classLoader);
    }

    private static String bindingType(RuntimeExpression.Binding binding, ClassLoader classLoader) {
        return declaredType(binding.typeName(), classLoader);
    }

    private static Class<?> loadType(String typeName, ClassLoader classLoader) {
        return DataTypes.getJavaClass(typeName, classLoader);
    }

    private static String sourceType(Class<?> type) {
        return DataTypes.getJavaSourceTypeName(type);
    }

    private static String digest(List<RuntimeExpression> expressions) {
        StringBuilder canonical = new StringBuilder();
        for (RuntimeExpression expression : expressions) {
            canonical
                .append(expression.kind())
                .append('\u0000')
                .append(expression.source())
                .append('\u0000')
                .append(expression.resultType())
                .append('\u0000')
                .append(expression.declaredSourceType())
                .append('\u0000');
            expression
                .bindings()
                .forEach(binding -> canonical
                    .append(binding.name())
                    .append('\u0000')
                    .append(binding.typeName())
                    .append('\u0000')
                    .append(binding.origin())
                    .append('\u0000'));
        }
        return Sha256.hexDigest(canonical.toString().getBytes(StandardCharsets.UTF_8));
    }
}
