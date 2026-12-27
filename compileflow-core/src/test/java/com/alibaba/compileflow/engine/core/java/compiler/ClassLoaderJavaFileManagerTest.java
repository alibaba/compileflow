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
import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.jar.JarOutputStream;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ClassLoaderJavaFileManagerTest {
    @TempDir
    private Path directory;

    @Test
    void listingAPackageDoesNotReadUnreferencedClassFiles() throws Exception {
        String unused = LaterDependency.class.getName();
        String entry = unused.replace('.', '/') + ".class";
        URL unreadable = new URL(null, "test:/" + entry, new URLStreamHandler() {
            @Override
            protected URLConnection openConnection(URL url) throws IOException {
                throw new IOException("Unused class was opened");
            }
        });
        ClassLoader parent = new ClassLoader(getClass().getClassLoader()) {
            @Override
            public URL getResource(String name) {
                return entry.equals(name) ? unreadable : super.getResource(name);
            }
        };
        try (StandardJavaFileManager standard =
                ToolProvider.getSystemJavaCompiler().getStandardFileManager(null, null, null)) {
            ClassLoaderJavaFileManager files = new ClassLoaderJavaFileManager(standard, parent);
            var listed = files.list(StandardLocation.CLASS_PATH, getClass().getPackageName(),
                    Set.of(JavaFileObject.Kind.CLASS), false);
            assertThat(listed)
                .extracting(file -> files.inferBinaryName(StandardLocation.CLASS_PATH, file))
                .contains(unused, FirstDependency.class.getName());
            JavaFileObject selected =
                    files.getJavaFileForInput(StandardLocation.CLASS_PATH, unused, JavaFileObject.Kind.CLASS);
            assertThatThrownBy(selected::openInputStream).isInstanceOf(IOException.class).hasMessage(
                    "Unused class was opened");
        }
    }

    @Test
    void closesItsArchiveConnectionWithoutClosingTheApplicationLoader() throws Exception {
        Path archive = directory.resolve("application.jar");
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(archive))) {
            addClass(output, FirstDependency.class);
            addClass(output, LaterDependency.class);
        }
        String laterName = LaterDependency.class.getName();
        String laterEntry = laterName.replace('.', '/') + ".class";
        URL resource = URI.create("jar:" + archive.toUri() + "!/" + laterEntry).toURL();
        AtomicReference<JarFile> connectionArchive = new AtomicReference<>();
        URL observedResource = observeArchive(resource, connectionArchive);

        try (URLClassLoader parent =
                new URLClassLoader(new URL[] {archive.toUri().toURL()}, ClassLoader.getPlatformClassLoader()) {
            @Override
            public URL getResource(String name) {
                return laterEntry.equals(name) ? observedResource : super.getResource(name);
            }
        };
                StandardJavaFileManager standard =
                ToolProvider.getSystemJavaCompiler().getStandardFileManager(null, null, null)) {
            assertThat(parent.loadClass(FirstDependency.class.getName()).getClassLoader()).isSameAs(parent);
            ClassLoaderJavaFileManager files = new ClassLoaderJavaFileManager(standard, parent);
            JavaFileObject selected =
                    files.getJavaFileForInput(StandardLocation.CLASS_PATH, laterName, JavaFileObject.Kind.CLASS);
            assertThat(connectionArchive.get()).isNull();
            try (InputStream input = selected.openInputStream()) {
                assertThat(input.readAllBytes()).isNotEmpty();
            }

            assertThat(connectionArchive.get()).isNotNull();
            JarFile firstRead = connectionArchive.get();
            try (InputStream input = selected.openInputStream()) {
                assertThat(input.readAllBytes()).isNotEmpty();
            }
            assertThat(connectionArchive.get()).isSameAs(firstRead);
            assertThatThrownBy(() -> connectionArchive.get().getJarEntry(laterEntry)).isInstanceOf(
                    IllegalStateException.class);
            // This class has not been loaded yet, so a cached Class cannot conceal a closed parent archive.
            assertThat(parent.loadClass(laterName).getClassLoader()).isSameAs(parent);
        } finally {
            if (connectionArchive.get() != null) {
                connectionArchive.get().close();
            }
        }
    }

    private static URL observeArchive(URL resource, AtomicReference<JarFile> archive) throws IOException {
        return new URL(null, resource.toExternalForm(), new URLStreamHandler() {
            @Override
            protected URLConnection openConnection(URL url) throws IOException {
                JarURLConnection delegate = (JarURLConnection) resource.openConnection();
                return new URLConnection(url) {
                    @Override
                    public void connect() throws IOException {
                        if (!connected) {
                            delegate.setUseCaches(getUseCaches());
                            delegate.connect();
                            archive.set(delegate.getJarFile());
                            connected = true;
                        }
                    }

                    @Override
                    public InputStream getInputStream() throws IOException {
                        connect();
                        return delegate.getInputStream();
                    }
                };
            }
        });
    }

    private static void addClass(JarOutputStream archive, Class<?> type) throws IOException {
        String entry = type.getName().replace('.', '/') + ".class";
        archive.putNextEntry(new JarEntry(entry));
        try (InputStream input = type.getClassLoader().getResourceAsStream(entry)) {
            assertThat(input).isNotNull();
            input.transferTo(archive);
        }
        archive.closeEntry();
    }

    public static final class FirstDependency {
    }

    public static final class LaterDependency {
    }
}
