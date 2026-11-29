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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.List;
import java.util.ServiceConfigurationError;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.logging.SimpleFormatter;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class ExtensionManagerTest {
    private static final String SERVICE = "META-INF/services/" + Extension.class.getName();
    private static final AtomicInteger CREATED = new AtomicInteger();
    private static final AtomicInteger CLOSED = new AtomicInteger();
    private static final List<String> SUPPORT_CALLS = new ArrayList<>();
    @TempDir
    Path directory;

    @BeforeEach
    void reset() {
        CREATED.set(0);
        CLOSED.set(0);
        SUPPORT_CALLS.clear();
    }

    @Test
    void serviceFilesDiscoverNewOperationsLazilyAndDeduplicateAcrossDirectoriesAndJars() throws Exception {
        write(Shared.class);
        Path jar = directory.resolve("extensions.jar");
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(jar))) {
            output.putNextEntry(new JarEntry(SERVICE));
            output.write(declarations(Shared.class, Shared.class).getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
        try (URLClassLoader loader = loader(jar, directory);
                ExtensionManager manager = new ExtensionManager(loader)) {
            assertThat(CREATED).hasValue(0);
            assertThat(manager.getExtension(Point.CODE, SecondPoint.class)).isNull();
            assertThat(manager.getExtensions(SecondPoint.CODE, Point.class)).isEmpty();
            assertThat(CREATED).hasValue(0);
            Point point = manager.getExtension(Point.CODE, Point.class);
            assertThat(manager.getExtensions(Point.CODE, Point.class)).containsExactly(point);
            assertThat(manager.getExtension(SecondPoint.CODE, SecondPoint.class)).isSameAs(point);
            assertThat(CREATED).hasValue(1);
        }
        assertThat(CLOSED).hasValue(1);
    }

    @Test
    @SuppressWarnings("try")
    void jarPackagedProviderUsesItsClassLoaderAndClosesOnce() throws Exception {
        String implementation = JarProvider.class.getName();
        String classEntry = implementation.replace('.', '/') + ".class";
        Path jar = directory.resolve("provider.jar");
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(jar))) {
            output.putNextEntry(new JarEntry(SERVICE));
            output.write(declarations(JarProvider.class).getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
            output.putNextEntry(new JarEntry(classEntry));
            try (var input = JarProvider.class.getClassLoader().getResourceAsStream(classEntry)) {
                assertThat(input).isNotNull();
                input.transferTo(output);
            }
            output.closeEntry();
        }
        try (URLClassLoader loader = loader(implementation, jar)) {
            Point point;
            try (ExtensionManager manager = new ExtensionManager(loader)) {
                point = manager.getExtension(Point.CODE, Point.class);
                assertThat(point.getClass()).isNotEqualTo(JarProvider.class);
                assertThat(point.getClass().getClassLoader()).isSameAs(loader);
                assertThat(point.getClass().getProtectionDomain().getCodeSource().getLocation()).isEqualTo(jar
                    .toUri()
                    .toURL());
                assertThat(manager.getExtension(SecondPoint.CODE, SecondPoint.class)).isSameAs(point);
                assertThat(point.getClass().getMethod("closeCount").invoke(point)).isEqualTo(0);
                manager.close();
                assertThat(point.getClass().getMethod("closeCount").invoke(point)).isEqualTo(1);
            }
            assertThat(point.getClass().getMethod("closeCount").invoke(point)).isEqualTo(1);
        }
    }

    @Test
    // Explicit close verifies idempotence and post-close lookup.
    @SuppressWarnings("try")
    void managersOwnIndependentObjectsAndRejectLookupAfterClose() throws Exception {
        write(Shared.class);
        try (URLClassLoader loader = loader(directory);
                ExtensionManager first = new ExtensionManager(loader);
                ExtensionManager second = new ExtensionManager(loader)) {
            assertThat(first.getExtension(Point.CODE, Point.class)).isNotSameAs(second.getExtension(Point.CODE,
                    Point.class));
            first.close();
            assertThatThrownBy(() -> first.getExtensions(Point.CODE, Point.class)).hasMessageContaining("closed");
            assertThat(second.getExtension(Point.CODE, Point.class)).isNotNull();
            assertThat(CLOSED).hasValue(1);
        }
        assertThat(CREATED).hasValue(2);
        assertThat(CLOSED).hasValue(2);
    }

    @Test
    void greaterPriorityRunsFirstAndEqualPrioritiesHaveStableClassNameOrder() throws Exception {
        write(Zeta.class, Fallback.class, Alpha.class, Blue.class);
        try (URLClassLoader loader = loader(directory);
                ExtensionManager manager = new ExtensionManager(loader)) {
            assertThat(manager.getExtensions(Point.CODE, Point.class))
                .extracting(Object::getClass)
                .containsExactly(Blue.class, Alpha.class, Zeta.class, Fallback.class);
            assertThat(manager.getExtension(Point.CODE, Point.class)).isInstanceOf(Blue.class);
            assertThat(manager.getNamedExtensions(Point.CODE, Point.class, candidate -> "policy"))
                .containsOnlyKeys("policy")
                .extractingByKey("policy")
                .isInstanceOf(Blue.class);
        }
    }

    @Test
    void fixedAndNamedSelectionRejectAmbiguousWinnersButOrderedTraversalIsExplicit() throws Exception {
        write(Alpha.class, Zeta.class, Fallback.class);
        try (URLClassLoader loader = loader(directory);
                ExtensionManager manager = new ExtensionManager(loader)) {
            assertThatThrownBy(() -> manager.getExtension(Point.CODE, Point.class))
                .isInstanceOf(ExtensionException.class)
                .hasMessageContaining("Ambiguous highest-priority extension");
            assertThatThrownBy(() -> manager.getNamedExtensions(Point.CODE, Point.class, candidate -> "policy"))
                .isInstanceOf(ExtensionException.class)
                .hasMessageContaining("policy");
            assertThat(new ExtensionInvoker(manager).invokeFirst(Point.CODE, Point.class, Point::value)).isEqualTo(
                    "Alpha");
            assertThat(new ExtensionInvoker(manager).invokeAll(Point.CODE, Point.class, Point::value))
                .containsExactly("Alpha", "Zeta", "Fallback");
        }
    }

    @Test
    void selectsForEveryInvocationAndSkipsSupportWithoutContext() throws Exception {
        write(Blue.class, Red.class, Fallback.class);
        try (URLClassLoader loader = loader(directory);
                ExtensionManager manager = new ExtensionManager(loader)) {
            ExtensionInvoker invoker = new ExtensionInvoker(manager);
            assertThat(invoker.invokeFirst(new Context("blue"), Point.CODE, Point.class, (Point p) -> p.value())).isEqualTo(
                    "Blue");
            assertThat(invoker.invokeFirst(new Context("red"), Point.CODE, Point.class, (Point p) -> p.value())).isEqualTo(
                    "Red");
            assertThat(invoker.invokeFirst(new Context("green"), Point.CODE, Point.class, (Point p) -> p.value()))
                .isEqualTo("Fallback");
            assertThat(invoker.invokeFirst(Point.CODE, Point.class, (Point p) -> p.value())).isEqualTo("Blue");
            assertThat(invoker.invokeAll(new Context("red"), Point.CODE, Point.class, (Point p) -> p.value()))
                .containsExactly("Red", "Fallback");
        }
    }

    @Test
    void firstNeverRetriesAnotherImplementationAndAllKeepsItsObserverFailureContract() throws Exception {
        write(Alpha.class, Zeta.class);
        try (URLClassLoader loader = loader(directory);
                ExtensionManager manager = new ExtensionManager(loader)) {
            ExtensionInvoker invoker = new ExtensionInvoker(manager);
            List<String> calls = new ArrayList<>();
            IllegalStateException failure = new IllegalStateException("operation failed");
            assertThatThrownBy(() -> invoker.invokeFirst(Point.CODE, Point.class, (Point point) -> {
                calls.add(point.value());
                throw failure;
            })).isSameAs(failure);
            assertThat(calls).containsExactly("Alpha");
            assertThat(invoker.invokeAll(Point.CODE, Point.class, (Point point) -> {
                if (point instanceof Alpha) {
                    throw failure;
                }
                return point.value();
            })).containsExactly("Zeta");
            AssertionError fatal = new AssertionError("fatal");
            assertThatThrownBy(() -> invoker.invokeAll(Point.CODE, Point.class, (Point point) -> {
                throw fatal;
            })).isSameAs(fatal);
        }
    }

    @Test
    void observerDiagnosticsExcludePayloadMessagesAndKeepLaterObserversRunning() throws Exception {
        write(Alpha.class, Zeta.class);
        Logger logger = Logger.getLogger(ExtensionInvoker.class.getName());
        Level previousLevel = logger.getLevel();
        boolean previousUseParentHandlers = logger.getUseParentHandlers();
        List<LogRecord> records = new ArrayList<>();
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        capture.setLevel(Level.ALL);
        logger.addHandler(capture);
        logger.setLevel(Level.WARNING);
        logger.setUseParentHandlers(false);
        try (URLClassLoader loader = loader(directory);
                ExtensionManager manager = new ExtensionManager(loader)) {
            IllegalStateException failure = new IllegalStateException("business-payload-sentinel",
                    new IllegalArgumentException("cause-payload-sentinel"));
            failure.addSuppressed(new IllegalArgumentException("token-sentinel"));
            assertThat(new ExtensionInvoker(manager).invokeAll(Point.CODE, Point.class, (Point point) -> {
                if (point instanceof Alpha) {
                    throw failure;
                }
                return point.value();
            }))
                .containsExactly("Zeta");
            assertThat(records).hasSize(1);
            LogRecord record = records.get(0);
            assertThat(record.getThrown()).isNull();
            assertThat(new SimpleFormatter().format(record))
                .contains(Point.CODE, IllegalStateException.class.getName(), IllegalArgumentException.class.getName())
                .doesNotContain("business-payload-sentinel", "cause-payload-sentinel", "token-sentinel");
        } finally {
            logger.removeHandler(capture);
            logger.setLevel(previousLevel);
            logger.setUseParentHandlers(previousUseParentHandlers);
        }
    }

    @Test
    void brokenLoggingHandlerCannotPreventLaterObserversFromRunning() throws Exception {
        write(Alpha.class, Zeta.class);
        Logger logger = Logger.getLogger(ExtensionInvoker.class.getName());
        Level previousLevel = logger.getLevel();
        boolean previousUseParentHandlers = logger.getUseParentHandlers();
        Handler broken = new Handler() {
            @Override
            public void publish(LogRecord record) {
                throw new IllegalStateException("logging unavailable");
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        broken.setLevel(Level.ALL);
        logger.addHandler(broken);
        logger.setLevel(Level.WARNING);
        logger.setUseParentHandlers(false);
        try (URLClassLoader loader = loader(directory);
                ExtensionManager manager = new ExtensionManager(loader)) {
            assertThat(new ExtensionInvoker(manager).invokeAll(Point.CODE, Point.class, point -> {
                if (point instanceof Alpha) {
                    throw new IllegalStateException("observer failed");
                }
                return point.value();
            })).containsExactly("Zeta");
        } finally {
            logger.removeHandler(broken);
            logger.setLevel(previousLevel);
            logger.setUseParentHandlers(previousUseParentHandlers);
        }
    }

    @Test
    void allIsolatesPredicateRuntimeFailuresAndEvaluatesEachPredicateOnce() throws Exception {
        write(Alpha.class, PredicateFailure.class, Zeta.class);
        try (URLClassLoader loader = loader(directory);
                ExtensionManager manager = new ExtensionManager(loader)) {
            ExtensionInvoker invoker = new ExtensionInvoker(manager);

            assertThat(invoker.invokeAll(new Context("runtime"), Point.CODE, Point.class, (Point point) -> point.value()))
                .containsExactly("Alpha", "Zeta");
            assertThat(SUPPORT_CALLS).containsExactly("Alpha", "PredicateFailure", "Zeta");
        }
    }

    @Test
    void allPropagatesPredicateErrorsWithoutCallingLaterObservers() throws Exception {
        write(Alpha.class, PredicateFailure.class, Zeta.class);
        try (URLClassLoader loader = loader(directory);
                ExtensionManager manager = new ExtensionManager(loader)) {
            ExtensionInvoker invoker = new ExtensionInvoker(manager);
            List<String> calls = new ArrayList<>();

            assertThatThrownBy(() -> invoker.invokeAll(new Context("fatal"), Point.CODE, Point.class, (Point point) -> {
                calls.add(point.value());
                return point.value();
            }))
                .isSameAs(PredicateFailure.FATAL);
            assertThat(calls).containsExactly("Alpha");
            assertThat(SUPPORT_CALLS).containsExactly("Alpha", "PredicateFailure");
        }
    }

    @Test
    void missingOperationIsOptionalForLookupAndRequiredForFirstInvocation() throws Exception {
        try (URLClassLoader loader = loader(directory);
                ExtensionManager manager = new ExtensionManager(loader)) {
            assertThat(manager.getExtensions("unknown", Point.class)).isEmpty();
            assertThat(manager.getExtension("unknown", Point.class)).isNull();
            ExtensionInvoker invoker = new ExtensionInvoker(manager);
            assertThat(invoker.invokeAll("unknown", Point.class, (Point p) -> p.value())).isEmpty();
            assertThatThrownBy(() -> invoker.invokeFirst("unknown", Point.class, (Point p) -> p.value()))
                .isInstanceOf(ExtensionException.class)
                .hasMessageContaining("No matching extension");
        }
    }

    @Test
    void malformedDeclarationsFailBeforeImplementationConstruction() throws Exception {
        for (Class<?> implementation : List.of(Unmarked.class, Parameterized.class, Empty.class, WrongType.class)) {
            write(implementation);
            try (URLClassLoader loader = loader(directory)) {
                assertThatThrownBy(() -> new ExtensionManager(loader)).isInstanceOf(ExtensionException.class);
            }
        }
        assertThat(CREATED).hasValue(0);
    }

    @Test
    void serviceConfigurationFailuresPreserveTheCauseWithoutConstructingImplementations() throws Exception {
        Path service = directory.resolve(SERVICE);
        Files.createDirectories(service.getParent());
        Files.writeString(service, declarations(Shared.class) + "missing.Extension\n");
        try (URLClassLoader loader = loader(directory)) {
            assertThatThrownBy(() -> new ExtensionManager(loader))
                .isInstanceOf(ExtensionException.class)
                .hasCauseInstanceOf(ServiceConfigurationError.class);
        }
        assertThat(CREATED).hasValue(0);
    }

    @Test
    void superclassAndCombinedInterfacesRetainDeclarationsWithoutRegisteringUnrelatedMethods() throws Exception {
        write(Inherited.class);
        try (URLClassLoader loader = loader(directory);
                ExtensionManager manager = new ExtensionManager(loader)) {
            CombinedPoint point = manager.getExtension(BusinessOperation.CODE, CombinedPoint.class);
            assertThat(point).isInstanceOf(Inherited.class);
            assertThat(new ExtensionInvoker(manager)
                .invokeFirst(BusinessOperation.CODE, CombinedPoint.class, (CombinedPoint extension) -> extension.businessValue()))
                .isEqualTo("combined");
            assertThat(manager.getExtensions(UnrelatedOperation.CODE, CombinedBase.class)).isEmpty();
        }
    }

    @Test
    void genericCovariantOperationsIgnoreCompilerGeneratedBridges() throws Exception {
        write(StringOperationImplementation.class);
        assertThat(Arrays
            .stream(StringOperation.class.getDeclaredMethods())
            .anyMatch(method -> method.isBridge())).isTrue();
        try (URLClassLoader loader = loader(directory);
                ExtensionManager manager = new ExtensionManager(loader)) {
            StringOperation operation = manager.getExtension(StringOperation.CODE, StringOperation.class);
            assertThat(manager.getExtensions(StringOperation.CODE, StringOperation.class)).containsExactly(operation);
            assertThat(operation.value()).isEqualTo("generic-result");
            String result = new ExtensionInvoker(manager)
                .invokeFirst(StringOperation.CODE, StringOperation.class, GenericOperation::value);
            assertThat(result).isEqualTo("generic-result");
        }
    }

    @Test
    void duplicateCodesDoNotSilentlyReplaceAnUnrelatedOperation() throws Exception {
        write(Shared.class, Conflicting.class);
        try (URLClassLoader loader = loader(directory)) {
            assertThatThrownBy(() -> new ExtensionManager(loader)).hasMessageContaining(
                    "Duplicate extension operation code");
        }
        assertThat(CREATED).hasValue(0);
    }

    @Test
    void typedLookupFiltersInheritedOperationCandidatesBeforeCasting() throws Exception {
        write(Alpha.class, Shared.class);
        try (URLClassLoader loader = loader(directory);
                ExtensionManager manager = new ExtensionManager(loader)) {
            assertThatThrownBy(() -> manager.getExtension(Point.CODE, Point.class))
                .isInstanceOf(ExtensionException.class)
                .hasMessageContaining("Ambiguous highest-priority extension");
            ChildPoint child = manager.getExtension(Point.CODE, ChildPoint.class);
            assertThat(child).isInstanceOf(Shared.class);
            assertThat(manager.getExtensions(Point.CODE, ChildPoint.class)).containsExactly(child);
            assertThat(manager.getNamedExtensions(Point.CODE, ChildPoint.class, ChildPoint::value))
                .containsOnlyKeys("Shared")
                .containsValue(child);
            assertThat(CREATED).hasValue(1);
        }
        assertThat(CLOSED).hasValue(1);
    }

    @Test
    void typedInvocationFiltersInheritedCandidatesBeforePredicatesAndCallbacks() throws Exception {
        write(Alpha.class, Shared.class);
        try (URLClassLoader loader = loader(directory);
                ExtensionManager manager = new ExtensionManager(loader)) {
            ExtensionInvoker invoker = new ExtensionInvoker(manager);
            Context context = new Context("child");
            assertThat(invoker.invokeFirst(Point.CODE, ChildPoint.class, ChildPoint::value)).isEqualTo("Shared");
            assertThat(invoker.invokeAll(Point.CODE, ChildPoint.class, ChildPoint::value)).containsExactly("Shared");
            assertThat(invoker.invokeFirst(context, Point.CODE, ChildPoint.class, ChildPoint::value)).isEqualTo(
                    "Shared");
            assertThat(invoker.invokeAll(context, Point.CODE, ChildPoint.class, ChildPoint::value)).containsExactly(
                    "Shared");
            assertThat(SUPPORT_CALLS).isEmpty();
            assertThat(invoker.invokeAll(Point.CODE, StringOperation.class, StringOperation::value)).isEmpty();
            assertThatThrownBy(() -> invoker.invokeFirst(Point.CODE, StringOperation.class, StringOperation::value))
                .isInstanceOf(ExtensionException.class)
                .hasMessageContaining(StringOperation.class.getName());
        }
        assertThat(CREATED).hasValue(1);
        assertThat(CLOSED).hasValue(1);
    }

    @Test
    void typedLookupDoesNotConstructCandidatesOutsideTheRequestedType() throws Exception {
        write(ParentOnlyFailure.class, Shared.class);
        try (URLClassLoader loader = loader(directory);
                ExtensionManager manager = new ExtensionManager(loader)) {
            assertThat(manager.getExtensions(Point.CODE, StringOperation.class)).isEmpty();
            ChildPoint child = manager.getExtension(Point.CODE, ChildPoint.class);
            assertThat(child).isInstanceOf(Shared.class);
            assertThat(manager.getNamedExtensions(Point.CODE, ChildPoint.class, ChildPoint::value))
                .containsOnlyKeys("Shared")
                .containsValue(child);
            assertThat(new ExtensionInvoker(manager).invokeFirst(Point.CODE, ChildPoint.class, ChildPoint::value))
                .isEqualTo("Shared");
            assertThat(CREATED).hasValue(1);
            assertThatThrownBy(() -> manager.getExtensions(Point.CODE, Point.class))
                .isInstanceOf(ExtensionException.class)
                .hasRootCauseMessage("Parent-only constructor failed");
            assertThat(CLOSED).hasValue(0);
            assertThat(manager.getExtension(Point.CODE, ChildPoint.class)).isSameAs(child);
        }
        assertThat(CLOSED).hasValue(1);
    }

    @Test
    void concurrentFirstLookupCreatesOneObject() throws Exception {
        write(Shared.class);
        try (URLClassLoader loader = loader(directory);
                ExtensionManager manager = new ExtensionManager(loader)) {
            var executor = Executors.newFixedThreadPool(4);
            try {
                List<Callable<Point>> calls = new ArrayList<>();
                for (int index = 0; index < 12; index++) {
                    calls.add(() -> manager.getExtension(Point.CODE, Point.class));
                }
                Point instance = null;
                for (var result : executor.invokeAll(calls)) {
                    if (instance == null) {
                        instance = result.get();
                    }
                    assertThat(result.get()).isSameAs(instance);
                }
                assertThat(CREATED).hasValue(1);
            } finally {
                executor.shutdownNow();
            }
        }
        assertThat(CLOSED).hasValue(1);
    }

    private void write(Class<?>... implementations) throws IOException {
        Path service = directory.resolve(SERVICE);
        Files.createDirectories(service.getParent());
        Files.writeString(service, declarations(implementations));
    }

    private static String declarations(Class<?>... implementations) {
        return "# implementations\n"
                + Arrays.stream(implementations).map(Class::getName).collect(Collectors.joining("\n")) + "\n";
    }

    private URLClassLoader loader(Path... locations) throws IOException {
        return loader(null, locations);
    }

    private URLClassLoader loader(String isolatedClass, Path... locations) throws IOException {
        URL[] urls = new URL[locations.length];
        for (int index = 0; index < locations.length; index++) {
            urls[index] = locations[index].toUri().toURL();
        }
        return new URLClassLoader(urls, getClass().getClassLoader()) {
            @Override
            protected synchronized Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!name.equals(isolatedClass)) {
                    return super.loadClass(name, resolve);
                }
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    loaded = findClass(name);
                }
                if (resolve) {
                    resolveClass(loaded);
                }
                return loaded;
            }

            @Override
            public Enumeration<URL> getResources(String name) throws IOException {
                return name.equals(SERVICE) ? findResources(name) : super.getResources(name);
            }
        };
    }

    public record Context(String kind) implements ExtensionContext {}

    public interface Point extends Extension<Context> {
        String CODE = "test.Point.value";

        @ExtensionPoint(code = CODE)
        default String value() {
            return getClass().getSimpleName();
        }
    }

    public interface ChildPoint extends Point {
    }

    public interface SecondPoint extends Extension<Context> {
        String CODE = "test.Second.value";

        @ExtensionPoint(code = CODE)
        default void second() {}
    }

    public interface GenericOperation<T> extends Extension<Context> {
        T value();
    }

    public interface StringOperation extends GenericOperation<String> {
        String CODE = "test.StringOperation.value";

        @Override
        @ExtensionPoint(code = CODE)
        String value();
    }

    @ExtensionRealization
    public static final class StringOperationImplementation implements StringOperation {
        @Override
        public String value() {
            return "generic-result";
        }
    }

    public interface ConflictingPoint extends Extension<Context> {
        @ExtensionPoint(code = Point.CODE)
        default void unrelated() {}
    }

    public interface BusinessOperation {
        String CODE = "test.business";

        @ExtensionPoint(code = CODE)
        default String businessValue() {
            return "business";
        }
    }

    public interface CombinedPoint extends Extension<Context>, BusinessOperation {
        @Override
        default String businessValue() {
            return "combined";
        }
    }

    public interface UnrelatedOperation {
        String CODE = "test.unrelated";

        @ExtensionPoint(code = CODE)
        default void unrelated() {}
    }

    public static class CombinedBase implements CombinedPoint, UnrelatedOperation {
    }

    @ExtensionRealization
    public static final class Inherited extends CombinedBase {
    }

    @ExtensionRealization
    public static final class Conflicting implements ConflictingPoint {
    }

    @ExtensionRealization
    public static final class Empty implements Extension<Context> {
    }

    @ExtensionRealization(priority = 1000)
    public static final class ParentOnlyFailure implements Point {
        public ParentOnlyFailure() {
            throw new IllegalStateException("Parent-only constructor failed");
        }
    }

    @ExtensionRealization
    public static final class Shared implements ChildPoint, SecondPoint, AutoCloseable {
        public Shared() {
            CREATED.incrementAndGet();
        }

        @Override
        public void close() {
            CLOSED.incrementAndGet();
        }
    }

    @ExtensionRealization
    public static final class JarProvider implements Point, SecondPoint, AutoCloseable {
        private int closeCount;

        @Override
        public void close() {
            closeCount++;
        }

        public int closeCount() {
            return closeCount;
        }
    }

    @ExtensionRealization(priority = 1000)
    public static final class Blue implements Point {
        @Override
        public boolean support(Context context) {
            return context.kind().equals("blue");
        }
    }

    @ExtensionRealization(priority = 1000)
    public static final class Red implements Point {
        @Override
        public boolean support(Context context) {
            return context.kind().equals("red");
        }
    }

    @ExtensionRealization
    public static final class Alpha implements Point {
        @Override
        public boolean support(Context context) {
            SUPPORT_CALLS.add(value());
            return true;
        }
    }

    @ExtensionRealization
    public static final class PredicateFailure implements Point {
        private static final AssertionError FATAL = new AssertionError("support failed");

        @Override
        public boolean support(Context context) {
            SUPPORT_CALLS.add(value());
            if (context.kind().equals("fatal")) {
                throw FATAL;
            }
            throw new IllegalStateException("support failed");
        }
    }

    @ExtensionRealization
    public static final class Zeta implements Point {
        @Override
        public boolean support(Context context) {
            SUPPORT_CALLS.add(value());
            return true;
        }
    }

    @ExtensionRealization(priority = Integer.MIN_VALUE)
    public static final class Fallback implements Point {
    }

    // Service files ignore classes in named modules, so use a classpath fixture.
    @ExtensionRealization
    public static final class WrongType {
        public WrongType() {
            CREATED.incrementAndGet();
        }
    }

    public static final class Unmarked implements Point {
    }

    @ExtensionRealization
    public static final class Parameterized implements Point {
        public Parameterized(String unused) {
            CREATED.incrementAndGet();
        }
    }
}
