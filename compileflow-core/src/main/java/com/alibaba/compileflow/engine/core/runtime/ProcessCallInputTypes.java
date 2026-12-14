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
package com.alibaba.compileflow.engine.core.runtime;

import com.alibaba.compileflow.engine.core.java.compiler.ClassLoaderJavaFileManager;
import com.alibaba.compileflow.engine.core.java.compiler.JavaCompileOptions;
import com.alibaba.compileflow.engine.core.java.compiler.JdkJavaCompiler;
import com.alibaba.compileflow.engine.core.java.expression.JavaExpressionSource;
import com.alibaba.compileflow.engine.core.java.expression.JavaExpressionInspector;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessCallPlan;
import com.alibaba.compileflow.engine.core.semantic.plan.ProcessSemanticPlan;
import com.alibaba.compileflow.engine.core.type.DataTypeException;
import com.alibaba.compileflow.engine.core.type.DataTypes;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.VariableTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreePath;
import com.sun.source.util.Trees;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.lang.model.type.TypeKind;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;

/**
 * Declared Java types available at Process call sites. Owned by the caller runtime, never by
 * the portable semantic plan. No compiler, class loader or syntax tree survives attribution.
 *
 * @author yusu
 */
public final class ProcessCallInputTypes {
    private final Map<String, Map<String, String>> sites;

    private ProcessCallInputTypes(Map<String, Map<String, String>> sites) {
        this.sites = sites;
    }

    public Map<String, String> at(String nodeId) {
        return sites.getOrDefault(nodeId, Map.of());
    }

    /**
     * Resolves single variable reads directly. All other expressions share one attribution pass per
     * runtime, using the caller's visible slots. A var initializer preserves the expression type
     * before the adapter widens arguments to Object (including poly conditional expressions).
     */
    public static ProcessCallInputTypes resolve(ProcessSemanticPlan plan, ClassLoader loader) {
        Map<String, Map<String, String>> sites = new HashMap<>();
        Map<Expression, List<Argument>> expressions = new LinkedHashMap<>();
        for (var node : plan.getNodes().values()) {
            if (!(node.operation() instanceof ProcessCallPlan call)) {
                continue;
            }
            var visible = plan.visibleVariables(node.id());
            Map<String, String> types = new HashMap<>();
            sites.put(node.id(), types);
            for (var input : call.inputs()) {
                String source = input.sourceExpression();
                if (source == null) {
                    continue;
                }
                String name = JavaExpressionInspector.singleVariable(source);
                var variable = name == null ? null : visible.get(name);
                if (variable != null) {
                    types.put(input.target(), variable.typeName());
                } else {
                    var expression = new Expression(source,
                            JavaExpressionInspector.referencedIdentifiers(source, visible.keySet()).stream().map(
                                    visible::get).toList());
                    expressions
                        .computeIfAbsent(expression, ignored -> new ArrayList<>())
                        .add(new Argument(node.id(), input.target()));
                }
            }
        }
        if (!expressions.isEmpty()) {
            attribute(expressions, loader, sites);
        }
        sites.replaceAll((id, types) -> Map.copyOf(types));
        return new ProcessCallInputTypes(Map.copyOf(sites));
    }

    private static void attribute(Map<Expression, List<Argument>> arguments, ClassLoader loader,
            Map<String, Map<String, String>> sites) {
        var compiler = JdkJavaCompiler.systemCompiler();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        Map<URI, Source> sources = new LinkedHashMap<>();
        for (var expression : arguments.keySet()) {
            Source source = new Source(sources.size(), expression, loader);
            sources.put(source.toUri(), source);
        }
        try (var files = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            JavacTask task = (JavacTask) compiler.getTask(null, new ClassLoaderJavaFileManager(files, loader),
                    diagnostics, List.of("--release", JavaCompileOptions.JAVA_RELEASE, "-proc:none"), null,
                    sources.values());
            Map<Expression, TreePath> values = new LinkedHashMap<>();
            for (var unit : task.parse()) {
                if (unit.getTypeDecls().size() == 1 && unit.getTypeDecls().get(0) instanceof ClassTree owner
                        && !owner.getMembers().isEmpty()
                        && owner.getMembers().get(owner.getMembers().size() - 1) instanceof MethodTree method
                        && method.getBody() != null && method.getBody().getStatements().size() == 1
                        && method.getBody().getStatements().get(0) instanceof VariableTree result) {
                    // The declaration projects captured wildcards back to denotable types.
                    values.put(sources.get(unit.getSourceFile().toUri()).expression, TreePath.getPath(unit, result));
                }
            }
            task.analyze();
            Trees trees = Trees.instance(task);
            for (var entry : values.entrySet()) {
                var type = trees.getTypeMirror(entry.getValue());
                if (type == null || type.getKind() == TypeKind.NULL || type.getKind() == TypeKind.ERROR) {
                    continue;
                }
                String name = type.toString();
                try {
                    DataTypes.getJavaClass(name, loader);
                    for (Argument argument : arguments.get(entry.getKey())) {
                        sites.get(argument.nodeId()).put(argument.target(), name);
                    }
                } catch (DataTypeException.UnsupportedTypeException unresolved) {
                    // Captures, anonymous and intersection types may have no Process type spelling.
                    // The executable expression and value conversion still check these at runtime.
                }
            }
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot analyze Process call input types", failure);
        }
    }

    private record Expression(String source, List<ProcessSemanticPlan.VisibleVariable> bindings) {}

    private record Argument(String nodeId, String target) {}

    private static final class Source extends SimpleJavaFileObject {
        private final Expression expression;
        private final String text;

        Source(int index, Expression expression, ClassLoader loader) {
            super(URI.create("string:///_CfCall" + index + ".java"), Kind.SOURCE);
            this.expression = expression;
            var source = new StringBuilder("final class _CfCall").append(index).append(" {\n");
            for (var binding : expression.bindings()) {
                source
                    .append(DataTypes.getJavaSourceTypeName(binding.typeName(), loader))
                    .append(' ')
                    .append(binding.name())
                    .append(";\n");
            }
            text = source
                .append("void _cf$read() throws Throwable { var _cf$value = ")
                .append(JavaExpressionSource.parenthesized(expression.source()))
                .append("; }\n}")
                .toString();
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return text;
        }
    }
}
