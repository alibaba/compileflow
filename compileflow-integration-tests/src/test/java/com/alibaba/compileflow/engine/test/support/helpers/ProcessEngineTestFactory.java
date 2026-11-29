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
package com.alibaba.compileflow.engine.test.support.helpers;

import com.alibaba.compileflow.engine.ProcessDataMapper;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.config.JavaDiagnosticsConfig;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.core.assembly.EngineAssembly;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.common.extension.Extension;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.spi.event.ProcessEvent;
import com.alibaba.compileflow.engine.spi.event.ProcessEventListener;
import com.alibaba.compileflow.engine.spi.execution.FailureContext;
import com.alibaba.compileflow.engine.spi.execution.FailureHandler;
import com.alibaba.compileflow.engine.spi.execution.FailureResolution;
import com.alibaba.compileflow.engine.spi.observability.TraceIdProvider;
import com.alibaba.compileflow.engine.spi.script.ScriptExecutor;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Creates test engines with optional generated-source export and isolated extension fixtures.
 *
 * <p>Fixtures use the same service declarations and no-argument construction as production.
 * Their delegates belong to one test class loader; no production registration API or global
 * fixture registry is involved.
 *
 * @author yusu
 */
public final class ProcessEngineTestFactory {
    public static final String DEBUG_ENABLED_PROPERTY = "compileflow.test.java-diagnostics.debug";
    public static final String DEBUG_OUTPUT_DIRECTORY_PROPERTY =
            "compileflow.test.java-diagnostics.debug-output-directory";
    private static final Path DEFAULT_DEBUG_OUTPUT_DIRECTORY = Path.of("target", "compileflow-debug");

    private ProcessEngineTestFactory() {
    }

    public static ProcessEngine create() {
        return ProcessEngineFactory.create(builder().build());
    }

    public static ProcessEngine create(ProcessEngineConfig config, Object... fixtures) {
        return create(config, new LocalRoutingState(), fixtures);
    }

    public static ProcessEngine create(ProcessEngineConfig config, LocalRoutingState routingState, Object... fixtures) {
        ProcessComponentResolver resolver = ProcessComponentResolver.disabled();
        List<Object> extensions = new ArrayList<>();
        boolean hasResolver = false;
        for (Object fixture : fixtures) {
            if (fixture instanceof ProcessComponentResolver candidate) {
                if (hasResolver) {
                    throw new IllegalArgumentException("Only one business component resolver is allowed");
                }
                resolver = candidate;
                hasResolver = true;
            } else {
                extensions.add(fixture);
            }
        }
        ProcessEngineConfig settings = withFixtures(config, extensions.toArray());
        return EngineAssembly.create(settings, EngineAssembly.assemble(settings, routingState, null, resolver));
    }

    /**
     * Adds test-only declared extensions while preserving all engine settings.
     */
    public static ProcessEngineConfig withFixtures(ProcessEngineConfig config, Object... fixtures) {
        if (fixtures.length == 0) {
            return config;
        }
        ProcessEngineConfig.Builder builder = ProcessEngineConfig
            .builder()
            .runtimeMode(config.getRuntimeMode())
            .maxCallDepth(config.getMaxCallDepth())
            .executors(config.getExecutorConfig())
            .maxResidentRuntimes(config.getMaxResidentRuntimes())
            .shutdownTimeout(config.getShutdownTimeout())
            .runtimeLoadTimeout(config.getRuntimeLoadTimeout())
            .javaDiagnostics(config.getJavaDiagnostics())
            .definitions(config.getDefinitionConfig())
            .observability(config.getObservabilityConfig())
            .extensionResources(config.getExtensionResources())
            .classLoader(new FixtureClassLoader(config.getClassLoader(), fixtures));
        if (config.getAliasRouteSource() != null) {
            builder.aliasRouteSource(config.getAliasRouteSource());
        }
        return builder.build();
    }

    public static ProcessDataMapper dataMapper(ProcessDataMapper delegate) {
        return delegate;
    }

    public static ProcessComponentResolver componentResolver(ProcessComponentResolver delegate) {
        return delegate;
    }

    public static ProcessEventListener eventListener(ProcessEventListener delegate) {
        return delegate;
    }

    public static TraceIdProvider traceIdProvider(TraceIdProvider delegate) {
        return delegate;
    }

    public static ScriptExecutor scriptExecutor(ScriptExecutor delegate) {
        return delegate;
    }

    /**
     * Called only by child-defined no-argument fixtures. Public visibility avoids nestmate access
     * between the test helper's parent loader and an isolated provider class.
     */
    public static <T> T fixture(Object provider, Class<T> type) {
        FixtureClassLoader loader = (FixtureClassLoader) provider.getClass().getClassLoader();
        return type.cast(loader.delegates.get(provider.getClass().getName()));
    }

    public static final class FixtureClassLoader extends ClassLoader {
        private static final String EXTENSION_SERVICE = "META-INF/services/" + Extension.class.getName();
        private final Map<String, Object> delegates = new LinkedHashMap<>();
        private final byte[] declarations;

