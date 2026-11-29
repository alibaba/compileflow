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
package com.alibaba.compileflow.common.extension;

import static org.assertj.core.api.Assertions.assertThat;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExtensionInvokerTypeSafetyTest {
    @TempDir
    Path directory;

    @Test
    void acceptsDerivedContextsInheritedInterfacesAndGenericForwarding() throws IOException {
        assertCompilation("""
                static void use(ExtensionInvoker invoker) {
                    String first = invoker.invokeFirst(new ChildContext(), "value", Point.class, Point::value);
                    List<String> all = invoker.invokeAll(new ChildContext(), "value", ChildPoint.class, Point::value);
                    first = invoker.invokeFirst("value", ChildPoint.class, Point::value);
                    all = invoker.invokeAll("value", Point.class, Point::value);
                    first = invoker.invokeFirst(null, "value", Point.class, Point::value);
                    ExtensionCallback<Point, String> callback = Point::value;
                    CharSequence result = invoker.invokeFirst("value", ChildPoint.class, callback);
                    List<CharSequence> results = invoker.invokeAll("value", ChildPoint.class, callback);
                    result = invoker.invokeFirst(new ChildContext(), "value", ChildPoint.class, callback);
                    results = invoker.invokeAll(new ChildContext(), "value", ChildPoint.class, callback);
                }
                static <C extends ExtensionContext, E extends Extension<C>> String forward(
                        ExtensionInvoker invoker, C context, Class<E> type, ExtensionCallback<E, String> callback) {
                    return invoker.invokeFirst(context, "value", type, callback);
                }
                static <C extends ExtensionContext, E extends Extension<? super C>, T> T forwardConsumer(
                        ExtensionInvoker invoker, C context, Class<E> type,
                        ExtensionCallback<? super E, ? extends T> callback) {
                    return invoker.invokeFirst(context, "value", type, callback);
                }
                static <C extends ExtensionContext, E extends Extension<? super C>, T> List<T> forwardObservers(
                        ExtensionInvoker invoker, C context, Class<E> type,
                        ExtensionCallback<? super E, ? extends T> callback) {
                    return invoker.invokeAll(context, "value", type, callback);
                }
                static <E extends Extension<?>> List<String> withoutContext(
                        ExtensionInvoker invoker, Class<E> type, ExtensionCallback<E, String> callback) {
                    return invoker.invokeAll("value", type, callback);
                }
                """,
                true);
    }

    @Test
    void rejectsAnUnrelatedContextBeforeInvocation() throws IOException {
        assertCompilation("""
                static String use(ExtensionInvoker invoker) {
                    return invoker.invokeFirst(new OtherContext(), "value", Point.class, Point::value);
                }
                """,
                false);
        assertCompilation("""
                static List<String> use(ExtensionInvoker invoker) {
                    return invoker.invokeAll(new OtherContext(), "value", Point.class, Point::value);
                }
                """,
                false);
    }

    @Test
    void rejectsAnUnrelatedCallbackBeforeInvocation() throws IOException {
        assertCompilation("""
                static String use(ExtensionInvoker invoker) {
                    return invoker.invokeFirst("value", Point.class, (OtherPoint point) -> point.value());
                }
                """,
                false);
        assertCompilation("""
                static List<String> use(ExtensionInvoker invoker) {
                    return invoker.invokeAll("value", Point.class, (OtherPoint point) -> point.value());
                }
                """,
                false);
    }

    private void assertCompilation(String usage, boolean expected) throws IOException {
        Path source = directory.resolve("InvokerUsage.java");
        Files.writeString(source,
                """
                import com.alibaba.compileflow.common.extension.Extension;
                import com.alibaba.compileflow.common.extension.ExtensionCallback;
                import com.alibaba.compileflow.common.extension.ExtensionContext;
                import com.alibaba.compileflow.common.extension.ExtensionInvoker;
                import java.util.List;

                final class InvokerUsage {
                    static class BaseContext implements ExtensionContext {}
                    static final class ChildContext extends BaseContext {}
                    static final class OtherContext implements ExtensionContext {}
                    interface Point extends Extension<BaseContext> { String value(); }
                    interface ChildPoint extends Point {}
                    interface OtherPoint extends Extension<BaseContext> { String value(); }
                """
                + usage + "\n}\n");
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler).as("A JDK is required to check the public extension API").isNotNull();
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (var files = compiler.getStandardFileManager(diagnostics, null, null)) {
            String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
            boolean compiled = compiler
                .getTask(null, files, diagnostics,
                        List.of("--release", "17", "-proc:none", "-Xlint:unchecked", "-Werror", "-classpath", classpath,
                                "-d", directory.toString()), null, files.getJavaFileObjects(source.toFile()))
                .call();
            assertThat(compiled).as("Compilation diagnostics: %s", diagnostics.getDiagnostics()).isEqualTo(expected);
        }
    }
}
