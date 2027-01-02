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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.JarURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.net.URLClassLoader;
import java.net.URLConnection;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;

/**
 * Exposes application-loader class bytes to javac without transferring ownership of that loader.
 *
 * <p>The same file-manager contract is used for generated-class compilation and attributed source
 * analysis. The standard classpath and loader resources discover binary names only; the selected
 * application loader is the sole authority for their class bytes and visibility. This preserves
 * multi-release JAR selection and prevents discovery paths from expanding runtime dependencies.
 *
 * <p>Javac closes closeable loaders returned for annotation processing when a task completes,
 * so this adapter resolves resources directly and never returns the caller-owned loader.</p>
 *
 * @author yusu
 */
public final class ClassLoaderJavaFileManager extends ForwardingJavaFileManager<StandardJavaFileManager> {
    private final ClassLoader parentClassLoader;
    private final Map<String, BytecodeFileObject> outputs = new LinkedHashMap<>();

    public ClassLoaderJavaFileManager(StandardJavaFileManager delegate, ClassLoader parentClassLoader)
            throws IOException {
        super(delegate);
        this.parentClassLoader = Objects.requireNonNull(parentClassLoader, "parentClassLoader");
        addLoaderDiscoveryPaths(delegate);
    }

    private void addLoaderDiscoveryPaths(StandardJavaFileManager delegate) throws IOException {
        Set<Path> discoveryPaths = new LinkedHashSet<>();
        Iterable<? extends Path> standardPaths = delegate.getLocationAsPaths(StandardLocation.CLASS_PATH);
        if (standardPaths != null) {
            standardPaths.forEach(discoveryPaths::add);
        }
        for (ClassLoader loader = parentClassLoader; loader != null; loader = loader.getParent()) {
            if (!(loader instanceof URLClassLoader urlLoader)) {
                continue;
            }
            for (URL resource : urlLoader.getURLs()) {
                if (!"file".equalsIgnoreCase(resource.getProtocol())) {
                    continue;
                }
                try {
                    discoveryPaths.add(Path.of(resource.toURI()));
                } catch (URISyntaxException invalidUri) {
                    throw new IOException("Invalid classpath discovery URL: " + resource, invalidUri);
                }
            }
        }
        delegate.setLocationFromPaths(StandardLocation.CLASS_PATH, discoveryPaths);
    }

    private static void collectPackageResources(Enumeration<URL> resources, String packageName, String packagePath,
            boolean recurse, Set<String> visitedResources, Set<String> names) throws IOException {
        while (resources.hasMoreElements()) {
            URL resource = resources.nextElement();
            if ("file".equalsIgnoreCase(resource.getProtocol())) {
                if (visitedResources.add(resource.toExternalForm())) {
                    collectDirectoryClasses(resource, packageName, recurse, names);
                }
            } else {
                collectArchiveClasses(resource, packagePath, recurse, visitedResources, names);
            }
        }
    }

    private static void collectDirectoryClasses(URL resource, String packageName, boolean recurse, Set<String> names)
            throws IOException {
        Path directory;
        try {
            directory = Path.of(resource.toURI());
        } catch (URISyntaxException invalidUri) {
            throw new IOException("Invalid classpath directory URL: " + resource, invalidUri);
        }
        if (Files.isRegularFile(directory)) {
            directory = directory.getParent();
        }
        if (directory == null || !Files.isDirectory(directory)) {
            return;
        }
        try (Stream<Path> paths = recurse ? Files.walk(directory) : Files.list(directory)) {
            Iterator<Path> candidates = paths
                .filter(Files::isRegularFile)
                .filter(path -> {
                    Path fileName = path.getFileName();
                    return fileName != null && fileName.toString().endsWith(JavaFileObject.Kind.CLASS.extension);
                })
                .iterator();
            while (candidates.hasNext()) {
                Path path = candidates.next();
                String relative =
                        directory.relativize(path).toString().replace(path.getFileSystem().getSeparator(), ".");
                String binaryName = packageName + '.' + stripClassSuffix(relative);
                names.add(binaryName);
            }
        }
    }

    private static void collectArchiveClasses(URL resource, String packagePath, boolean recurse,
            Set<String> visitedResources, Set<String> names) throws IOException {
        URLConnection connection = resource.openConnection();
        if (!(connection instanceof JarURLConnection archiveConnection)) {
            return;
        }
        String prefix = packagePath;
        if (!prefix.endsWith("/")) {
            prefix += '/';
        }
        URL archiveRoot = independentArchiveRoot(archiveConnection);
        // The same archive can answer for the package, its directory and package-info.class.
        if (!visitedResources.add(archiveRoot.toExternalForm())) {
            return;
        }
        URLConnection rootConnection = archiveRoot.openConnection();
        if (!(rootConnection instanceof JarURLConnection ownedConnection)) {
            return;
        }
        rootConnection.setUseCaches(false);
        try (JarFile archive = ownedConnection.getJarFile()) {
            Enumeration<JarEntry> entries = archive.entries();
            while (entries.hasMoreElements()) {
                JarEntry entry = entries.nextElement();
                String entryName = entry.getName();
                if (entry.isDirectory() || !entryName.startsWith(prefix)
                        || !entryName.endsWith(JavaFileObject.Kind.CLASS.extension)) {
                    continue;
                }
                String relative = entryName.substring(prefix.length());
                if (!recurse && relative.indexOf('/') >= 0) {
                    continue;
                }
                String binaryName = stripClassSuffix(entryName).replace('/', '.');
                names.add(binaryName);
            }
        }
    }