        public FixtureClassLoader(ClassLoader parent, Object... fixtures) {
            super(parent);
            StringBuilder implementations = new StringBuilder();
            for (Object value : fixtures) {
                Class<?> point;
                Class<?> provider;
                if (value instanceof ProcessDataMapper) {
                    point = ProcessDataMapper.class;
                    provider = DataMapper.class;
                } else if (value instanceof ProcessEventListener) {
                    point = ProcessEventListener.class;
                    provider = EventListener.class;
                } else if (value instanceof TraceIdProvider) {
                    point = TraceIdProvider.class;
                    provider = TraceProvider.class;
                } else if (value instanceof ScriptExecutor) {
                    point = ScriptExecutor.class;
                    provider = ScriptProvider.class;
                } else if (value instanceof FailureHandler) {
                    point = FailureHandler.class;
                    provider = FailureProvider.class;
                } else {
                    throw new IllegalArgumentException("Unsupported test fixture: " + value.getClass().getName());
                }
                if (delegates.putIfAbsent(provider.getName(), value) != null) {
                    throw new IllegalArgumentException(
                            "One fixture per extension point is supported: " + point.getName());
                }
                implementations.append(provider.getName()).append('\n');
            }
            declarations = implementations.toString().getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public Enumeration<URL> getResources(String name) throws IOException {
            List<URL> result = Collections.list(super.getResources(name));
            if (name.equals(EXTENSION_SERVICE)) {
                result.add(new URL(null, "fixture:" + name, new URLStreamHandler() {
                    @Override
                    protected URLConnection openConnection(URL url) {
                        return new URLConnection(url) {
                            @Override
                            public void connect() {}

                            @Override
                            public InputStream getInputStream() {
                                return new ByteArrayInputStream(declarations);
                            }
                        };
                    }
                }));
            }
            return Collections.enumeration(result);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!delegates.containsKey(name)) {
                return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    try (InputStream source = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                        if (source == null) {
                            throw new ClassNotFoundException(name);
                        }
                        byte[] bytecode = source.readAllBytes();
                        loaded = defineClass(name, bytecode, 0, bytecode.length);
                    } catch (IOException failure) {
                        throw new ClassNotFoundException(name, failure);
                    }
                }
                if (resolve) {
                    resolveClass(loaded);
                }
                return loaded;
            }
        }
    }

    @ExtensionRealization
    public static final class DataMapper implements ProcessDataMapper {
        private final ProcessDataMapper delegate = fixture(this, ProcessDataMapper.class);

        @Override
        public Map<String, Object> toVariables(Object value) {
            return delegate.toVariables(value);
        }

        @Override
        public <T> T fromVariables(Map<String, ?> variables, Class<T> targetType) {
            return delegate.fromVariables(variables, targetType);
        }
    }

    @ExtensionRealization
    public static final class EventListener implements ProcessEventListener {
        private final ProcessEventListener delegate = fixture(this, ProcessEventListener.class);

        @Override
        public boolean support(ProcessEvent event) {
            return delegate.support(event);
        }

        @Override
        public void onEvent(ProcessEvent event) {
            delegate.onEvent(event);
        }
    }

    @ExtensionRealization
    public static final class TraceProvider implements TraceIdProvider {
        private final TraceIdProvider delegate = fixture(this, TraceIdProvider.class);

        @Override
        public String nextTraceId() {
            return delegate.nextTraceId();
        }
    }

    @ExtensionRealization
    public static final class ScriptProvider implements ScriptExecutor {
        private final ScriptExecutor delegate = fixture(this, ScriptExecutor.class);

        @Override
        public String language() {
            return delegate.language();
        }

        @Override
        public void validate(ScriptProgramSpec spec) {
            delegate.validate(spec);
        }

        @Override
        public ScriptProgram compile(ScriptProgramSpec spec) {
            return delegate.compile(spec);
        }

        @Override
        public Object evaluate(ScriptProgram program, Map<String, ?> context) {
            return delegate.evaluate(program, context);
        }
    }

    @ExtensionRealization
    public static final class FailureProvider implements FailureHandler {
        private final FailureHandler delegate = fixture(this, FailureHandler.class);

        @Override
        public String name() {
            return delegate.name();
        }

        @Override
        public FailureResolution handle(FailureContext context) {
            return delegate.handle(context);
        }
    }

    public static ProcessEngineConfig config() {
        return builder().build();
    }

    public static ProcessEngineConfig.Builder builder() {
        return ProcessEngineConfig.builder().javaDiagnostics(javaDiagnosticsConfig());
    }

    public static JavaDiagnosticsConfig javaDiagnosticsConfig() {
        JavaDiagnosticsConfig.Builder builder = JavaDiagnosticsConfig.builder();
        if (!Boolean.getBoolean(DEBUG_ENABLED_PROPERTY)) {
            return builder.build();
        }
        return builder
            .debugSymbols(JavaDiagnosticsConfig.DebugSymbols.FULL)
            .debugOutputDirectory(debugOutputDirectory())
            .debugBytecode(true)
            .build();
    }

    private static Path debugOutputDirectory() {
        String configured = System.getProperty(DEBUG_OUTPUT_DIRECTORY_PROPERTY);
        return configured == null || configured.isBlank() ? DEFAULT_DEBUG_OUTPUT_DIRECTORY : Path.of(configured);
    }
}
