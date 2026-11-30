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
package com.alibaba.compileflow.engine.core.java.compiler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.commons.lang3.StringUtils;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import java.util.concurrent.atomic.AtomicInteger;

class GeneratedClassCompilerTest {
    @Test
    void shouldTargetJava17() {
        assertThat(JavaCompileOptions.JAVA_RELEASE).isEqualTo("17");
    }

    @Test
    void shouldCompileJava17SourceWithApplicationDependencies() throws Exception {
        String className = "com.alibaba.compileflow.generated.JdkJava17Probe";
        String source =
                "package com.alibaba.compileflow.generated;\n" + "public record JdkJava17Probe(String value) {\n"
                + "    public String trimmed() {\n"
                + "        return org.apache.commons.lang3.StringUtils.trim(value);\n" + "    }\n" + "}\n";
        JavaCompileOptions options =
                new JavaCompileOptions(JavaDiagnosticsConfig.DebugSymbols.LINES, getClass().getClassLoader());
        Map<String, byte[]> classes =
                new JdkJavaCompiler().compile(JavaSource.of(source, className), options).copyClassBytes();

        assertThat(classes).containsKey(className);
        byte[] bytecode = classes.get(className);
        int majorVersion = (Byte.toUnsignedInt(bytecode[6]) << 8) | Byte.toUnsignedInt(bytecode[7]);
        assertThat(majorVersion).isEqualTo(61);
    }

    @Test
    void loadsNestedAndAnonymousClassesFromTheGeneratedSource() throws Exception {
        String className = "com.alibaba.compileflow.generated.NestedClassProcess";
        String source =
                """
                package com.alibaba.compileflow.generated;
                public final class NestedClassProcess {
                    public static int execute(int value) {
                        return new java.util.function.IntUnaryOperator() {
                            public int applyAsInt(int input) {
                                return Rule.doubleValue(input);
                            }
                        }.applyAsInt(value);
                    }
                    private static final class Rule {
                        private static int doubleValue(int value) {
                            return value * 2;
                        }
                    }
                }
                """;

        Class<?> compiled = new GeneratedClassCompiler().compile(className, source, getClass().getClassLoader());

        assertThat(compiled.getMethod("execute", int.class).invoke(null, 21)).isEqualTo(42);
        assertThat(compiled.getClassLoader().loadClass(className + "$Rule").getClassLoader())
            .isSameAs(compiled.getClassLoader());
        assertThat(compiled.getClassLoader().loadClass(className + "$1").getClassLoader()).isSameAs(compiled.getClassLoader());
    }

    @Test
    void reportsSourceOriginAndAdjustedDiagnosticLocation() {
        String className = "com.alibaba.compileflow.generated.BrokenProcess";
        String source =
                """
                package com.alibaba.compileflow.generated;
                public final class BrokenProcess {
                    public static int execute() {
                        return missing;
                    }
                }
                """;

        assertThatThrownBy(() -> new GeneratedClassCompiler()
            .compile(className, source, getClass().getClassLoader(),
                    Map.of("source-origin", "BrokenProcess.java", "diagnostic-line-offset", "1")))
            .isInstanceOf(CompileFlowException.class)
            .hasMessageContaining("BrokenProcess.java:3:")
            .hasMessageContaining("missing");
    }

    @Test
    void shouldRejectPlatformApisNewerThanJava17() {
        String className = "com.alibaba.compileflow.generated.NewerPlatformApiProbe";
        String source =
                "package com.alibaba.compileflow.generated;\n" + "public class NewerPlatformApiProbe {\n"
                + "    public Object virtualThreadBuilder() {\n" + "        return Thread.ofVirtual();\n" + "    }\n"
                + "}\n";

        assertThatThrownBy(() -> new JdkJavaCompiler()
            .compile(JavaSource.of(source, className),
                    new JavaCompileOptions(JavaDiagnosticsConfig.DebugSymbols.LINES, null)))
            .isInstanceOf(CompileFlowException.class)
            .hasMessageContaining("ofVirtual");
    }

