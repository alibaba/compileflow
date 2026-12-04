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
package com.alibaba.compileflow.engine.tbbpm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.core.java.binding.NamedActionMethod;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.java.compiler.ClassLoaderJavaFileManager;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ApplicationClassLoaderContractTest {
    @TempDir
    Path temporary;

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void multiReleaseConstantsMatchTheSelectedApplicationLoader(ProcessRuntimeMode mode) throws Exception {
        Path jar = jar("multi", Map.of("fixture.Api", api("base")), Map.of("fixture.Api", api("modern")), true);
        validateJar(jar);
        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, getClass().getClassLoader())) {
            assertThat(loader.loadClass("fixture.Api").getField("VALUE").get(null)).isEqualTo("modern");
            assertThat(execute(loader, mode, true)).isEqualTo("modern");
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void applicationJarsDoNotRequirePackageDirectoryEntries(ProcessRuntimeMode mode) throws Exception {
        Path jar = jar("no-directories", Map.of("fixture.Api", api("modern")), Map.of(), false);
        try (URLClassLoader loader = new URLClassLoader(new URL[] {jar.toUri().toURL()}, getClass().getClassLoader())) {
            assertThat(loader.getResource("fixture/")).isNull();
            assertThat(loader.getResource("fixture/package-info.class")).isNull();
            assertThat(loader.loadClass("fixture.Api").getMethod("value").invoke(null)).isEqualTo("modern");
            assertThat(execute(loader, mode, false)).isEqualTo("modern");
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void unrelatedOptionalMethodsDoNotLinkDuringNamedBinding(ProcessRuntimeMode mode) throws Exception {
        Path classes = compileSources("optional",
                Map.of("fixture.Api",
                        """
                        package fixture;
                        public class Api extends Parent {
                            public Missing unusedIntegration(Missing value) { return value; }
                            public Missing copy(Missing first, Missing second) { return first; }
                            public String copy(String other) { return "wrong overload"; }
                            public String direct(String value, String prefix) { return prefix + value; }
                        }
                        """,
                        "fixture.Parent",
                        """
                        package fixture;
                        public class Parent {
                            public String copy(CharSequence arg0) { return "inherited " + arg0; }
                        }
                        """,
                        "fixture.Missing", "package fixture; public class Missing {}"), "17");
        Files.delete(classes.resolve("fixture/Missing.class"));
        String action =
                """
                <action type="class" class="fixture.Api" method="copy">
                  <input value="ok" target="arg0" dataType="String"/>
                  <output target="result" dataType="String"/>
                </action>
                """;
        try (URLClassLoader loader =
                new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader());
                ProcessEngine engine = engine(loader, mode)) {
            assertThat(engine.execute(definition(action, "String"), Map.of()).orElseThrow())
                .containsEntry("result", "inherited ok");
            String direct =
                    """
                    <action type="class" class="fixture.Api" method="direct">
                      <input value="direct-" target="prefix" dataType="String"/>
                      <input value="ok" target="value" dataType="String"/>
                      <output target="result" dataType="String"/>
                    </action>
                    """;
            assertThat(engine.execute(definition(direct, "String"), Map.of()).orElseThrow()).containsEntry("result",
                    "direct-ok");
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void bridgeCanDiscardOrExposeAnInaccessibleReturnType(ProcessRuntimeMode mode) throws Exception {
        Path classes = compileSources("hidden",
                Map.of("fixture.Api",
                        """
                package fixture;
                public class Api {
                    public static int calls;
                    static class Receipt extends java.util.ArrayList<String> {}
                    static class Rejected extends Exception {}
                    public Receipt publish(CharSequence text) throws Rejected {
                        calls++;
                        Receipt result = new Receipt();
                        result.add(text.toString());
                        return result;
                    }
                    public Object publish(String other) { throw new AssertionError("wrong overload"); }
                }
                """),
                "17");
        String action =
                """
                <action type="class" class="fixture.Api" method="publish">
                  <input value="accepted" target="text" dataType="String"/>
                  %s
                </action>
                """;
        try (URLClassLoader loader =
                new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader());
                ProcessEngine engine = engine(loader, mode)) {
            engine.execute(definition(action.formatted(""), "java.util.List"), Map.of()).orElseThrow();
            String output = "<output target=\"result\" dataType=\"java.util.List\"/>";
            assertThat(engine.execute(definition(action.formatted(output), "java.util.List"), Map.of()).orElseThrow())
                .containsEntry("result", List.of("accepted"));
            assertThat(loader.loadClass("fixture.Api").getField("calls").getInt(null)).isEqualTo(2);
        }
    }

    @Test
    void localVariableDebugNamesCannotStandInForMethodParameters() throws Exception {
        Path classes = compileSources("debug", Map.of("fixture.Api", api("unused")), "17", "-g");
        try (URLClassLoader loader =
                new URLClassLoader(new URL[] {classes.toUri().toURL()}, getClass().getClassLoader())) {
            for (String target : List.of("value", "arg0")) {
                assertThatThrownBy(() -> NamedActionMethod.resolve("fixture.Api", "copy", List.of(target),
                        List.of("String"), loader))
                    .hasMessageContaining("-parameters");
            }
        }
    }

    @Test
    void defaultApplicationLoaderSupportsTheSameJarContracts() throws Exception {
        Path multi =
                jar("application-multi", Map.of("fixture.Api", api("base")), Map.of("fixture.Api", api("modern")), true);
        Path noDirectories = jar("application-no-directories", Map.of("fixture.Api", api("modern")), Map.of(), false);
        validateJar(multi);
        assertApplicationProcess(multi, "constant");
        assertApplicationProcess(noDirectories, "method");
    }

    @Test
    void discoveryClasspathCannotOverrideOrExpandTheSelectedLoader() throws Exception {
        Path host = jar("host",
                Map.of("fixture.Api", api("host"), "outside.Hidden",
                        "package outside; public class Hidden { public static final String VALUE = \"hidden\"; }"),
                Map.of(), false);
        Path selected = jar("selected", Map.of("fixture.Api", api("selected")), Map.of(), false);
        Path sourceRoot = temporary.resolve("source-only");
        Path hiddenSource = sourceRoot.resolve("outside/SourceOnly.java");
        Files.createDirectories(hiddenSource.getParent());
        Files.writeString(hiddenSource,
                "package outside; public class SourceOnly { public static final String VALUE = \"source\"; }");

        try (TrackingLoader loader = new TrackingLoader(selected.toUri().toURL());
                StandardJavaFileManager standard =
                ToolProvider.getSystemJavaCompiler().getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8)) {
            standard.setLocationFromPaths(StandardLocation.CLASS_PATH, List.of(host, sourceRoot));
            ClassLoaderJavaFileManager files = new ClassLoaderJavaFileManager(standard, loader);
            assertThat(files.getJavaFileForInput(StandardLocation.CLASS_PATH, "outside.Hidden",
                    JavaFileObject.Kind.CLASS))
                .isNull();
            byte[] expected;
            try (var input = loader.getResourceAsStream("fixture/Api.class")) {
                expected = input.readAllBytes();
            }
            assertThat(
                    classBytes(files.getJavaFileForInput(StandardLocation.CLASS_PATH, "fixture.Api",
                            JavaFileObject.Kind.CLASS)))
                .containsExactly(expected);
            List<JavaFileObject> discovered = new ArrayList<>();
            files.list(StandardLocation.CLASS_PATH, "fixture", Set.of(JavaFileObject.Kind.CLASS), false).forEach(
                    discovered::add);
            assertThat(discovered).hasSize(1);
            assertThat(classBytes(discovered.get(0))).containsExactly(expected);
            assertThat(compiles(files, "fixture.Api.VALUE")).isTrue();
            assertThat(compiles(files, "outside.Hidden.VALUE")).isFalse();
            assertThat(compiles(files, "outside.SourceOnly.VALUE")).isFalse();
            assertThat(loader.closeCount).isZero();
            assertThat(loader.loadClass("fixture.Api").getField("VALUE").get(null)).isEqualTo("selected");
        }
    }

    private static String execute(ClassLoader loader, ProcessRuntimeMode mode, boolean constant) {
        try (ProcessEngine engine = engine(loader, mode)) {
            return (String) engine.execute(definition(constant), Map.of()).orElseThrow().get("result");
        }
    }

    private static ProcessEngine engine(ClassLoader loader, ProcessRuntimeMode mode) {
        return ProcessEngineFactory.create(ProcessEngineConfig
            .builder()
            .classLoader(loader)
            .runtimeMode(mode)
            // This fixture verifies class loading, not the production runtime-load timeout.
            .runtimeLoadTimeout(Duration.ofSeconds(30))
            .build());
    }

    private static ProcessDefinition definition(boolean constant) {
        String action = constant
                ? """
                  <action type="class" class="fixture.Api" method="copy">
                    <input source="fixture.Api.VALUE" target="value" dataType="String"/>
                    <output target="result" dataType="String"/>
                  </action>
                  """
                : """
                  <action type="class" class="fixture.Api" method="value">
                    <output target="result" dataType="String"/>
                  </action>
                  """;
        return definition(action, "String");
    }

    private static ProcessDefinition definition(String action, String resultType) {
        return ProcessDefinition.inline(ProcessModelType.TBBPM, "test.application-jar",
                        """
                <bpm code="test.application-jar">
                  <var name="result" dataType="%s" inOutType="return"/>
                  <start id="start"><transition to="call"/></start>
                  <autoTask id="call">
                """
                            .formatted(resultType) + action
                + """
                    <transition to="end"/>
                  </autoTask>
                  <end id="end"/>
                </bpm>
                """);
    }

    private void assertApplicationProcess(Path jar, String operation) throws Exception {
        String classpath = System.getProperty("java.class.path") + File.pathSeparator + jar;
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                classpath, ApplicationLoaderProbe.class.getName(), operation)
            .redirectErrorStream(true)
            .start();
        try {
            assertThat(process.waitFor(90, TimeUnit.SECONDS)).as("Application loader probe completed").isTrue();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertThat(process.exitValue()).as(output).isZero();
            assertThat(output).contains("COMPILED=modern", "INTERPRETED=modern");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } finally {
            terminateChild(process);
        }
    }

    private static void terminateChild(Process process) {
        boolean interrupted = Thread.interrupted();
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            if (process.isAlive()) {
                process.destroyForcibly();
            }
            while (process.isAlive()) {
                long remaining = deadline - System.nanoTime();
                assertThat(remaining).as("application loader probe must be reaped within the cleanup deadline").isPositive();
                try {
                    process.waitFor(remaining, TimeUnit.NANOSECONDS);
                } catch (InterruptedException ignored) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private Path jar(String name, Map<String, String> baseSources, Map<String, String> versionedSources,
            boolean directories) throws Exception {
        Path base = compileSources(name + "-base", baseSources, "8");
        Path versioned = versionedSources.isEmpty() ? null : compileSources(name + "-17", versionedSources, "17");
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        if (versioned != null) {
            manifest.getMainAttributes().putValue("Multi-Release", "true");
        }
        Path jar = temporary.resolve(name + ".jar");
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(jar), manifest)) {
            Set<String> entries = new HashSet<>();
            addClasses(output, base, "", directories, entries);
            if (versioned != null) {
                addClasses(output, versioned, "META-INF/versions/17/", directories, entries);
            }
        }
        return jar;
    }

    private Path compileSources(String name, Map<String, String> sources, String release) throws IOException {
        return compileSources(name, sources, release, "-parameters");
    }

    private Path compileSources(String name, Map<String, String> sources, String release, String metadata)
            throws IOException {
        Path root = temporary.resolve(name);
        Path classes = root.resolve("classes");
        Files.createDirectories(classes);
        List<String> arguments = new ArrayList<>(List.of("--release", release, metadata, "-d", classes.toString()));
        for (Map.Entry<String, String> entry : sources.entrySet()) {
            Path source = root.resolve(entry.getKey().replace('.', '/') + ".java");
            Files.createDirectories(source.getParent());
            Files.writeString(source, entry.getValue(), StandardCharsets.UTF_8);
            arguments.add(source.toString());
        }
        ByteArrayOutputStream diagnostics = new ByteArrayOutputStream();
        int exit =
                ToolProvider
            .getSystemJavaCompiler()
            .run(null, diagnostics, diagnostics, arguments.toArray(String[]::new));
        assertThat(exit).as(diagnostics.toString(StandardCharsets.UTF_8)).isZero();
        return classes;
    }

    private static void addClasses(JarOutputStream output, Path classes, String prefix, boolean directories,
            Set<String> entries) throws IOException {
        try (Stream<Path> paths = Files.walk(classes)) {
            for (Path file : paths.filter(Files::isRegularFile).sorted().toList()) {
                String entry = prefix + classes.relativize(file).toString().replace('\\', '/');
                int slash = entry.lastIndexOf('/');
                if (directories && slash >= 0) {
                    String directory = entry.substring(0, slash + 1);
                    if (entries.add(directory)) {
                        output.putNextEntry(new JarEntry(directory));
                        output.closeEntry();
                    }
                }
                output.putNextEntry(new JarEntry(entry));
                Files.copy(file, output);
                output.closeEntry();
            }
        }
    }

    private static String api(String value) {
        return "package fixture; public class Api { public static final String VALUE = \"" + value
                + "\"; public static String value() { return VALUE; } public String copy(String value) { return value; } }";
    }

    private static void validateJar(Path jar) {
        StringWriter diagnostics = new StringWriter();
        int exit = java.util.spi.ToolProvider
            .findFirst("jar")
            .orElseThrow()
            .run(new PrintWriter(diagnostics), new PrintWriter(diagnostics), "--validate", "--file", jar.toString());
        assertThat(exit).as(diagnostics.toString()).isZero();
    }

    private static byte[] classBytes(JavaFileObject file) throws IOException {
        try (var input = file.openInputStream()) {
            return input.readAllBytes();
        }
    }

    private static boolean compiles(ClassLoaderJavaFileManager files, String expression) {
        JavaFileObject source =
                new SimpleJavaFileObject(URI.create("mem:///generated/OwnerProbe.java"), JavaFileObject.Kind.SOURCE) {
            @Override
            public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                return "package generated; public class OwnerProbe { public static String value() { return "
                        + expression + "; } }";
            }
        };
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        return ToolProvider
            .getSystemJavaCompiler()
            .getTask(null, files, diagnostics, List.of("--release", "17", "-proc:none"), null, List.of(source))
            .call();
    }

    private static final class TrackingLoader extends URLClassLoader {
        private int closeCount;

        private TrackingLoader(URL url) {
            super(new URL[] {url}, ClassLoader.getPlatformClassLoader());
        }

        @Override
        public void close() throws IOException {
            closeCount++;
            super.close();
        }
    }

    public static final class ApplicationLoaderProbe {
        private ApplicationLoaderProbe() {
        }

        public static void main(String[] arguments) {
            boolean constant = arguments[0].equals("constant");
            for (ProcessRuntimeMode mode : ProcessRuntimeMode.values()) {
                System.out.println(mode + "=" + execute(ClassLoader.getSystemClassLoader(), mode, constant));
            }
        }
    }
}