    private static URL independentArchiveRoot(JarURLConnection packageConnection) throws IOException {
        String root = "jar:" + packageConnection.getJarFileURL().toExternalForm() + "!/";
        try {
            return URI.create(root).toURL();
        } catch (IllegalArgumentException invalidUri) {
            throw new IOException("Invalid classpath archive URL: " + root, invalidUri);
        }
    }

    private static URI memoryUri(String binaryName, JavaFileObject.Kind kind) {
        return URI.create("mem:///" + binaryName.replace('.', '/') + kind.extension);
    }

    private static String classResourceName(String binaryName) {
        return binaryName.replace('.', '/') + JavaFileObject.Kind.CLASS.extension;
    }

    private static String stripClassSuffix(String value) {
        return value.substring(0, value.length() - JavaFileObject.Kind.CLASS.extension.length());
    }

    @Override
    public JavaFileObject getJavaFileForInput(Location location, String className, JavaFileObject.Kind kind)
            throws IOException {
        if (location != StandardLocation.CLASS_PATH || kind != JavaFileObject.Kind.CLASS) {
            return super.getJavaFileForInput(location, className, kind);
        }
        return selectedClass(className);
    }

    @Override
    public Iterable<JavaFileObject> list(Location location, String packageName, Set<JavaFileObject.Kind> kinds,
            boolean recurse) throws IOException {
        Iterable<JavaFileObject> standardFiles = super.list(location, packageName, kinds, recurse);
        if (location != StandardLocation.CLASS_PATH || !kinds.contains(JavaFileObject.Kind.CLASS)) {
            return standardFiles;
        }

        Map<String, JavaFileObject> filesByName = new LinkedHashMap<>();
        Set<String> names = new LinkedHashSet<>();
        for (JavaFileObject file : standardFiles) {
            names.add(inferBinaryName(location, file));
        }
        names.addAll(listParentClasses(packageName, recurse));
        for (String name : names) {
            ClassLoaderFileObject selected = selectedClass(name);
            if (selected != null) {
                filesByName.put(name, selected);
            }
        }
        return List.copyOf(filesByName.values());
    }

    private ClassLoaderFileObject selectedClass(String binaryName) {
        URL resource = parentClassLoader.getResource(classResourceName(binaryName));
        return resource == null ? null : new ClassLoaderFileObject(binaryName, resource);
    }

    @Override
    public JavaFileObject getJavaFileForOutput(Location location, String className, JavaFileObject.Kind kind,
            FileObject sibling) {
        BytecodeFileObject output = new BytecodeFileObject(className, kind);
        outputs.put(className, output);
        return output;
    }

    @Override
    public String inferBinaryName(Location location, JavaFileObject file) {
        if (file instanceof BytecodeFileObject bytecode) {
            return bytecode.binaryName;
        }
        if (file instanceof ClassLoaderFileObject classpathFile) {
            return classpathFile.binaryName;
        }
        return super.inferBinaryName(location, file);
    }

    CompiledClasses compiledClasses() {
        Map<String, byte[]> classes = new LinkedHashMap<>(outputs.size());
        for (BytecodeFileObject classFile : outputs.values()) {
            classes.put(classFile.binaryName, classFile.copyBytes());
        }
        return CompiledClasses.copyOf(classes);
    }

    private Set<String> listParentClasses(String packageName, boolean recurse) throws IOException {
        String packagePath = packageName.replace('.', '/');
        Set<String> visitedResources = new LinkedHashSet<>();
        Set<String> names = new LinkedHashSet<>();
        collectPackageResources(parentClassLoader.getResources(packagePath), packageName, packagePath, recurse,
                visitedResources, names);
        collectPackageResources(parentClassLoader.getResources(packagePath + '/'), packageName, packagePath, recurse,
                visitedResources, names);
        collectPackageResources(parentClassLoader.getResources(packagePath + "/package-info.class"), packageName,
                packagePath, recurse, visitedResources, names);
        return names;
    }

    private static final class BytecodeFileObject extends SimpleJavaFileObject {
        private final String binaryName;
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        private BytecodeFileObject(String binaryName, Kind kind) {
            super(memoryUri(binaryName, kind), kind);
            this.binaryName = binaryName;
        }

        @Override
        public OutputStream openOutputStream() {
            return bytes;
        }

        private byte[] copyBytes() {
            return bytes.toByteArray();
        }
    }

    private static final class ClassLoaderFileObject extends SimpleJavaFileObject {
        private final String binaryName;
        private final URL resource;
        private byte[] bytes;

        private ClassLoaderFileObject(String binaryName, URL resource) {
            super(memoryUri(binaryName, Kind.CLASS), Kind.CLASS);
            this.binaryName = binaryName;
            this.resource = resource;
        }

        private static byte[] readResource(URL resource) throws IOException {
            URLConnection connection = resource.openConnection();
            connection.setUseCaches(false);
            try (InputStream input = connection.getInputStream()) {
                return input.readAllBytes();
            }
        }

        @Override
        public synchronized InputStream openInputStream() throws IOException {
            // Javac lists entire packages but only reads the symbols referenced by the source.
            if (bytes == null) {
                bytes = readResource(resource);
            }
            return new ByteArrayInputStream(bytes);
        }
    }
}
