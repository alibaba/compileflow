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
package com.alibaba.compileflow.engine.core.runtime.action;

import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.core.java.binding.NamedActionMethod;
import com.alibaba.compileflow.engine.core.java.compiler.GeneratedClassCompiler;
import com.alibaba.compileflow.engine.core.semantic.plan.ActionInvocation;
import com.alibaba.compileflow.engine.core.type.DataTypes;
import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Lets javac bind overloads and Java method-invocation conversions in a bounded, owner-scoped cache.
 * No application constructor, initializer, or component resolver runs during preparation.
 *
 * @author yusu
 */
final class JavaActionCompiler {
    private static final String PACKAGE = "com.alibaba.compileflow.generated.action";
    private static final int MAX_BINDINGS = 1_024;
    private final ClassLoader classLoader;
    private final GeneratedClassCompiler compiler;
    private final Cache<Binding, JavaActionProgram> programs;

    JavaActionCompiler(ClassLoader classLoader, GeneratedClassCompiler compiler) {
        this(classLoader, compiler, MAX_BINDINGS);
    }

    JavaActionCompiler(ClassLoader classLoader, GeneratedClassCompiler compiler, int maximumBindings) {
        this.classLoader = Objects.requireNonNull(classLoader, "classLoader");
        this.compiler = Objects.requireNonNull(compiler, "compiler");
        if (maximumBindings <= 0) {
            throw new IllegalArgumentException("maximumBindings must be positive");
        }
        this.programs = CacheBuilder.newBuilder().maximumSize(maximumBindings).build();
    }

    JavaActionProgram bind(ActionInvocation invocation, List<String> targets, List<String> types, String resultType) {
        return bind(invocation, targets, types, resultType, false, false);
    }

    JavaActionProgram bind(ActionInvocation invocation, List<String> targets, List<String> types, String resultType,
            boolean checkCast) {
        return bind(invocation, targets, types, resultType, checkCast, false);
    }

    JavaActionProgram bind(ActionInvocation invocation, List<String> targets, List<String> types, String resultType,
            boolean checkCast, boolean requireObservableBoundary) {
        Binding binding;
        if (invocation instanceof ActionInvocation.ClassMethod classMethod) {
            binding = new Binding(false, classMethod.className(), classMethod.method(), List.copyOf(targets),
                    List.copyOf(types), resultType, checkCast, requireObservableBoundary);
        } else if (invocation instanceof ActionInvocation.Bean component) {
            // Bean identity is resolved on each invocation; it does not affect Java source.
            binding = new Binding(true, component.declaredClass(), component.method(), List.copyOf(targets),
                    List.copyOf(types), resultType, checkCast, requireObservableBoundary);
        } else {
            throw new IllegalArgumentException("Java binding requires a class or bean Action");
        }
        return programs.asMap().computeIfAbsent(binding, this::compile);
    }

    void clear() {
        programs.invalidateAll();
    }

    private JavaActionProgram compile(Binding binding) {
        String name = "Action_" + Sha256.hexDigest(binding.toString().getBytes(StandardCharsets.UTF_8));
        String receiver = binding.component()
                ? "((" + sourceType(binding.className()) + ") component)"
                : "new " + sourceType(binding.className()) + "()";
        NamedActionMethod method = NamedActionMethod.resolve(binding.className(), binding.method(), binding.targets(),
                binding.types(), binding.resultType(), classLoader, true);
        if (binding.requireObservableBoundary()) {
            method.requireObservableBoundary();
        }
        StringBuilder source = new StringBuilder(
                "package " + PACKAGE + ";\n" + method.imports(PACKAGE + '.' + name) + "public final class " + name
                + " implements " + JavaActionProgram.class.getName() + " {\n"
                + "public Object invoke(Object component, Object[] arguments, " + InvocationBoundary.class.getName()
                + " boundary) throws Exception {\n");
        List<String> arguments = new ArrayList<>(binding.types().size());
        for (int index = 0; index < binding.types().size(); index++) {
            arguments.add("argument" + index);
            String type = binding.types().get(index);
            Class<?> raw = DataTypes.getJavaClass(type, classLoader);
            String cast = raw.isPrimitive() ? sourceType(DataTypes.getWrapperClass(raw).getName()) : sourceType(type);
            source
                .append(sourceType(type))
                .append(" argument")
                .append(index)
                .append(" = (")
                .append(cast)
                .append(") arguments[")
                .append(index)
                .append("];\n");
        }
        boolean direct = !method.usesBridge();
        if (direct) {
            source.append("var target = ").append(receiver).append(";\n");
            source.append("boundary.beginInvocation();\n");
        }
        String call = method.call(direct ? "target" : receiver, arguments, "boundary");
        if (binding.resultType() == null) {
            source
                .append("Object result = ")
                .append(JavaActionProgram.class.getName())
                .append(".capture(() -> ")
                .append(call)
                .append(");\n");
            if (direct) {
                source.append("boundary.invocationReturned();\n");
            }
            source.append("return result;\n");
        } else {
            String target = sourceType(binding.resultType());
            source.append(target).append(" result = ");
            if (binding.checkCast()) {
                source.append('(').append(target).append(") ");
            }
            source.append(direct ? "boundary.returnedValue(" + call + ")" : call).append(";\nreturn result;\n");
        }
        source.append("}\n").append(method.declarations()).append("}\n");
        try {
            return compiler
                .compile(PACKAGE + '.' + name, source.toString(), classLoader)
                .asSubclass(JavaActionProgram.class)
                .getConstructor()
                .newInstance();
        } catch (CompileFlowException failure) {
            throw new CompileFlowException(failure.getErrorCode(),
                    "Cannot bind " + binding.className() + '.' + binding.method() + " with input targets "
                    + binding.targets() + " and types " + binding.types() + ": " + failure.getMessage(), failure);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Cannot instantiate generated Action adapter", failure);
        }
    }

    private String sourceType(String type) {
        return DataTypes.getJavaSourceTypeName(type, classLoader);
    }

    private record Binding(boolean component, String className, String method, List<String> targets, List<String> types,
            String resultType, boolean checkCast, boolean requireObservableBoundary) {}
}
