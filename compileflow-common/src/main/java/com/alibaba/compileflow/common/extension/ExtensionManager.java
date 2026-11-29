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

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceConfigurationError;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Owns declared extensions without a container or a list of supported interfaces.
 *
 * <p>Implementations are declared using the standard {@code META-INF/services/} resource for
 * {@link Extension}. Service loading discovers types without creating instances. Each implementation
 * must be a public concrete {@link ExtensionRealization} with a public no-argument constructor.
 * Operations are discovered from all of its implemented extension interfaces.
 *
 * <p>Method-level {@link ExtensionPoint#code()} declarations identify operations. Implementations
 * are ordered by descending priority, then binary name. Objects are constructed on first lookup
 * through public no-argument constructors. One successfully initialized object per implementation
 * class is reused across operations within a manager; failed construction or initialization may be
 * retried by a later lookup. Dynamic applicability belongs to {@link ExtensionInvoker}, and is never
 * cached as a manager-wide winner.
 *
 * <p>The owner must stop using its extensions before closing this manager. Closeable objects are
 * closed once in reverse successful initialization order. A failed initialization closes only its
 * failed instance; the owner decides when to close the manager and its other instances.
 */
public final class ExtensionManager implements AutoCloseable {
    private static final Comparator<Class<?>> ORDER =
            Comparator.<Class<?>>comparingInt(ExtensionManager::priority).reversed().thenComparing(Class::getName);

    private static int priority(Class<?> type) {
        return type.getAnnotation(ExtensionRealization.class).priority();
    }

    private final Map<String, Operation> operations;
    private final Map<Class<?>, Extension<?>> instances = new LinkedHashMap<>();
    private final Set<Class<?>> initializing = new HashSet<>();
    private final ExtensionResources resources;
    private boolean closed;

    /**
     * Reads declaration metadata. No implementation is constructed until it is requested.
     * @param classLoader loader for extension service declarations and classes
     */
    public ExtensionManager(ClassLoader classLoader) {
        this(classLoader, ExtensionResources.empty());
    }

    /**
     * Reads declarations with component-local borrowed resources. Implementations are still
     * discovered and constructed exclusively by this manager, then initialized before publication.
     * @param classLoader loader for extension service declarations and classes
     * @param resources immutable application-owned collaborators, never closed by this manager
     */
    public ExtensionManager(ClassLoader classLoader, ExtensionResources resources) {
        Objects.requireNonNull(classLoader, "classLoader");
        this.resources = Objects.requireNonNull(resources, "resources");
        Map<String, Method> declarations = new LinkedHashMap<>();
        Map<String, Set<Class<?>>> candidates = new LinkedHashMap<>();
        try {
            Class<?> extensionType = Extension.class;
            ServiceLoader
                .load(extensionType, classLoader)
                .stream()
                .forEach(provider -> {
                    Class<?> implementation = provider.type();
                    if (!Extension.class.isAssignableFrom(implementation) || implementation.isInterface()
                            || Modifier.isAbstract(implementation.getModifiers())
                            || !Modifier.isPublic(implementation.getModifiers())
                            || implementation.getAnnotation(ExtensionRealization.class) == null) {
                        throw invalid(
                                "Extension must be a public concrete @ExtensionRealization: " + implementation.getName());
                    }
                    try {
                        implementation.getConstructor();
                    } catch (NoSuchMethodException failure) {
                        throw invalid("A public no-argument constructor is required for " + implementation.getName(),
                                failure);
                    }
                    Map<String, Method> methods = new LinkedHashMap<>();
                    Set<Class<?>> visited = new HashSet<>();
                    for (Class<?> type = implementation; type != null; type = type.getSuperclass()) {
                        for (Class<?> point : type.getInterfaces()) {
                            if (Extension.class.isAssignableFrom(point)) {
                                collectPoints(point, visited, methods);
                            }
                        }
                    }
                    if (methods.isEmpty()) {
                        throw invalid("Extension has no @ExtensionPoint methods: " + implementation.getName());
                    }
                    methods.forEach((code, method) -> {
                        Method previous = declarations.putIfAbsent(code, method);
                        if (previous != null && !previous.equals(method)) {
                            throw invalid(
                                    "Duplicate extension operation code '" + code + "': " + previous + " and " + method);
                        }
                        candidates
                            .computeIfAbsent(code, ignored -> new LinkedHashSet<>())
                            .add(implementation);
                    });
                });
        } catch (ServiceConfigurationError | LinkageError failure) {
            throw invalid("Cannot discover extension implementations", failure);
        }
        Map<String, Operation> resolved = new LinkedHashMap<>();
        candidates.forEach((code, types) -> resolved.put(code,
                new Operation(declarations.get(code).getDeclaringClass(), types.stream().sorted(ORDER).toList())));
        operations = Collections.unmodifiableMap(resolved);
    }

    private static void collectPoints(Class<?> point, Set<Class<?>> visited, Map<String, Method> methods) {
        if (!visited.add(point)) {
            return;
        }
        for (Method method : point.getDeclaredMethods()) {
            // javac copies operation annotations to bridges; they are not independent declarations.
            if (method.isBridge()) {
                continue;
            }
            ExtensionPoint declaration = method.getAnnotation(ExtensionPoint.class);
            if (declaration == null) {
                continue;
            }
            String code = declaration.code();
            if (code.isBlank() || !code.equals(code.trim()) || Modifier.isStatic(method.getModifiers())
                    || !Modifier.isPublic(method.getModifiers())) {
                throw invalid("An extension operation must be public, non-static and have a canonical code: " + method);
            }
            Method previous = methods.putIfAbsent(code, method);
            if (previous != null && !previous.equals(method)) {
                throw invalid("Duplicate extension operation code '" + code + "': " + previous + " and " + method);
            }
        }
        for (Class<?> parent : point.getInterfaces()) {
            collectPoints(parent, visited, methods);
        }
    }

    private record Operation(Class<?> declaringType, List<Class<?>> candidates) {}

    private synchronized List<Class<?>> candidateTypes(String code, Class<?> type) {
        Objects.requireNonNull(code, "code");
        ensureOpen();
        Operation operation = operations.get(code);
        if (operation == null || !operation.declaringType().isAssignableFrom(type)) {
            return List.of();
        }
        return operation.candidates().stream().filter(type::isAssignableFrom).toList();
    }

    // Context predicates are application code: evaluate them without the manager monitor.
    <T extends Extension<?>> T findFirst(String code, Class<T> type, Predicate<? super T> supported) {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(supported, "supported");
        for (Class<?> implementation : candidateTypes(code, type)) {
            T candidate = type.cast(instance(implementation));
            if (supported.test(candidate)) {
                return candidate;
            }
        }
        return null;
    }

    private void ensureOpen() {
        if (closed) {
            throw new IllegalStateException("Extension manager is closed");
        }
    }

    private synchronized Extension<?> instance(Class<?> implementation) {
        ensureOpen();
        if (initializing.contains(implementation)) {
            throw invalid("Recursive extension initialization: " + implementation.getName());
        }
        Extension<?> existing = instances.get(implementation);
        if (existing != null) {
            return existing;
        }
        initializing.add(implementation);
        Extension<?> created = null;
        try {
            created = create(implementation);
            if (closed) {
                throw invalid("Extension manager was closed during construction");
            }
            try {
                created.initialize(resources);
            } catch (RuntimeException failure) {
                throw invalid("Extension initialization failed: " + implementation.getName(), failure);
            }
            if (closed) {
                throw invalid("Extension manager was closed during initialization");
            }
            instances.put(implementation, created);
            return created;
        } catch (RuntimeException | Error failure) {
            closeFailedInstance(created, failure);
            throw failure;
        } finally {
            initializing.remove(implementation);
        }
    }

    private static void closeFailedInstance(Extension<?> instance, Throwable failure) {
        if (instance instanceof AutoCloseable closeable) {
            boolean interrupted = Thread.currentThread().isInterrupted();
            try {
                closeable.close();
            } catch (Throwable cleanupFailure) {
                interrupted |= cleanupFailure instanceof InterruptedException;
                if (failure != cleanupFailure) {
                    failure.addSuppressed(cleanupFailure);
                }
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }

    /**
     * Returns the typed candidates for an operation. The requested type must declare or inherit
     * the operation. Context predicates are not evaluated.
     * @param code operation code
     * @param type operation interface
     * @param <T> extension type
     * @return immutable ordered candidates
     */
    public synchronized <T extends Extension<?>> List<T> getExtensions(String code, Class<T> type) {
        Objects.requireNonNull(type, "type");
        List<T> result = new ArrayList<>();
        for (Class<?> implementation : candidateTypes(code, type)) {
            result.add(type.cast(instance(implementation)));
        }
        return List.copyOf(result);
    }

    /**
     * Returns the unique highest-priority candidate for an operation without an applicability context.
     * A tie at the highest priority is a configuration error. Only the selected candidate is initialized.
     * Use the ordered candidate list or ExtensionInvoker for intentional first-match selection.
     * @param code operation code
     * @param type operation interface
     * @param <T> extension type
     * @return selected candidate, or null when absent
     */
    public <T extends Extension<?>> T getExtension(String code, Class<T> type) {
        Objects.requireNonNull(type, "type");
        List<Class<?>> candidates = candidateTypes(code, type);
        if (candidates.isEmpty()) {
            return null;
        }
        Class<?> winner = candidates.get(0);
        if (candidates.size() > 1 && priority(winner) == priority(candidates.get(1))) {
            throw ambiguous(code, winner, candidates.get(1));
        }
        return type.cast(instance(winner));
    }

    /**
     * Groups operation candidates by a business key, selecting its unique highest-priority implementation.
     * Business keys belong to the SPI and are independent of the framework operation code.
     * @param code operation code
     * @param type operation interface
     * @param key extracts and validates the domain key
     * @param <T> extension type
     * @return immutable bindings in declared order
     */
    public <T extends Extension<?>> Map<String, T> getNamedExtensions(String code, Class<T> type,
            Function<? super T, String> key) {
        Objects.requireNonNull(key, "key");
        Map<String, T> result = new LinkedHashMap<>();
        for (T candidate : getExtensions(code, type)) {
            String name = key.apply(candidate);
            if (name == null || name.isBlank() || !name.equals(name.trim())) {
                throw invalid("A canonical business key is required for " + type.getName());
            }
            T winner = result.putIfAbsent(name, candidate);
            if (winner != null && priority(winner.getClass()) == priority(candidate.getClass())) {
                throw ambiguous(code + " [" + name + "]", winner.getClass(), candidate.getClass());
            }
        }
        return Collections.unmodifiableMap(result);
    }

    private static ExtensionException ambiguous(String selection, Class<?> first, Class<?> second) {
        return invalid(
                "Ambiguous highest-priority extension for " + selection + ": " + first.getName() + " and "
                + second.getName() + " (priority " + priority(first) + ")");
    }

    private static Extension<?> create(Class<?> implementation) {
        try {
            return (Extension<?>) implementation.getConstructor().newInstance();
        } catch (InvocationTargetException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw invalid("Extension constructor failed: " + implementation.getName(), cause);
        } catch (ReflectiveOperationException | LinkageError failure) {
            throw invalid("Cannot construct extension " + implementation.getName(), failure);
        }
    }

    /**
     * Closes all successfully initialized instances once, in reverse initialization order,
     * and prohibits further lookup.
     */
    @Override
    public synchronized void close() {
        if (closed && instances.isEmpty()) {
            return;
        }
        closed = true;
        List<Extension<?>> owned = new ArrayList<>(instances.values());
        instances.clear();
        Throwable failure = null;
        boolean interrupted = Thread.currentThread().isInterrupted();
        try {
            for (int index = owned.size() - 1; index >= 0; index--) {
                if (owned.get(index) instanceof AutoCloseable closeable) {
                    try {
                        closeable.close();
                    } catch (Throwable exception) {
                        if (exception instanceof InterruptedException) {
                            interrupted = true;
                        }
                        if (failure == null) {
                            failure = exception;
                        } else if (failure != exception) {
                            if (exception instanceof Error && !(failure instanceof Error)) {
                                exception.addSuppressed(failure);
                                failure = exception;
                            } else {
                                failure.addSuppressed(exception);
                            }
                        }
                    }
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        if (failure instanceof Error error) {
            throw error;
        }
        if (failure != null) {
            throw new IllegalStateException("Failed to close manager-owned extensions", failure);
        }
    }

    private static ExtensionException invalid(String message) {
        return new ExtensionException(message);
    }

    private static ExtensionException invalid(String message, Throwable cause) {
        return new ExtensionException(message, cause);
    }
}
