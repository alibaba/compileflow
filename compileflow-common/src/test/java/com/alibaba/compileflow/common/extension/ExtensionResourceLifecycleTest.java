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
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class ExtensionResourceLifecycleTest {
    private static final List<String> CONSTRUCTION_EVENTS = new ArrayList<>();
    private static Runnable constructorCallback = () -> {};
    @TempDir
    Path directory;

    @Test
    @SuppressWarnings("try")
    void sameDeclarationUsesEachManagersResourcesAndInitializesOnceAcrossOperations() throws Exception {
        Borrowed firstResource = new Borrowed();
        Borrowed secondResource = new Borrowed();
        try (URLClassLoader loader = loader(Initialized.class);
                ExtensionManager first = manager(loader, firstResource);
                ExtensionManager second = manager(loader, secondResource)) {
            Initialized firstExtension = (Initialized) first.getExtension(Point.CODE, Point.class);
            Initialized secondExtension = (Initialized) second.getExtension(Point.CODE, Point.class);
            assertThat(firstExtension).isNotSameAs(secondExtension);
            assertThat(firstExtension.resource).isSameAs(firstResource);
            assertThat(secondExtension.resource).isSameAs(secondResource);
            assertThat(first.getExtension(OtherPoint.CODE, OtherPoint.class)).isSameAs(firstExtension);
            assertThat(first.getExtension(Point.CODE, Point.class)).isSameAs(firstExtension);
            assertThat(firstResource.events).containsExactly("initialize");
            assertThat(secondResource.events).containsExactly("initialize");
            first.close();
            assertThat(firstResource.events).containsExactly("initialize", "close");
            assertThat(second.getExtension(Point.CODE, Point.class)).isSameAs(secondExtension);
            assertThat(secondResource.events).containsExactly("initialize");
        }
        assertThat(secondResource.events).containsExactly("initialize", "close");
        assertThat(firstResource.closed).isZero();
        assertThat(secondResource.closed).isZero();
    }

    @Test
    void fixedSelectionDoesNotInitializeAnUnusedCandidateAndFailedLookupKeepsOtherInstances() throws Exception {
        Borrowed resource = new Borrowed();
        resource.failure = new IllegalStateException("initialization failed");
        try (URLClassLoader loader = loader(Initialized.class, Failing.class);
                ExtensionManager manager = manager(loader, resource)) {
            Point selected = manager.getExtension(Point.CODE, Point.class);
            assertThat(selected).isInstanceOf(Initialized.class);
            Point invoked = new ExtensionInvoker(manager).invokeFirst(Point.CODE, Point.class, extension -> extension);
            assertThat(invoked).isSameAs(selected);
            assertThat(resource.events).containsExactly("initialize");

            assertThatThrownBy(() -> manager.getExtensions(Point.CODE, Point.class))
                .isInstanceOf(ExtensionException.class)
                .hasCause(resource.failure);
            assertThat(resource.events).containsExactly("initialize", "failing initialize", "failing close");
            assertThat(manager.getExtension(OtherPoint.CODE, OtherPoint.class)).isSameAs(selected);
        }
        assertThat(resource.closed).isZero();
        assertThat(resource.events).containsExactly("initialize", "failing initialize", "failing close", "close");
    }

    @Test
    void contextualFirstInitializesOnlyCandidatesNeededForTheCurrentSelection() throws Exception {
        Borrowed resource = new Borrowed();
        resource.failure = new IllegalStateException("unused fallback initialization failed");
        try (URLClassLoader loader = loader(Initialized.class, Failing.class);
                ExtensionManager manager = manager(loader, resource)) {
            ExtensionInvoker invoker = new ExtensionInvoker(manager);
            ExtensionContext context = new ExtensionContext() {
            };
            Point selected = invoker.invokeFirst(context, Point.CODE, Point.class, candidate -> candidate);
            assertThat(selected).isInstanceOf(Initialized.class);
            assertThat(resource.events).containsExactly("initialize");

            resource.applies = false;
            assertThatThrownBy(() -> invoker.invokeFirst(context, Point.CODE, Point.class, candidate -> candidate))
                .isInstanceOf(ExtensionException.class)
                .hasCause(resource.failure);
            assertThat(resource.events).containsExactly("initialize", "failing initialize", "failing close");

            resource.applies = true;
            Point recovered = invoker.invokeFirst(context, Point.CODE, Point.class, candidate -> candidate);
            assertThat(recovered).isSameAs(selected);
            assertThat(resource.events).containsExactly("initialize", "failing initialize", "failing close");
        }
        assertThat(resource.events).containsExactly("initialize", "failing initialize", "failing close", "close");
    }

    @Test
    void fatalInitializationClosesItsOwnInstanceAndPreservesThePrimaryFailure() throws Exception {
        Borrowed resource = new Borrowed();
        resource.failure = new AssertionError("fatal initialization");
        resource.cleanupFailure = new IllegalStateException("failed cleanup");
        try (URLClassLoader loader = loader(Initialized.class, Failing.class);
                ExtensionManager manager = manager(loader, resource)) {
            assertThatThrownBy(() -> manager.getExtensions(Point.CODE, Point.class)).isSameAs(resource.failure);
            assertThat(resource.failure.getSuppressed()).containsExactly(resource.cleanupFailure);
            assertThat(resource.events).containsExactly("initialize", "failing initialize", "failing close");
            assertThat(manager.getExtension(OtherPoint.CODE, OtherPoint.class)).isInstanceOf(Initialized.class);
        }
        assertThat(resource.closed).isZero();
        assertThat(resource.events).containsExactly("initialize", "failing initialize", "failing close", "close");
    }

    @Test
    void recursiveLookupCannotObserveAPartiallyInitializedObject() throws Exception {
        Borrowed resource = new Borrowed();
        try (URLClassLoader loader = loader(Initialized.class);
                ExtensionManager manager = manager(loader, resource)) {
            resource.onInitialize = () -> manager.getExtension(OtherPoint.CODE, OtherPoint.class);
            assertThatThrownBy(() -> manager.getExtensions(Point.CODE, Point.class))
                .isInstanceOf(ExtensionException.class)
                .hasRootCauseMessage("Recursive extension initialization: " + Initialized.class.getName());
            assertThat(resource.events).containsExactly("initialize", "close");
        }
        assertThat(resource.closed).isZero();
    }

    @Test
    void managerClosedDuringInitializationCannotPublishTheClosedObject() throws Exception {
        Borrowed resource = new Borrowed();
        try (URLClassLoader loader = loader(Initialized.class);
                ExtensionManager manager = manager(loader, resource)) {
            resource.onInitialize = manager::close;
            assertThatThrownBy(() -> manager.getExtensions(Point.CODE, Point.class))
                .isInstanceOf(ExtensionException.class)
                .hasMessageContaining("closed during initialization");
            assertThat(resource.events).containsExactly("initialize", "close");
        }
    }

    @Test
    @SuppressWarnings("try")
    void managerClosedDuringConstructionClosesReturnedInstanceWithoutInitializingIt() throws Exception {
        CONSTRUCTION_EVENTS.clear();
        try (URLClassLoader loader = loader(ConstructionAware.class);
                ExtensionManager manager = new ExtensionManager(loader)) {
            constructorCallback = manager::close;
            assertThatThrownBy(() -> manager.getExtensions(Point.CODE, Point.class))
                .isInstanceOf(ExtensionException.class)
                .hasMessageContaining("closed during");
            assertThat(CONSTRUCTION_EVENTS).containsExactly("construct", "close");
            manager.close();
            assertThat(CONSTRUCTION_EVENTS).containsExactly("construct", "close");
        } finally {
            constructorCallback = () -> {};
        }
    }

    @Test
    void recursiveConstructionIsRejectedBeforeASecondObjectIsConstructed() throws Exception {
        CONSTRUCTION_EVENTS.clear();
        try (URLClassLoader loader = loader(ConstructionAware.class);
                ExtensionManager manager = new ExtensionManager(loader)) {
            constructorCallback = () -> manager.getExtensions(Point.CODE, Point.class);
            assertThatThrownBy(() -> manager.getExtensions(Point.CODE, Point.class))
                .isInstanceOf(ExtensionException.class)
                .hasRootCauseMessage("Recursive extension initialization: " + ConstructionAware.class.getName());
            assertThat(CONSTRUCTION_EVENTS).containsExactly("construct");
            assertThat(manager.getExtensions("unknown", Point.class)).isEmpty();
        } finally {
            constructorCallback = () -> {};
        }
    }

    private ExtensionManager manager(ClassLoader loader, Borrowed resource) {
        return new ExtensionManager(loader, ExtensionResources.builder().bind(Borrowed.class, resource).build());
    }

    private URLClassLoader loader(Class<?>... implementations) throws Exception {
        Path service = directory.resolve("META-INF/services/" + Extension.class.getName());
        Files.createDirectories(service.getParent());
        Files.writeString(service, Arrays
            .stream(implementations)
            .map(Class::getName)
            .collect(Collectors.joining("\n")));
        return new URLClassLoader(new URL[] {directory.toUri().toURL()}, getClass().getClassLoader());
    }

    private static final class Borrowed implements AutoCloseable {
        final List<String> events = new ArrayList<>();
        Throwable failure;
        RuntimeException cleanupFailure;
        Runnable onInitialize = () -> {};
        boolean applies = true;
        int closed;

        @Override
        public void close() {
            closed++;
        }
    }

    public interface Point extends Extension<ExtensionContext> {
        String CODE = "resource-lifecycle";

        @ExtensionPoint(code = CODE)
        default void operation() {}
    }

    public interface OtherPoint extends Extension<ExtensionContext> {
        String CODE = "resource-lifecycle-other";

        @ExtensionPoint(code = CODE)
        default void otherOperation() {}
    }

    @ExtensionRealization
    public static final class ConstructionAware implements Point, AutoCloseable {
        public ConstructionAware() {
            CONSTRUCTION_EVENTS.add("construct");
            if (CONSTRUCTION_EVENTS.size() > 1) {
                throw new IllegalStateException("Recursive construction escaped the initialization guard");
            }
            constructorCallback.run();
        }

        @Override
        public void initialize(ExtensionResources resources) {
            CONSTRUCTION_EVENTS.add("initialize");
        }

        @Override
        public void close() {
            CONSTRUCTION_EVENTS.add("close");
        }
    }

    @ExtensionRealization(priority = 2000)
    public static final class Initialized implements Point, OtherPoint, AutoCloseable {
        Borrowed resource;

        @Override
        public void initialize(ExtensionResources resources) {
            resource = resources.require(Borrowed.class);
            resource.events.add("initialize");
            resource.onInitialize.run();
        }

        @Override
        public boolean support(ExtensionContext context) {
            return resource.applies;
        }

        @Override
        public void close() {
            resource.events.add("close");
        }
    }

    @ExtensionRealization
    public static final class Failing implements Point, AutoCloseable {
        Borrowed resource;

        @Override
        public void initialize(ExtensionResources resources) {
            resource = resources.require(Borrowed.class);
            resource.events.add("failing initialize");
            if (resource.failure instanceof Error error) {
                throw error;
            }
            throw (RuntimeException) resource.failure;
        }

        @Override
        public void close() {
            resource.events.add("failing close");
            if (resource.cleanupFailure != null) {
                throw resource.cleanupFailure;
            }
        }
    }
}