    @Test
    void generatedClassCompilerShouldResolveDependenciesFromItsParentClassLoader() throws Exception {
        String className = "com.alibaba.compileflow.generated.ParentLoaderProbe";
        String source =
                "package com.alibaba.compileflow.generated;\n" + "public class ParentLoaderProbe {\n"
                + "    public String trim(String value) {\n"
                + "        return org.apache.commons.lang3.StringUtils.trim(value);\n" + "    }\n" + "}\n";

        Class<?> compiled = new GeneratedClassCompiler().compile(className, source, getClass().getClassLoader());
        Object instance = compiled.getDeclaredConstructor().newInstance();

        assertThat(compiled.getMethod("trim", String.class).invoke(instance, " value ")).isEqualTo("value");
    }

    @Test
    void compilationMustNotCloseTheCallerOwnedParentClassLoader() throws Exception {
        String className = "com.alibaba.compileflow.generated.ClassLoaderOwnershipProbe";
        String source =
                "package com.alibaba.compileflow.generated;\n" + "public class ClassLoaderOwnershipProbe {\n"
                + "    public int value() { return 42; }\n" + "}\n";
        try (TrackingUrlClassLoader parent = new TrackingUrlClassLoader(getClass().getClassLoader())) {
            JavaCompileOptions options = new JavaCompileOptions(JavaDiagnosticsConfig.DebugSymbols.LINES, parent);

            new JdkJavaCompiler().compile(JavaSource.of(source, className), options);

            assertThat(parent.isClosed()).isFalse();
            assertThat(parent.loadClass("org.apache.commons.lang3.StringUtils")).isSameAs(StringUtils.class);
        }
    }

    @Test
    void loggingFailureDoesNotReplaceCompilationOutcome() {
        String className = "com.alibaba.compileflow.generated.LoggingProbe";
        String valid = "package com.alibaba.compileflow.generated; public class LoggingProbe {}";
        String invalid = "package com.alibaba.compileflow.generated; public class LoggingProbe { Missing value; }";
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        AtomicInteger failedLogs = new AtomicInteger();
        TurboFilter filter = new TurboFilter() {
            @Override
            public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] arguments,
                    Throwable failure) {
                if (logger.getName().equals(GeneratedClassCompiler.class.getName())) {
                    failedLogs.incrementAndGet();
                    throw new IllegalStateException("logging unavailable");
                }
                return FilterReply.NEUTRAL;
            }
        };
        filter.start();
        context.addTurboFilter(filter);
        try {
            GeneratedClassCompiler compiler = new GeneratedClassCompiler();
            assertThat(compiler.compile(className, valid, getClass().getClassLoader()).getName()).isEqualTo(className);
            assertThatThrownBy(() -> compiler.compile(className, invalid, getClass().getClassLoader()))
                .isInstanceOf(CompileFlowException.class)
                .hasMessageContaining("Missing");
            assertThat(failedLogs.get()).isGreaterThanOrEqualTo(4);
        } finally {
            context.getTurboFilterList().remove(filter);
            filter.stop();
        }
    }

    @Test
    void preservesCancellationWhenCustomCompilerIsInterrupted() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicBoolean interrupted = new AtomicBoolean();
        GeneratedClassCompiler compiler =
                new GeneratedClassCompiler(JavaDiagnosticsConfig.defaults(), (source, options) -> {
            entered.countDown();
            release.await();
            throw new AssertionError("Compilation should have been interrupted");
        });
        Thread caller = new Thread(() -> {
            try {
                compiler.compile("example.InterruptedCompilation",
                        "package example; public class InterruptedCompilation {}", getClass().getClassLoader());
            } catch (Throwable thrown) {
                failure.set(thrown);
                interrupted.set(Thread.currentThread().isInterrupted());
            }
        }, "interrupted-compilation-caller");
        caller.start();
        try {
            assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
            caller.interrupt();
            caller.join(5_000);

            assertThat(caller.isAlive()).isFalse();
            assertThat(failure.get()).isInstanceOf(CompileFlowException.class).hasCauseInstanceOf(
                    InterruptedException.class);
            assertThat(((CompileFlowException) failure.get()).getErrorCode()).isEqualTo(ErrorCode.CF_COMPILE_002);
            assertThat(interrupted.get()).isTrue();
        } finally {
            release.countDown();
            caller.interrupt();
            caller.join(5_000);
        }
    }

    private static final class TrackingUrlClassLoader extends URLClassLoader {
        private boolean closed;

        private TrackingUrlClassLoader(ClassLoader parent) {
            super(new URL[0], parent);
        }

        @Override
        public void close() throws IOException {
            closed = true;
            super.close();
        }

        private boolean isClosed() {
            return closed;
        }
    }
}
