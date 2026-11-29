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
package com.alibaba.compileflow.engine.core.source;

import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import com.alibaba.compileflow.engine.ProcessRef;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Default {@link ProcessDefinitionLoader} for inline and classpath definitions.
 *
 * @author yusu
 */
public final class DefaultProcessDefinitionLoader implements ProcessDefinitionLoader {
    private final ProcessDefinitionConfig definitionConfig;

    public DefaultProcessDefinitionLoader(ProcessDefinitionConfig definitionConfig) {
        this.definitionConfig = Objects.requireNonNull(definitionConfig, "definitionConfig");
    }

    private static void requireLocalClasspathLocation(String code, String resource, URL location) {
        String rejectedProtocol = rejectedClasspathProtocol(location.toExternalForm());
        if (rejectedProtocol != null) {
            throw new CompileFlowException.ResourceException(ErrorCode.CF_RESOURCE_003,
                    "Classpath process definitions must resolve to a supported local location: code=" + code
                    + ", resource=" + resource + ", protocol=" + rejectedProtocol, null);
        }
    }

    private static String rejectedClasspathProtocol(String externalForm) {
        String location = externalForm;
        while (location.regionMatches(true, 0, "jar:", 0, "jar:".length())) {
            location = location.substring("jar:".length());
        }
        int separator = location.indexOf(':');
        String protocol = separator <= 0 ? "<unknown>" : location.substring(0, separator).toLowerCase(Locale.ROOT);
        if (!protocol.equals("file") && !protocol.equals("jrt") && !protocol.equals("nested")) {
            return protocol;
        }
        try {
            URI uri = URI.create(location);
            String authority = uri.getRawAuthority();
            String path = uri.getPath();
            boolean localAuthority = authority == null || authority.isEmpty()
                    || protocol.equals("file") && authority.equalsIgnoreCase("localhost");
            // A file URL with a remote authority can open FTP; decoded UNC paths can open network shares.
            return localAuthority && path != null && path.startsWith("/") && !path.replace('\\', '/').startsWith("//")
                    ? null
                    : protocol;
        } catch (IllegalArgumentException invalidLocation) {
            return protocol;
        }
    }

    @Override
    public ProcessDefinitionSnapshot load(ProcessDefinition definition, ProcessRef.Version binding,
            ClassLoader classLoader) {
        ProcessDefinition source = Objects.requireNonNull(definition, "definition");
        ClassLoader lookupClassLoader = Objects.requireNonNull(classLoader, "classLoader");
        String code = source.code();
        if (binding != null && !binding.code().equals(code)) {
            throw new IllegalArgumentException("Version binding code and definition code must match");
        }
        DefinitionContent content = loadContent(source, lookupClassLoader);
        try {
            return ProcessDefinitionSnapshot.of(source.modelType(),
                    binding == null ? ProcessRef.DEFAULT_NAMESPACE : binding.namespace(), code,
                    binding == null ? null : binding.version(), content.bytes(), content.description());
        } catch (IllegalArgumentException invalidUtf8) {
            throw new CompileFlowException.ResourceException(ErrorCode.CF_RESOURCE_002,
                    "Process definition is not valid UTF-8: code=" + code + ", source=" + content.description(),
                    invalidUtf8);
        }
    }

    private DefinitionContent loadContent(ProcessDefinition definition, ClassLoader classLoader) {
        String code = definition.code();
        if (definition instanceof ProcessDefinition.Inline inline) {
            return new DefinitionContent(snapshotInline(code, inline.content()), "inline content");
        }
        if (definition instanceof ProcessDefinition.Classpath classpath) {
            String resource = classpath.resourcePath();
            return new DefinitionContent(snapshotClasspath(code, resource, classLoader),
                    "classpath resource " + resource);
        }
        throw new IllegalArgumentException("Unsupported process definition: " + definition);
    }

    private byte[] snapshotInline(String code, String content) {
        if (content.length() > definitionConfig.getMaxBytes()) {
            requireWithinLimit(code, "inline content", content.length());
        }
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        requireWithinLimit(code, "inline content", bytes.length);
        return bytes;
    }

    private record DefinitionContent(byte[] bytes, String description) {}

    private byte[] snapshotClasspath(String code, String resource, ClassLoader classLoader) {
        List<URL> locations = classpathLocations(code, resource, classLoader);
        if (locations.isEmpty()) {
            throw new CompileFlowException.ResourceException(ErrorCode.CF_RESOURCE_001,
                    "Classpath process definition not found: code=" + code + ", resource=" + resource, null);
        }
        byte[] selected = null;
        for (URL location : locations) {
            requireLocalClasspathLocation(code, resource, location);
            try (InputStream input = location.openStream()) {
                byte[] candidate = readWithinLimit(code, "classpath resource " + resource, input);
                if (selected == null) {
                    selected = candidate;
                } else if (!Arrays.equals(selected, candidate)) {
                    throw new CompileFlowException.ResourceException(ErrorCode.CF_RESOURCE_003,
                            "Classpath process definition is ambiguous: code=" + code + ", resource=" + resource
                            + ", locations=" + locations.size(), null);
                }
            } catch (CompileFlowException exception) {
                throw exception;
            } catch (IOException exception) {
                throw new CompileFlowException.ResourceException(ErrorCode.CF_RESOURCE_002,
                        "Failed to read classpath process definition: code=" + code + ", resource=" + resource,
                        exception);
            }
        }
        return Objects.requireNonNull(selected, "selected");
    }

    private static List<URL> classpathLocations(String code, String resource, ClassLoader classLoader) {
        try {
            Enumeration<URL> resources = classLoader.getResources(resource);
            List<URL> locations = new ArrayList<>();
            while (resources.hasMoreElements()) {
                locations.add(resources.nextElement());
            }
            if (locations.isEmpty()) {
                URL single = classLoader.getResource(resource);
                if (single != null) {
                    locations.add(single);
                }
            }
            locations.sort(Comparator.comparing(URL::toExternalForm));
            return locations;
        } catch (IOException exception) {
            throw new CompileFlowException.ResourceException(ErrorCode.CF_RESOURCE_002,
                    "Failed to locate classpath process definition: code=" + code + ", resource=" + resource, exception);
        }
    }

    private byte[] readWithinLimit(String code, String source, InputStream input) throws IOException {
        int maxBytes = definitionConfig.getMaxBytes();
        byte[] bytes = input.readNBytes(maxBytes + 1);
        requireWithinLimit(code, source, bytes.length);
        return bytes;
    }

    private void requireWithinLimit(String code, String source, long actualBytes) {
        int maxBytes = definitionConfig.getMaxBytes();
        if (actualBytes > maxBytes) {
            throw new CompileFlowException.ResourceException(ErrorCode.CF_RESOURCE_003,
                    "Process definition exceeds the configured size limit: code=" + code + ", source=" + source
                    + ", maxBytes=" + maxBytes + ", observedBytes=" + actualBytes, null);
        }
    }
}
