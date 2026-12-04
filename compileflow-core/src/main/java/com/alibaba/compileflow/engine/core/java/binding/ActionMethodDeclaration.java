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
package com.alibaba.compileflow.engine.core.java.binding;

import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.core.java.compiler.ClassLoaderJavaFileManager;
import com.alibaba.compileflow.engine.core.java.compiler.JdkJavaCompiler;
import com.alibaba.compileflow.engine.core.type.DataTypes;
import com.sun.source.util.JavacTask;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import javax.lang.model.element.Element;
import javax.lang.model.element.ExecutableElement;
import javax.lang.model.element.Modifier;
import javax.lang.model.element.TypeElement;
import javax.lang.model.type.ArrayType;
import javax.lang.model.type.DeclaredType;
import javax.lang.model.type.ExecutableType;
import javax.lang.model.type.TypeMirror;
import javax.lang.model.type.WildcardType;
import javax.lang.model.util.ElementFilter;
import javax.lang.model.util.Elements;
import javax.lang.model.util.Types;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Detached source signatures, as seen by javac on a declared receiver.
 */
record ActionMethodDeclaration(String name, List<String> names, boolean namesPresent, boolean varargs,
        List<String> parameters, List<String> erasedParameters, List<String> memberErasures, String result,
        String erasedResult, boolean resultVisible, boolean signatureVisible, String typeParameters,
        String typeArguments, String throwsClause) {
    private static final ClassValue<ConcurrentMap<String, List<ActionMethodDeclaration>>> DECLARATIONS =
            new ClassValue<>() {
        @Override
        protected ConcurrentMap<String, List<ActionMethodDeclaration>> computeValue(Class<?> receiver) {
            return new ConcurrentHashMap<>();
        }
    };

    /**
     * A single ordinary declaration can call the receiver directly in the recorded parameter
     * order. Let javac handle all inheritance conflicts, overloads, bridges, generics and varargs.
     */
    static List<String> directParameterNames(Class<?> receiver, String name) {
        BinaryMethods methods = BINARY_METHODS.get(receiver);
        List<BinaryMethod> declarations = methods.named(name);
        if (declarations.size() != 1 || !declarations.get(0).direct() || !methods.completeHierarchy()
                || methods.inheritedNames().contains(name)) {
            return null;
        }
        return declarations.get(0).names();
    }

    static List<ActionMethodDeclaration> find(Class<?> receiver, String name) {
        // Keep only actual methods, so invalid process definitions cannot populate the cache.
        List<ActionMethodDeclaration> found = DECLARATIONS
            .get(receiver)
            .computeIfAbsent(name, key -> {
                List<ActionMethodDeclaration> methods = read(receiver, key);
                return methods.isEmpty() ? null : methods;
            });
        return found == null ? List.of() : found;
    }

    private static List<ActionMethodDeclaration> read(Class<?> receiver, String name) {
        ClassLoader loader = receiver.getClassLoader();
        if (loader == null) {
            loader = ClassLoader.getPlatformClassLoader();
        }
        var compiler = JdkJavaCompiler.systemCompiler();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var standard = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8);
                var files = new ClassLoaderJavaFileManager(standard, loader)) {
            var compilation = compiler.getTask(null, files, diagnostics, List.of("-proc:none"), null, List.of());
            if (!(compilation instanceof JavacTask task)) {
                throw new CompileFlowException.ConfigurationException(ErrorCode.CF_CONFIG_001,
                        "Named Java actions require javac language-model support from the jdk.compiler module");
            }
            Elements elements = task.getElements();
            Types types = task.getTypes();
            TypeElement owner = elements.getTypeElement(receiver.getCanonicalName());
            if (owner == null) {
                throw new IllegalArgumentException(
                        "Cannot inspect " + receiver.getName() + "." + name
                        + ". Expose its class bytes and compile the declared class or interface with -parameters");
            }
            // getAllMembers applies Java inheritance and overriding rules without linking unrelated signatures.
            DeclaredType site = (DeclaredType) types.erasure(owner.asType());
            record Signature(List<String> erasedParameters, List<String> names) {}
            record Member(ActionMethodDeclaration declaration, TypeMirror result) {}
            Map<Signature, Member> members = new LinkedHashMap<>();
            for (ExecutableElement method : ElementFilter.methodsIn(elements.getAllMembers(owner))) {
                if (method.getSimpleName().contentEquals(name) && method.getModifiers().contains(Modifier.PUBLIC)) {
                    ExecutableType member = (ExecutableType) types.asMemberOf(site, method);
                    ActionMethodDeclaration declared = declaration(elements, types, member, method, loader);
                    Signature key = new Signature(declared.erasedParameters(), declared.names());
                    // Unrelated superinterfaces can declare the same contract with covariant
                    // generic results. Retain the narrower result before discarding javac's type model.
                    members.merge(key, new Member(declared, member.getReturnType()), (old, next) -> types.isSubtype(next.result(),
                            old.result())
                            ? next
                            : old);
                }
            }
            return members.values().stream().map(Member::declaration).toList();
        } catch (IOException failure) {
            throw new IllegalArgumentException("Cannot read " + receiver.getName() + "." + name, failure);
        }
    }

    private static ActionMethodDeclaration declaration(Elements elements, Types types, ExecutableType member,
            ExecutableElement method, ClassLoader loader) {
        String name = method.getSimpleName().toString();
        ExecutableType declared = (ExecutableType) method.asType();
        List<String> erasures = erasedTypes(types, declared.getParameterTypes());
        String result = types.erasure(member.getReturnType()).toString();
        List<String> names = List.of();
        if (!erasures.isEmpty()) {
            TypeElement owner = (TypeElement) method.getEnclosingElement();
            Class<?> type = DataTypes.getJavaClass(elements.getBinaryName(owner).toString(), loader);
            StringBuilder descriptor = new StringBuilder("(");
            for (TypeMirror parameter : declared.getParameterTypes()) {
                descriptor.append(descriptor(elements, types.erasure(parameter)));
            }
            descriptor.append(')').append(descriptor(elements, types.erasure(declared.getReturnType())));
            String signature = descriptor.toString();
            names = BINARY_METHODS
                .get(type)
                .named(name)
                .stream()
                .filter(binary -> binary.descriptor().equals(signature))
                .findFirst()
                .map(BinaryMethod::names)
                .orElse(List.of());
        }
        List<String> variables = new ArrayList<>();
        List<String> arguments = new ArrayList<>();
        for (var variable : member.getTypeVariables()) {
            String variableName = variable.asElement().getSimpleName().toString();
            String bound = variable.getUpperBound().toString();
            variables.add(variableName + (bound.equals("java.lang.Object") ? "" : " extends " + bound));
            arguments.add(variableName);
        }
        List<String> exceptions = new ArrayList<>();
        for (TypeMirror exception : member.getThrownTypes()) {
            if (visible(exception)) {
                exceptions.add(exception.toString());
            } else {
                // The caller cannot spell this exception. Widen to its first public superclass.
                TypeMirror parent = types.erasure(exception);
                while (!visible(parent)) {
                    parent = types.directSupertypes(parent).get(0);
                }
                exceptions.add(parent.toString());
            }
        }
        return new ActionMethodDeclaration(name, names, names.size() == erasures.size(), method.isVarArgs(),
                member.getParameterTypes().stream().map(Object::toString).toList(), erasures,
                erasedTypes(types, member.getParameterTypes()), member.getReturnType().toString(), result,
                visible(member.getReturnType()),
                        member.getParameterTypes().stream().allMatch(ActionMethodDeclaration::visible)
                && member.getTypeVariables().stream().allMatch(variable -> visible(variable.getUpperBound())),
                variables.isEmpty() ? "" : "<" + String.join(", ", variables) + "> ",
                arguments.isEmpty() ? "" : "<" + String.join(", ", arguments) + ">",
                exceptions.isEmpty() ? "" : " throws " + String.join(", ", exceptions));
    }

    private static boolean visible(TypeMirror type) {
        if (type instanceof javax.lang.model.type.IntersectionType intersection) {
            return intersection.getBounds().stream().allMatch(ActionMethodDeclaration::visible);
        }
        if (type instanceof ArrayType array) {
            return visible(array.getComponentType());
        }
        if (type instanceof WildcardType wildcard) {
            return (wildcard.getExtendsBound() == null || visible(wildcard.getExtendsBound()))
                    && (wildcard.getSuperBound() == null || visible(wildcard.getSuperBound()));
        }
        if (type instanceof DeclaredType declared) {
            for (Element owner = declared.asElement(); owner instanceof TypeElement; owner = owner.getEnclosingElement()) {
                if (!owner.getModifiers().contains(Modifier.PUBLIC)) {
                    return false;
                }
            }
            return visible(declared.getEnclosingType())
                    && declared.getTypeArguments().stream().allMatch(ActionMethodDeclaration::visible);
        }
        return true;
    }

    private static List<String> erasedTypes(Types types, List<? extends TypeMirror> mirrors) {
        return mirrors.stream().map(types::erasure).map(Object::toString).toList();
    }

    private static String descriptor(Elements elements, TypeMirror erased) {
        if (erased instanceof DeclaredType declared) {
            String binary = elements.getBinaryName((TypeElement) declared.asElement()).toString();
            return "L" + binary.replace('.', '/') + ";";
        }
        if (erased instanceof ArrayType array) {
            return "[" + descriptor(elements, array.getComponentType());
        }
        return switch (erased.getKind()) {
            case BOOLEAN -> "Z";
            case BYTE -> "B";
            case CHAR -> "C";
            case DOUBLE -> "D";
            case FLOAT -> "F";
            case INT -> "I";
            case LONG -> "J";
            case SHORT -> "S";
            case VOID -> "V";
            default -> throw new IllegalArgumentException("Not a JVM descriptor type: " + erased);
        };
    }

    String signature() {
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < parameters.size(); i++) {
            parts.add(parameters.get(i) + " " + (namesPresent ? names.get(i) : "<name unavailable>"));
        }
        return name + "(" + String.join(", ", parts) + ")";
    }

    // Only MethodParameters defines the named binding contract. Javac may also recover names
    // from local-variable debug tables or synthesize arg0, neither of which is a declared name.
    private record BinaryMethod(String descriptor, List<String> names, boolean direct) {}

    private record BinaryMethods(Map<String, List<BinaryMethod>> byName, Set<String> inheritedNames,
            boolean completeHierarchy) {
        private static final BinaryMethods UNKNOWN = new BinaryMethods(Map.of(), Set.of(), false);

        List<BinaryMethod> named(String name) {
            return byName.getOrDefault(name, List.of());
        }
    }

    private static final ClassValue<BinaryMethods> BINARY_METHODS = new ClassValue<>() {
        @Override
        protected BinaryMethods computeValue(Class<?> type) {
            Map<String, List<BinaryMethod>> methods = new HashMap<>();
            try (InputStream input = type.getResourceAsStream("/" + type.getName().replace('.', '/') + ".class")) {
                if (input == null) {
                    return BinaryMethods.UNKNOWN;
                }
                new ClassReader(input)
                    .accept(new ClassVisitor(Opcodes.ASM9) {
                        @Override
                        public MethodVisitor visitMethod(int access, String name, String descriptor, String signature,
                                String[] exceptions) {
                            if (name.startsWith("<")) {
                                return null;
                            }
                            List<BinaryMethod> overloads = methods.computeIfAbsent(name, key -> new ArrayList<>());
                            if ((access & Opcodes.ACC_PUBLIC) == 0) {
                                // A non-public ancestor or overload keeps the call on the javac path.
                                overloads.add(new BinaryMethod(descriptor, List.of(), false));
                                return null;
                            }
                            return new MethodVisitor(Opcodes.ASM9) {
                                private final List<String> parameters = new ArrayList<>();

                                @Override
                                public void visitParameter(String parameterName, int flags) {
                                    parameters.add(parameterName);
                                }

                                @Override
                                public void visitEnd() {
                                    boolean namesPresent =
                                            !parameters.contains(null)
                                            && parameters.size() == org.objectweb.asm.Type.getArgumentCount(descriptor);
                                    boolean ordinary =
                                            (access & (Opcodes.ACC_BRIDGE | Opcodes.ACC_SYNTHETIC | Opcodes.ACC_VARARGS)) == 0
                                            && signature == null;
                                    overloads.add(
                                            new BinaryMethod(descriptor,
                                                    namesPresent ? List.copyOf(parameters) : List.of(),
                                                    ordinary && namesPresent));
                                }
                            };
                        }
                    }, ClassReader.SKIP_CODE | ClassReader.SKIP_FRAMES);
                methods.replaceAll((name, overloads) -> List.copyOf(overloads));
                List<Class<?>> parents = new ArrayList<>(List.of(type.getInterfaces()));
                Class<?> superclass = type.isInterface() ? Object.class : type.getSuperclass();
                if (superclass != null) {
                    parents.add(superclass);
                }
                Set<String> inherited = new HashSet<>();
                boolean complete = true;
                for (Class<?> parent : parents) {
                    BinaryMethods ancestor = get(parent);
                    inherited.addAll(ancestor.byName().keySet());
                    inherited.addAll(ancestor.inheritedNames());
                    complete &= ancestor.completeHierarchy();
                }
                return new BinaryMethods(Map.copyOf(methods), Set.copyOf(inherited), complete);
            } catch (IOException unavailable) {
                // Incomplete metadata can never prove that a direct call is unambiguous.
                return BinaryMethods.UNKNOWN;
            }
        }
    };
}
