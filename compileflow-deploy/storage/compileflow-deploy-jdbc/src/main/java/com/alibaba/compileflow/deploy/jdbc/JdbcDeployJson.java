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
package com.alibaba.compileflow.deploy.jdbc;

import com.alibaba.compileflow.engine.config.ProcessDefinitionConfig;
import com.alibaba.compileflow.engine.spi.routing.AliasTargeting;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * JDBC provider-owned JSON persistence codec.
 */
final class JdbcDeployJson {
    private static final ObjectMapper MAPPER = JsonMapper
        .builder(JsonFactory
            .builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints
                .builder()
                .maxDocumentLength(6L * ProcessDefinitionConfig.MAX_BYTES + 1024L * 1024L)
                .maxNestingDepth(64)
                .maxTokenCount(200_000)
                .maxStringLength(ProcessDefinitionConfig.MAX_BYTES)
                .maxNameLength(512)
                .maxNumberLength(1_000)
                .build())
            .build())
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .build();

    private JdbcDeployJson() {
    }

    static String writeStringMap(Map<String, String> value) {
        String json = MAPPER.writeValueAsString(Objects.requireNonNull(value, "value"));
        readStringMap(json);
        return json;
    }

    static String writeStringMapList(List<Map<String, String>> value) {
        String json = MAPPER.writeValueAsString(Objects.requireNonNull(value, "value"));
        readStringMapList(json);
        return json;
    }

    static Map<String, String> readStringMap(String json) {
        return stringMap(MAPPER.readTree(Objects.requireNonNull(json, "json")));
    }

    static List<Map<String, String>> readStringMapList(String json) {
        JsonNode root = MAPPER.readTree(Objects.requireNonNull(json, "json"));
        if (root == null || !root.isArray()) {
            throw new IllegalArgumentException("Stored JSON must be an array of string maps");
        }
        List<Map<String, String>> result = new ArrayList<>(root.size());
        for (JsonNode item : root) {
            result.add(stringMap(item));
        }
        return result;
    }

    static AliasTargeting readTargeting(String policy, String parametersJson) throws SQLException {
        try {
            Map<String, String> parameters = readStringMap(parametersJson);
            if (policy == null) {
                if (!parameters.isEmpty()) {
                    throw new IllegalArgumentException("Targeting parameters require a targeting policy");
                }
                return null;
            }
            return new AliasTargeting(policy, parameters);
        } catch (RuntimeException failure) {
            throw new SQLException("Stored Alias targeting configuration is invalid", failure);
        }
    }

    private static Map<String, String> stringMap(JsonNode node) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("Stored JSON must be a string map");
        }
        Map<String, String> result = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> entry : node.properties()) {
            if (!entry.getValue().isString()) {
                throw new IllegalArgumentException("Stored JSON map values must be strings");
            }
            result.put(entry.getKey(), entry.getValue().stringValue());
        }
        return result;
    }
}
