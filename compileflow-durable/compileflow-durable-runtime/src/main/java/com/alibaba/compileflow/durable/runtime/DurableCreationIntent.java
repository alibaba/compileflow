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
package com.alibaba.compileflow.durable.runtime;

import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.validation.DurableIdentifiers;
import com.alibaba.compileflow.durable.runtime.codec.DurableKernelJsonCodec;
import com.alibaba.compileflow.durable.spi.store.DurableDigests;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.AliasRoutingOptions;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.common.text.UnicodeText;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Original ordinary-start intent, independent of the first resolved execution binding.
 */
final class DurableCreationIntent {
    private static final DurableKernelJsonCodec JSON = new DurableKernelJsonCodec();
    private static final String INPUT_DOMAIN = "compileflow.ordinary-start.typed-input/v1";
    private static final String ROUTING_DOMAIN = "compileflow.ordinary-start.alias-routing/v1";

    private DurableCreationIntent() {
    }

    static Map<String, Object> selector(ProcessDefinition definition) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("code", definition.code());
        fields.put("modelType", definition.modelType().name());
        if (definition instanceof ProcessDefinition.Inline inline) {
            fields.put("kind", "INLINE");
            fields.put("definitionDigest",
                    ProcessDefinitionDigest.compute(inline.modelType(), inline.code(),
                            UnicodeText.encodeUtf8(inline.content(), "definition")));
        } else {
            fields.put("kind", "CLASSPATH");
            fields.put("resourcePath", ((ProcessDefinition.Classpath) definition).resourcePath());
        }
        return Map.copyOf(fields);
    }

    static Map<String, Object> selector(ProcessRef.Version version) {
        return Map.of("kind", "VERSION", "namespace", version.namespace(), "code", version.code(), "version",
                version.version());
    }

    static Map<String, Object> selector(ProcessRef.Alias alias, AliasRoutingOptions effectiveRouting) {
        // Preserve the v1 sorted JSON bytes. These bounded string pairs are only hashed, never
        // persisted as Kernel JSON, so all attribute names allowed by AliasRoutingOptions are valid.
        JsonMapper mapper = JsonMapper.shared();
        ObjectNode material = mapper.createObjectNode();
        ObjectNode attributes = material.putObject("attributes");
        new TreeMap<>(effectiveRouting.attributes()).forEach(attributes::put);
        material.put("key", effectiveRouting.routingKey());
        byte[] routing = mapper.writeValueAsBytes(material);
        return Map.of("kind", "ALIAS", "namespace", alias.namespace(), "code", alias.code(), "alias", alias.alias(),
                "routingDigest", DurableDigests.sha256Fields(ROUTING_DOMAIN, Sha256.hexDigest(routing)));
    }

    static DurableStore.Envelope fact(Map<String, Object> selector, byte[] input, DurableStore.Envelope attribution) {
        Map<String, Object> fact =
                attribution == null ? new LinkedHashMap<>() : new LinkedHashMap<>(JSON.decode(attribution.payload()));
        fact.put("creation", Map.of("format", 1, "selector", selector, "inputDigest", inputDigest(input)));
        return new DurableStore.Envelope(JSON.encode(fact));
    }

    static String inputDigest(byte[] input) {
        return DurableDigests.sha256Fields(INPUT_DOMAIN, Sha256.hexDigest(input));
    }

    static Evidence read(DurableStore.RunCreation stored) {
        DurableStore.Envelope fact = stored.admissionFact();
        if (fact == null) {
            throw unverifiable();
        }
        try {
            Map<String, Object> decoded = JSON.decode(fact.payload());
            if (!decoded.containsKey("creation")) {
                throw unverifiable();
            }
            Object raw = decoded.get("creation");
            if (!(raw instanceof Map<?, ?> creation)
                    || !creation.keySet().equals(Set.of("format", "selector", "inputDigest"))
                    || !Integer.valueOf(1).equals(creation.get("format"))
                    || !(creation.get("selector") instanceof Map<?, ?> selector)
                    || !(creation.get("inputDigest") instanceof String digest)) {
                throw new IllegalArgumentException("Unsupported creation evidence");
            }
            DurableIdentifiers.requireSha256(digest, "inputDigest");
            Object kind = selector.get("kind");
            Set<String> expected = switch (kind instanceof String value ? value : "") {
                case "INLINE" -> Set.of("kind", "code", "modelType", "definitionDigest");
                case "CLASSPATH" -> Set.of("kind", "code", "modelType", "resourcePath");
                case "VERSION" -> Set.of("kind", "namespace", "code", "version");
                case "ALIAS" -> Set.of("kind", "namespace", "code", "alias", "routingDigest");
                default -> throw new IllegalArgumentException("Invalid creation selector kind");
            };
            if (!selector.keySet().equals(expected)
                    || selector
                        .values()
                        .stream()
                        .anyMatch(value -> !(value instanceof String text) || text.isEmpty())) {
                throw new IllegalArgumentException("Invalid creation selector");
            }
            requireMatchingBinding((String) kind, selector, decoded, stored);
            Map<String, Object> fields = new LinkedHashMap<>();
            selector.forEach((key, value) -> fields.put((String) key, value));
            return new Evidence(Map.copyOf(fields), digest);
        } catch (DurableProcessException expected) {
            throw expected;
        } catch (RuntimeException corrupt) {
            throw DurableProcessException.of(DurableErrorCode.INTERNAL_ERROR,
                    "The original Run creation evidence cannot be verified", corrupt);
        }
    }

    private static void requireMatchingBinding(String kind, Map<?, ?> selector, Map<String, Object> fact,
            DurableStore.RunCreation stored) {
        DurableStore.RunProcess root = stored.rootProcess();
        DurableStore.StoredProcess definition = stored.definition();
        String code = (String) selector.get("code");
        if (!definition.processCode().equals(code)) {
            throw new IllegalArgumentException("Creation selector does not match the stored Process code");
        }
        switch (kind) {
            case "INLINE", "CLASSPATH" -> {
                ProcessModelType modelType = ProcessModelType.valueOf((String) selector.get("modelType"));
                if (root.processVersion() != null || !ProcessRef.DEFAULT_NAMESPACE.equals(root.namespace())
                        || definition.modelType() != modelType || !fact.keySet().equals(Set.of("creation"))) {
                    throw new IllegalArgumentException("Creation selector does not match direct admission");
                }
                if ("INLINE".equals(kind)) {
                    if (!definition.definitionDigest().equals(selector.get("definitionDigest"))) {
                        throw new IllegalArgumentException(
                                "Creation selector does not match the inline definition digest");
                    }
                } else {
                    String path = (String) selector.get("resourcePath");
                    if (!ProcessDefinition.classpath(modelType, code, path).resourcePath().equals(path)) {
                        throw new IllegalArgumentException("Creation selector contains a non-canonical classpath");
                    }
                }
            }
            case "VERSION" -> {
                ProcessRef.Version version =
                        ProcessRef.version((String) selector.get("namespace"), code, (String) selector.get("version"));
                if (!version.equals(root.processVersion()) || !fact.keySet().equals(Set.of("creation"))) {
                    throw new IllegalArgumentException("Creation selector does not match the exact Version admission");
                }
            }
            case "ALIAS" -> {
                ProcessRef.Alias alias =
                        ProcessRef.alias((String) selector.get("namespace"), code, (String) selector.get("alias"));
                DurableIdentifiers.requireSha256((String) selector.get("routingDigest"), "routingDigest");
                if (root.processVersion() == null || !alias.namespace().equals(root.namespace())
                        || !alias.alias().equals(fact.get("alias"))
                        || !root.processVersion().version().equals(fact.get("processVersion"))) {
                    throw new IllegalArgumentException("Creation selector does not match the frozen Alias admission");
                }
            }
            default -> throw new IllegalArgumentException("Invalid creation selector kind");
        }
    }

    private static DurableProcessException unverifiable() {
        return DurableProcessException.of(DurableErrorCode.RUN_ALREADY_EXISTS,
                "Durable Run ID exists without ordinary-start retry evidence");
    }

    record Evidence(Map<String, Object> selector, String inputDigest) {}
}
