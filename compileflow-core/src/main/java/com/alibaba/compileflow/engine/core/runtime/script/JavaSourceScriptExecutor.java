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
package com.alibaba.compileflow.engine.core.runtime.script;

import com.alibaba.compileflow.common.codec.CanonicalEncoding;
import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.engine.core.java.JavaNames;
import com.alibaba.compileflow.engine.core.type.DataTypeException;
import com.alibaba.compileflow.engine.core.type.DataTypes;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptException;
import com.alibaba.compileflow.engine.spi.script.ScriptExecutor;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import com.sun.source.tree.ClassTree;
import com.sun.source.tree.CompilationUnitTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.SourcePositions;
import com.sun.source.util.Trees;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.stream.Collectors;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;

/**
 * Trusted in-process Java method-body executor for definition-owned Script actions.
 *
 * <p>This executor intentionally is not a sandbox. Deployments that accept untrusted source must
 * execute it through an isolated runner with operating-system or container boundaries. The local
 * provider targets Java 17, exposes only explicitly declared inputs, and compiles without a
 * process-specific application class loader. Compiled bytecode is owned by the Process runtime
 * that requested it, rather than by this provider.
 *
 * <p>Declared inputs are borrowed by reference. Script source must only read them and their reachable
 * objects; changes to Process state must be returned for the declared Action output mapping.
 *
 * @author yusu
 */
@ExtensionRealization(priority = Integer.MIN_VALUE)
public final class JavaSourceScriptExecutor implements ScriptExecutor {
    private static final String LANGUAGE = "java";
    private static final String PACKAGE = "com.alibaba.compileflow.engine.core.runtime.script.generated";

    @Override
    public String language() {
        return LANGUAGE;
    }

    @Override
    public void validate(ScriptProgramSpec spec) {
        compileProgram(spec, ScriptException.Kind.INVALID_SOURCE);
    }

    @Override
    public ScriptProgram compile(ScriptProgramSpec spec) {
        CompiledClass compiled = compileProgram(spec, ScriptException.Kind.COMPILATION_FAILED);
        try {
            ClassLoader loader =
                    new ByteArrayClassLoader(JavaSourceScriptExecutor.class.getClassLoader(), compiled.classes());
            Class<?> type = Class.forName(compiled.binaryName(), false, loader);
            Method executeMethod = type.getDeclaredMethod("execute", Map.class);
            MethodHandle execute =
                    MethodHandles
                .publicLookup()
                .unreflect(executeMethod)
                .asType(MethodType.methodType(Object.class, Map.class));
            return new CompiledJavaProgram(execute);
        } catch (ReflectiveOperationException failure) {
            throw new ScriptException(ScriptException.Kind.COMPILATION_FAILED, "Java code preparation failed", failure);
        }
    }

    @Override
    public Object evaluate(ScriptProgram script, Map<String, ?> context) {
        if (!(script instanceof CompiledJavaProgram program)) {
            throw new ScriptException(ScriptException.Kind.EVALUATION_FAILED,
                    "Script program was not created by the Java source script executor");
        }
        Objects.requireNonNull(context, "context");
        try {
            return (Object) program.execute().invokeExact(context);
        } catch (ScriptException classified) {
            throw classified;
        } catch (CancellationException cancelled) {
            throw new ScriptException(ScriptException.Kind.CANCELLED, "Java code evaluation was cancelled", cancelled);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new ScriptException(ScriptException.Kind.CANCELLED, "Java code evaluation was interrupted",
                    interrupted);
        } catch (Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new ScriptException(ScriptException.Kind.EVALUATION_FAILED, "Java code evaluation failed", failure);
        }
    }

    private CompiledClass compileProgram(ScriptProgramSpec spec, ScriptException.Kind failureKind) {
        Objects.requireNonNull(spec, "spec");
        if (!LANGUAGE.equals(spec.language())) {
            throw new ScriptException(failureKind,
                    "Java source script executor only compiles language 'java', not '" + spec.language() + "'");
        }
        return compile(spec, failureKind);
    }

