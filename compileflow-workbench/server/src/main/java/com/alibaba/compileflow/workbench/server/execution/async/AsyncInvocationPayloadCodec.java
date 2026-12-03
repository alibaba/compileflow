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
package com.alibaba.compileflow.workbench.server.execution.async;

import com.alibaba.compileflow.workbench.server.execution.ExecutionRoutingResponse;
import com.alibaba.compileflow.workbench.server.execution.ProcessExecutionResponse;
import com.alibaba.compileflow.engine.ProcessAliasTarget;
import com.alibaba.compileflow.workbench.server.config.JsonNumberModule;
import java.math.BigInteger;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import org.apache.commons.lang3.StringUtils;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.json.JsonWriteFeature;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * Encodes persisted async payloads and reconstructs their public representation.
 *
 * @author yusu
 */
final class AsyncInvocationPayloadCodec {
    private static final int MAX_DOCUMENT_CHARACTERS = 4 * 1024 * 1024;
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<Map<String, Object>>() {
    };
    private static final ObjectMapper MAPPER = JsonMapper
        .builder(JsonFactory
            .builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            // Non-finite Java numbers must fail the validation read, not silently become JSON strings.
            .disable(JsonWriteFeature.WRITE_NAN_AS_STRINGS)
            .streamReadConstraints(StreamReadConstraints
                .builder()
                .maxDocumentLength(MAX_DOCUMENT_CHARACTERS)
                .maxNestingDepth(64)
                .maxTokenCount(200_000)
                .maxStringLength(MAX_DOCUMENT_CHARACTERS)
                .maxNameLength(512)
                .maxNumberLength(1_000)
                .build())
            .build())
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .addModule(new JsonNumberModule())
        .build();

    AsyncInvocationPayloadCodec() {
    }

    static String stringValue(Object value) {
        return value instanceof String text ? StringUtils.trimToNull(text) : null;
    }

    private static ExecutionRoutingResponse routingSnapshot(PersistedInvocationRouting storedRouting) {
        if (storedRouting == null) {
            return null;
        }
        Long revision = storedRouting.routeRevision();
        return new ExecutionRoutingResponse(storedRouting.namespace(), storedRouting.version(), storedRouting.alias(),
                storedRouting.effectiveVersion(), storedRouting.alias(),
                revision == null ? null : Long.toString(revision), storedRouting.target());
    }

    private static boolean contradictsSelection(PersistedInvocationRouting stored, ExecutionRoutingResponse result) {
        if (stored == null || result == null) {
            return false;
        }
        ExecutionRoutingResponse expected = routingSnapshot(stored);
        return !expected.namespace().equals(result.namespace())
                || (result.effectiveVersion() != null && !stored.exactVersion().equals(result.effectiveVersion()))
                || (result.alias() != null && !Objects.equals(expected.alias(), result.alias()))
                || (result.routeRevision() != null && !Objects.equals(expected.routeRevision(), result.routeRevision()))
                || (result.target() != null && expected.target() != result.target());
    }

    static Long routeRevision(Object value) {
        if (value instanceof BigInteger integer) {
            return integer.signum() > 0 && integer.bitLength() <= 63 ? integer.longValue() : null;
        }
        if (!(value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long)) {
            return null;
        }
        long revision = ((Number) value).longValue();
        return revision > 0L ? revision : null;
    }

