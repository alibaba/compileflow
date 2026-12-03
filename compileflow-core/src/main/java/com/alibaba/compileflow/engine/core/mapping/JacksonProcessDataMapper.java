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
package com.alibaba.compileflow.engine.core.mapping;

import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ProcessDataMapper;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import java.lang.reflect.InvocationTargetException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.DatabindException;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationConfig;
import tools.jackson.databind.introspect.AnnotatedClass;
import tools.jackson.databind.introspect.AnnotatedMember;
import tools.jackson.databind.introspect.BeanPropertyDefinition;
import tools.jackson.databind.introspect.ClassIntrospector;
import tools.jackson.databind.json.JsonMapper;

/**
 * Thread-safe mapper that binds Java input properties and reconstructs typed output with Jackson.
 *
 * <p>Input is a string-keyed Map or an application bean/record. Jackson property discovery, naming,
 * visibility, access annotations, and class property inclusion/ignore rules determine the top-level
 * variable keys. Member values, including nulls, are retained without recursive serialization.
 * Getters are invoked to obtain values; the resulting variable map is a shallow snapshot.
 *
 * <p>JSON serializers and value-based inclusion rules do not transform input. Effective top-level
 * {@code @JsonValue}, {@code @JsonAnyGetter}, and {@code @JsonUnwrapped} mappings are rejected because
 * they replace or expand variable keys. Excluded properties do not participate in this check.
 * Scalars, containers, references, enums, and JDK value objects
 * must be supplied as members of an application DTO or entries in a Map.
 *
 * <p>Output conversion uses the configured Jackson mapper to reconstruct the requested type and
 * does not preserve Java object identity.
 *
 * @author yusu
 */
@ExtensionRealization(priority = Integer.MIN_VALUE)
public final class JacksonProcessDataMapper implements ProcessDataMapper {
    private final ObjectMapper objectMapper;

    /**
     * Creates a mapper using the engine's default Jackson configuration.
     */
    public JacksonProcessDataMapper() {
        this(JsonMapper.builder().build());
    }

    /**
     * Creates a mapper using the supplied configured Jackson instance.
     *
     * <p>The instance supplies input property metadata and output conversion. Its JSON serializers
     * are used for output conversion only; input members retain their Java values.
     *
     * @param objectMapper thread-safe Jackson object mapper
     */
    public JacksonProcessDataMapper(ObjectMapper objectMapper) {
        this.objectMapper = Objects.requireNonNull(objectMapper, "objectMapper");
    }

    /**
     * Creates a mapper with CompileFlow's dependency-free Jackson defaults.
     *
     * @return process data mapper backed by a new Jackson mapper
     */
    public static JacksonProcessDataMapper createDefault() {
        return new JacksonProcessDataMapper();
    }

    @Override
    public Map<String, Object> toVariables(Object value) {
        Objects.requireNonNull(value, "value");
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> variables = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) {
                    throw new CompileFlowException.ValidationException("input",
                            "Process variable map keys must be strings");
                }
                if (variables.containsKey(key)) {
                    throw new CompileFlowException.ValidationException("input",
                            "Process variable map contains duplicate string keys");
                }
                variables.put(key, entry.getValue());
            }
            return variables;
        }
        try {
            return readProperties(value);
        } catch (RuntimeException failure) {
            throw new CompileFlowException.ValidationException("input",
                    "Failed to map application input to process variables", failure);
        }
    }

    private Map<String, Object> readProperties(Object value) {
        JavaType type = objectMapper.constructType(value.getClass());
        if (type.isContainerType() || type.isReferenceType() || type.isEnumType() || value instanceof Iterable<?>
                || value instanceof CharSequence || value instanceof Number || isPlatformType(type.getRawClass())) {
            throw new IllegalArgumentException("Process input must be a string-keyed Map or an application bean/record");
        }
        SerializationConfig config = objectMapper.serializationConfig();
        ClassIntrospector introspector = config.classIntrospectorInstance();
        AnnotatedClass classInfo = introspector.introspectClassAnnotations(type);
        BeanDescription description = introspector.introspectForSerialization(type, classInfo);
        if (description.findJsonValueAccessor() != null || description.findAnyGetter() != null) {
            throw new IllegalArgumentException("Process input does not support @JsonValue or @JsonAnyGetter");
        }
        var ignorals = config.getDefaultPropertyIgnorals(value.getClass(), classInfo);
        Set<String> ignored = ignorals == null ? Set.of() : ignorals.findIgnoredForSerialization();
        var inclusions = config.getDefaultPropertyInclusions(value.getClass(), classInfo);
        Set<String> included = inclusions == null ? null : inclusions.getIncluded();
        var properties = description
            .findProperties()
            .stream()
            .filter(property -> property.getAccessor() != null)
            .filter(property -> !ignored.contains(property.getName()))
            .filter(property -> included == null || included.contains(property.getName()))
            .toList();
        for (BeanPropertyDefinition property : properties) {
            if (config.getAnnotationIntrospector().findUnwrappingNameTransformer(config, property.getAccessor()) != null) {
                throw new IllegalArgumentException("Process input does not support @JsonUnwrapped");
            }
        }
        Map<String, Object> variables = new LinkedHashMap<>();
        for (BeanPropertyDefinition property : properties) {
            String name = property.getName();
            AnnotatedMember accessor = property.getAccessor();
            if (config.canOverrideAccessModifiers()) {
                accessor.fixAccess(config.isEnabled(MapperFeature.OVERRIDE_PUBLIC_ACCESS_MODIFIERS));
            }
            variables.put(name, readPropertyValue(accessor, value));
        }
        return variables;
    }

    private static boolean isPlatformType(Class<?> type) {
        Module module = type.getModule();
        String moduleName = module.getName();
        return module.getLayer() == ModuleLayer.boot() && moduleName != null
                && (moduleName.startsWith("java.") || moduleName.startsWith("jdk."));
    }

    private static Object readPropertyValue(AnnotatedMember accessor, Object value) {
        try {
            return accessor.getValue(value);
        } catch (IllegalArgumentException failure) {
            // Preserve the direct getter outcome without interpreting historical business causes.
            if (failure.getCause() instanceof InvocationTargetException invocation) {
                if (invocation.getCause() instanceof Error fatal) {
                    throw fatal;
                }
                if (invocation.getCause() instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
            }
            throw failure;
        }
    }

    @Override
    public <T> T fromVariables(Map<String, ?> variables, Class<T> targetType) {
        Objects.requireNonNull(variables, "variables");
        Class<T> type = Objects.requireNonNull(targetType, "targetType");
        if (type == Map.class) {
            return type.cast(variables);
        }
        try {
            return objectMapper.convertValue(variables, type);
        } catch (DatabindException failure) {
            // Jackson unwraps reflection, but retains a business exception as the direct cause.
            if (failure.getCause() instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw failure;
        }
    }
}