    private static CompiledClass compile(ScriptProgramSpec spec, ScriptException.Kind failureKind) {
        validateInputs(spec, failureKind);
        String simpleName = "CfJavaCode_" + digest(spec);
        String binaryName = PACKAGE + '.' + simpleName;
        GeneratedSource source;
        try {
            source = new GeneratedSource(binaryName, renderSource(simpleName, spec));
        } catch (DataTypeException invalidType) {
            throw new ScriptException(failureKind,
                    "Java code declarations must use Java 17 platform types: " + invalidType.getMessage(), invalidType);
        }
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new ScriptException(ScriptException.Kind.COMPILATION_FAILED,
                    "Java code execution requires a Java runtime with the jdk.compiler module");
        }
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager standard =
                compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            // --release selects the Java 17 platform API. Clearing CLASS_PATH also prevents
            // definition-owned code from accidentally binding to the embedding application's jars.
            standard.setLocationFromPaths(StandardLocation.CLASS_PATH, List.<Path>of());
            MemoryFileManager files = new MemoryFileManager(standard);
            JavacTask task = (JavacTask) compiler.getTask(null, files, diagnostics,
                    List.of("--release", "17", "-encoding", "UTF-8", "-proc:none"), null, List.of(source));
            List<CompilationUnitTree> units = new ArrayList<>();
            task.parse().forEach(units::add);
            requireNoErrors(diagnostics, failureKind, spec);
            requireMethodBody(units, task, source, simpleName, failureKind);
            task.analyze();
            requireNoErrors(diagnostics, failureKind, spec);
            task.generate();
            requireNoErrors(diagnostics, failureKind, spec);
            return new CompiledClass(binaryName, files.classes());
        } catch (ScriptException classified) {
            throw classified;
        } catch (IOException failure) {
            throw new ScriptException(failureKind, "Java code compilation failed", failure);
        }
    }

    private static void requireNoErrors(DiagnosticCollector<JavaFileObject> diagnostics,
            ScriptException.Kind failureKind, ScriptProgramSpec spec) {
        if (diagnostics
            .getDiagnostics()
            .stream()
            .anyMatch(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR)) {
            throw compilationFailure(diagnostics, failureKind, userSourceStartLine(spec));
        }
    }

    private static void requireMethodBody(List<CompilationUnitTree> units, JavacTask task, GeneratedSource source,
            String simpleName, ScriptException.Kind failureKind) {
        if (units.size() != 1 || units.get(0).getTypeDecls().size() != 1
                || !(units.get(0).getTypeDecls().get(0) instanceof ClassTree type)
                || !type.getSimpleName().contentEquals(simpleName) || type.getMembers().size() != 2
                || !(type.getMembers().get(0) instanceof MethodTree execute)
                || !execute.getName().contentEquals("execute") || execute.getBody() == null
                || !(type.getMembers().get(1) instanceof MethodTree helper)
                || !helper.getName().contentEquals("requireInput")) {
            throw invalidMethodBody(failureKind);
        }
        CompilationUnitTree unit = units.get(0);
        SourcePositions positions = Trees.instance(task).getSourcePositions();
        if (positions.getStartPosition(unit, execute.getBody()) != source.rendered.executeBodyStart()
                || positions.getEndPosition(unit, execute.getBody()) != source.rendered.executeBodyEnd()) {
            throw invalidMethodBody(failureKind);
        }
    }

    private static ScriptException invalidMethodBody(ScriptException.Kind failureKind) {
        return new ScriptException(failureKind, "Java script source must remain inside its declared method body");
    }

    private static void validateInputs(ScriptProgramSpec spec, ScriptException.Kind failureKind) {
        for (ScriptProgramSpec.Input input : spec.inputs()) {
            if (!JavaNames.isIdentifier(input.name())) {
                throw new ScriptException(failureKind,
                        "Java code input name is not a valid Java identifier: " + input.name());
            }
        }
    }

    private static RenderedSource renderSource(String simpleName, ScriptProgramSpec spec) {
        Set<String> inputNames = spec
            .inputs()
            .stream()
            .map(ScriptProgramSpec.Input::name)
            .collect(Collectors.toSet());
        // The generated class name already incorporates the source and the full signature.
        // Keep the implementation binding out of ordinary script names, including locals
        // and lambda parameters. Retain the single Map argument even for wide input lists.
        String contextParameter = simpleName + "$bindings";
        while (inputNames.contains(contextParameter) || spec.source().contains(contextParameter)) {
            contextParameter = '_' + contextParameter;
        }
        StringBuilder source = new StringBuilder();
        source.append("package ").append(PACKAGE).append(";\n\n");
        source.append("import java.math.*;\n");
        source.append("import java.time.*;\n");
        source.append("import java.util.*;\n\n");
        source.append("public final class ").append(simpleName).append(" {\n");
        source
            .append("    public static ")
            .append(spec.expectedOutputType() == null ? "Object" : sourceType(spec.expectedOutputType()))
            .append(" execute(Map<String, Object> ")
            .append(contextParameter)
            .append(") throws Exception {\n");
        int executeBodyStart = source.length() - 2;
        for (ScriptProgramSpec.Input input : spec.inputs()) {
            source.append("        ").append(inputDeclaration(input, contextParameter)).append("\n");
        }
        // Preserve authored characters and text-block indentation; terminate any trailing line comment.
        source.append(spec.source()).append('\n');
        int executeBodyEnd = source.length() + 5;
        source.append("    }\n\n");
        source.append("    private static Object requireInput(Map<String, Object> input, String name) {\n");
        source.append("        if (!input.containsKey(name)) {\n");
        source.append("            throw new IllegalArgumentException(\"Missing script input: \" + name);\n");
        source.append("        }\n");
        source.append("        return input.get(name);\n");
        source.append("    }\n");
        source.append("}\n");
        return new RenderedSource(source.toString(), executeBodyStart, executeBodyEnd);
    }

    private static long userSourceStartLine(ScriptProgramSpec spec) {
        // package/imports/class/method occupy eight lines before declarations; each input is one line.
        return 9L + spec.inputs().size();
    }

    private static String inputDeclaration(ScriptProgramSpec.Input input, String contextParameter) {
        String value = "requireInput(" + contextParameter + ", " + stringLiteral(input.name()) + ")";
        String type = sourceType(input.declaredType());
        return switch (type) {
            case "byte" -> "byte " + input.name() + " = ((Number) " + value + ").byteValue();";
            case "short" -> "short " + input.name() + " = ((Number) " + value + ").shortValue();";
            case "int" -> "int " + input.name() + " = ((Number) " + value + ").intValue();";
            case "long" -> "long " + input.name() + " = ((Number) " + value + ").longValue();";
            case "float" -> "float " + input.name() + " = ((Number) " + value + ").floatValue();";
            case "double" -> "double " + input.name() + " = ((Number) " + value + ").doubleValue();";
            case "boolean" -> "boolean " + input.name() + " = ((Boolean) " + value + ").booleanValue();";
            case "char" -> "char " + input.name() + " = ((Character) " + value + ").charValue();";
            default -> type + " " + input.name() + " = (" + type + ") " + value + ";";
        };
    }

    private static String sourceType(String type) {
        return DataTypes.getJavaSourceTypeName(type, ClassLoader.getPlatformClassLoader());
    }

    private static ScriptException compilationFailure(DiagnosticCollector<JavaFileObject> diagnostics,
            ScriptException.Kind failureKind, long userSourceStartLine) {
        List<String> errors = new ArrayList<>();
        for (Diagnostic<? extends JavaFileObject> diagnostic : diagnostics.getDiagnostics()) {
            if (diagnostic.getKind() == Diagnostic.Kind.ERROR) {
                long userLine = Math.max(1, diagnostic.getLineNumber() - userSourceStartLine + 1L);
                errors.add(
                        "line " + userLine + ':' + diagnostic.getColumnNumber() + ' ' + diagnostic.getMessage(
                                Locale.ROOT));
            }
        }
        String detail = errors.isEmpty() ? "Java code compilation failed" : String.join("\n", errors);
        return new ScriptException(failureKind, detail);
    }

    private static String digest(ScriptProgramSpec spec) {
        StringBuilder identity = new StringBuilder();
        CanonicalEncoding.append(identity, "format", "compileflow-java-script-v1");
        CanonicalEncoding.append(identity, "language", spec.language());
        CanonicalEncoding.append(identity, "source", spec.source());
        CanonicalEncoding.append(identity, "inputs.size", Integer.toString(spec.inputs().size()));
        for (ScriptProgramSpec.Input input : spec.inputs()) {
            CanonicalEncoding.append(identity, "input.name", input.name());
            CanonicalEncoding.append(identity, "input.type", input.declaredType());
        }
        CanonicalEncoding.append(identity, "output.type", spec.expectedOutputType());
        return Sha256
            .hexDigest(UnicodeText.encodeUtf8(identity.toString(), "Script program identity"))
            .substring(0, 24);
    }

    private static String stringLiteral(String value) {
        StringBuilder literal = new StringBuilder(value.length() + 2).append('"');
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            switch (character) {
                case '\\' -> literal.append("\\\\");
                case '"' -> literal.append("\\\"");
                case '\n' -> literal.append("\\n");
                case '\r' -> literal.append("\\r");
                case '\t' -> literal.append("\\t");
                default -> literal.append(character);
            }
        }
        return literal.append('"').toString();
    }

    private record CompiledJavaProgram(MethodHandle execute) implements ScriptProgram {
        @Override
        public String language() {
            return LANGUAGE;
        }
    }

    private record CompiledClass(String binaryName, Map<String, byte[]> classes) {}

    private record RenderedSource(String text, int executeBodyStart, int executeBodyEnd) {}

    private static final class GeneratedSource extends SimpleJavaFileObject {
        private final RenderedSource rendered;

        private GeneratedSource(String binaryName, RenderedSource rendered) {
            super(URI.create("mem:///" + binaryName.replace('.', '/') + Kind.SOURCE.extension), Kind.SOURCE);
            this.rendered = rendered;
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return rendered.text();
        }
    }

    private static final class MemoryFileManager extends ForwardingJavaFileManager<StandardJavaFileManager> {
        private final Map<String, ByteCode> outputs = new LinkedHashMap<>();

        private MemoryFileManager(StandardJavaFileManager delegate) {
            super(delegate);
        }

        @Override
        public JavaFileObject getJavaFileForOutput(Location location, String className, JavaFileObject.Kind kind,
                FileObject sibling) {
            ByteCode output = new ByteCode(className, kind);
            outputs.put(className, output);
            return output;
        }

        private Map<String, byte[]> classes() {
            Map<String, byte[]> classes = new LinkedHashMap<>();
            outputs.forEach((name, value) -> classes.put(name, value.bytes()));
            return Map.copyOf(classes);
        }
    }

    private static final class ByteCode extends SimpleJavaFileObject {
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        private ByteCode(String binaryName, Kind kind) {
            super(URI.create("mem:///" + binaryName.replace('.', '/') + kind.extension), kind);
        }

        @Override
        public OutputStream openOutputStream() {
            return bytes;
        }

        private byte[] bytes() {
            return bytes.toByteArray();
        }
    }

    private static final class ByteArrayClassLoader extends ClassLoader {
        private final Map<String, byte[]> classes;

        private ByteArrayClassLoader(ClassLoader parent, Map<String, byte[]> classes) {
            super(parent);
            this.classes = new HashMap<>(classes);
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] bytes = classes.get(name);
            if (bytes == null) {
                throw new ClassNotFoundException(name);
            }
            Class<?> defined = defineClass(name, bytes, 0, bytes.length);
            classes.remove(name);
            return defined;
        }
    }
}