    static ProcessAliasTarget routeTarget(Object value) {
        if (!(value instanceof String text)) {
            return null;
        }
        try {
            return ProcessAliasTarget.valueOf(text);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static String instant(Long epochMs) {
        return epochMs == null ? null : Instant.ofEpochMilli(epochMs).toString();
    }

    Map<String, Object> readMap(String fieldName, String json) {
        if (StringUtils.isBlank(json)) {
            throw new AsyncInvocationPayloadException(fieldName,
                    new IllegalArgumentException(fieldName + " must be a JSON object"));
        }
        try {
            Map<String, Object> value = MAPPER.readValue(json, MAP_TYPE);
            if (value == null) {
                throw new AsyncInvocationPayloadException(fieldName,
                        new IllegalArgumentException(fieldName + " must be a JSON object"));
            }
            return value;
        } catch (JacksonException failure) {
            throw new AsyncInvocationPayloadException(fieldName, failure);
        }
    }

    PersistedInvocationRouting readRouting(String fieldName, String json) {
        PersistedInvocationRouting routing = PersistedInvocationRouting.of(readMap(fieldName, json));
        try {
            routing.validatePersisted();
            return routing;
        } catch (IllegalArgumentException failure) {
            throw new AsyncInvocationPayloadException(fieldName, failure);
        }
    }

    String write(Object value) {
        String json;
        try {
            json = MAPPER.writeValueAsString(Objects.requireNonNull(value, "value"));
        } catch (JacksonException failure) {
            throw new IllegalStateException("Failed to serialize async invocation payload", failure);
        }
        if (json.length() > MAX_DOCUMENT_CHARACTERS) {
            throw new IllegalArgumentException("Async invocation payload exceeds the character limit");
        }
        // Anything persisted must also be readable by the worker and response codec.
        try {
            MAPPER.readTree(json);
        } catch (JacksonException failure) {
            throw new IllegalArgumentException("Async invocation payload exceeds JSON constraints", failure);
        }
        return json;
    }

    AsyncInvocationSummaryResponse toSummary(AsyncInvocationSummaryProjection invocation) {
        Map<String, String> payloadErrors = new LinkedHashMap<>();
        PersistedInvocationRouting storedRouting =
                readRoutingForRepresentation("routingJson", invocation.getRoutingJson(), payloadErrors);
        ExecutionRoutingResponse routing = routingSnapshot(storedRouting);
        return new AsyncInvocationSummaryResponse(invocation.getInvocationId(), invocation.getProcessCode(),
                AsyncInvocationStatus.fromValue(invocation.getStatus()), invocation.getAttempts(),
                invocation.getTotalAttempts(), invocation.getRedriveCount(), invocation.getMaxAttempts(),
                invocation.getRetryDelayMs(),
                AsyncInvocationService.STATUS_QUEUED.equals(invocation.getStatus()) ? instant(invocation.getAvailableAt()) : null,
                instant(invocation.getCreatedAt()), instant(invocation.getUpdatedAt()),
                instant(invocation.getStartedAt()), instant(invocation.getCompletedAt()),
                StringUtils.trimToNull(invocation.getTraceId()), instant(invocation.getLeaseUntil()),
                StringUtils.trimToNull(invocation.getErrorMessage()), StringUtils.trimToNull(invocation.getErrorCode()),
                invocation.getDurationMs(), routing, payloadErrors);
    }

    AsyncInvocationResponse toResponse(AsyncInvocationEntity invocation) {
        Map<String, String> payloadErrors = new LinkedHashMap<>();
        PersistedInvocationRouting storedRouting =
                readRoutingForRepresentation("routingJson", invocation.getRoutingJson(), payloadErrors);
        ProcessExecutionResponse response = invocation.getResultJson() == null
                ? null
                : readResponseForRepresentation(invocation.getResultJson(), payloadErrors);
        ExecutionRoutingResponse routing = routingSnapshot(storedRouting);
        if (response != null && contradictsSelection(storedRouting, response.routing())) {
            payloadErrors.put("resultJson", "Execution result routing contradicts the admitted selection");
        }
        return new AsyncInvocationResponse(invocation.getInvocationId(), invocation.getProcessCode(),
                AsyncInvocationStatus.fromValue(invocation.getStatus()), invocation.getAttempts(),
                invocation.getTotalAttempts(), invocation.getRedriveCount(), invocation.getMaxAttempts(),
                invocation.getRetryDelayMs(),
                AsyncInvocationService.STATUS_QUEUED.equals(invocation.getStatus()) ? instant(invocation.getAvailableAt()) : null,
                instant(invocation.getCreatedAt()), instant(invocation.getUpdatedAt()),
                instant(invocation.getStartedAt()), instant(invocation.getCompletedAt()),
                StringUtils.trimToNull(invocation.getTraceId()), instant(invocation.getLeaseUntil()),
                StringUtils.trimToNull(invocation.getErrorMessage()),
                StringUtils.defaultIfBlank(invocation.getErrorCode(), response == null ? null : response.errorCode()),
                invocation.getDurationMs(), routing, response, payloadErrors);
    }

    ProcessExecutionResponse withRoutingSnapshot(PersistedInvocationRouting storedRouting,
            ProcessExecutionResponse response) {
        ExecutionRoutingResponse executionRouting = response.routing();
        if (contradictsSelection(storedRouting, executionRouting)) {
            return response;
        }
        PersistedInvocationRouting confirmed =
                storedRouting.recordExecutedVersion(
                        executionRouting == null ? null : executionRouting.effectiveVersion());
        return response.withRouting(routingSnapshot(confirmed));
    }

    String routingJsonForExecutedVersion(String routingJson, PersistedInvocationRouting storedRouting,
            ProcessExecutionResponse response) {
        ExecutionRoutingResponse responseRouting = response.routing();
        if (responseRouting == null || contradictsSelection(storedRouting, responseRouting)) {
            return routingJson;
        }
        PersistedInvocationRouting confirmed = storedRouting.recordExecutedVersion(responseRouting.effectiveVersion());
        return confirmed == storedRouting ? routingJson : write(confirmed.asMap());
    }

    private PersistedInvocationRouting readRoutingForRepresentation(String fieldName, String json,
            Map<String, String> payloadErrors) {
        try {
            return readRouting(fieldName, json);
        } catch (AsyncInvocationPayloadException failure) {
            payloadErrors.put(fieldName, failure.getMessage());
            return null;
        }
    }

    private ProcessExecutionResponse readResponseForRepresentation(String json, Map<String, String> payloadErrors) {
        try {
            ProcessExecutionResponse response = MAPPER.readValue(json, ProcessExecutionResponse.class);
            if (response == null) {
                throw new IllegalArgumentException("resultJson must be a JSON object");
            }
            return response;
        } catch (JacksonException | IllegalArgumentException failure) {
            payloadErrors.put("resultJson", new AsyncInvocationPayloadException("resultJson", failure).getMessage());
            return null;
        }
    }
}
