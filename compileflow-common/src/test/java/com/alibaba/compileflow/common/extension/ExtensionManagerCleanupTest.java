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
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class ExtensionManagerCleanupTest {
    private static final List<String> CLOSED = new CopyOnWriteArrayList<>();
    private static IllegalStateException ordinaryFailure;
    private static AssertionError fatalFailure;
    private static InterruptedException interruptedFailure;
    @TempDir
    Path directory;

    @BeforeEach
    void resetFailures() {
        CLOSED.clear();
        ordinaryFailure = new IllegalStateException("ordinary close failure");
        fatalFailure = new AssertionError("fatal extension failure");
        interruptedFailure = new InterruptedException("interrupted close");
    }

    @Test
    void laterErrorRemainsPrimaryAndEveryOwnedInstanceIsClosed() throws Exception {
        writeDeclarations(AGoodExtension.class, BErrorExtension.class, ZFailingExtension.class);
        try (URLClassLoader loader = loader();
                ExtensionManager manager = new ExtensionManager(loader)) {
            manager.getExtensions("cleanup", CleanupPoint.class);
            assertThatThrownBy(manager::close).isSameAs(fatalFailure);
            assertThat(fatalFailure.getSuppressed()).containsExactly(ordinaryFailure);
            assertThat(CLOSED).containsExactly("ordinary", "error", "good");
        }
        assertThat(CLOSED).hasSize(3);
    }

    @Test
    void interruptedCloseRestoresInterruptionAfterAttemptingTheRemainingInstances() throws Exception {
        boolean initiallyInterrupted = Thread.interrupted();
        try {
            writeDeclarations(AGoodExtension.class, ZInterruptedExtension.class);
            try (URLClassLoader loader = loader();
                    ExtensionManager manager = new ExtensionManager(loader)) {
                manager.getExtensions("cleanup", CleanupPoint.class);
                assertThatThrownBy(manager::close)
                    .isInstanceOf(IllegalStateException.class)
                    .satisfies(thrown -> assertThat(thrown.getCause()).isSameAs(interruptedFailure));
                assertThat(Thread.currentThread().isInterrupted()).isTrue();
                assertThat(CLOSED).containsExactly("interrupted", "good");
            }
        } finally {
            Thread.interrupted();
            if (initiallyInterrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Test
    void constructorFailureAndCleanupCanThrowTheSameErrorWithoutSelfSuppression() throws Exception {
        writeDeclarations(SameErrorExtension.class, ZConstructorError.class);
        try (URLClassLoader loader = loader();
                ExtensionManager manager = new ExtensionManager(loader)) {
            assertThatThrownBy(() -> manager.getExtensions("cleanup", CleanupPoint.class)).isSameAs(fatalFailure);
            assertThat(fatalFailure.getSuppressed()).isEmpty();
            assertThat(CLOSED).isEmpty();
            assertThatThrownBy(manager::close).isSameAs(fatalFailure);
            assertThat(fatalFailure.getSuppressed()).isEmpty();
            assertThat(CLOSED).containsExactly("same-error");
            assertThatThrownBy(() -> manager.getExtensions("cleanup", CleanupPoint.class)).hasMessageContaining(
                    "closed");
        }
    }

    private URLClassLoader loader() throws Exception {
        return new URLClassLoader(new URL[] {directory.toUri().toURL()}, getClass().getClassLoader());
    }

    private void writeDeclarations(Class<?>... implementations) throws Exception {
        Path service = directory.resolve("META-INF/services/" + Extension.class.getName());
        Files.createDirectories(service.getParent());
        Files.writeString(service,
                java.util.Arrays.stream(implementations).map(Class::getName).collect(java.util.stream.Collectors.joining(
                        "\n")));
    }

    public interface CleanupPoint extends Extension<ExtensionContext> {
        @ExtensionPoint(code = "cleanup")
        default void operation() {}
    }

    @ExtensionRealization
    public static final class ZConstructorError implements CleanupPoint {
        public ZConstructorError() {
            throw fatalFailure;
        }
    }

    @ExtensionRealization
    public static final class AGoodExtension implements CleanupPoint, AutoCloseable {
        @Override
        public void close() {
            CLOSED.add("good");
        }
    }

    @ExtensionRealization
    public static final class BErrorExtension implements CleanupPoint, AutoCloseable {
        @Override
        public void close() {
            CLOSED.add("error");
            throw fatalFailure;
        }
    }

    @ExtensionRealization
    public static final class ZFailingExtension implements CleanupPoint, AutoCloseable {
        @Override
        public void close() {
            CLOSED.add("ordinary");
            throw ordinaryFailure;
        }
    }

    // Deliberately throws InterruptedException to verify that manager cleanup restores interruption.
    @SuppressWarnings("try")
    @ExtensionRealization
    public static final class ZInterruptedExtension implements CleanupPoint, AutoCloseable {
        @Override
        public void close() throws InterruptedException {
            CLOSED.add("interrupted");
            throw interruptedFailure;
        }
    }

    @ExtensionRealization
    public static final class SameErrorExtension implements CleanupPoint, AutoCloseable {
        @Override
        public void close() {
            CLOSED.add("same-error");
            throw fatalFailure;
        }
    }
}
