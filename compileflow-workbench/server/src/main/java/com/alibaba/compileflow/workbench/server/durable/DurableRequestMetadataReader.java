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
package com.alibaba.compileflow.workbench.server.durable;

import com.alibaba.compileflow.workbench.server.api.ApiProblemException;
import com.alibaba.compileflow.workbench.server.api.ApiProblems;
import com.alibaba.compileflow.workbench.server.api.RequestValidationException;
import jakarta.validation.Validator;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.util.TokenBuffer;

/**
 * Validates command metadata without materializing schema-dependent business values.
 */
@Component
public final class DurableRequestMetadataReader {
    private final ObjectMapper mapper;
    private final Validator validator;

    public DurableRequestMetadataReader(ObjectMapper mapper, Validator validator) {
        this.mapper = mapper
            .rebuild()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();
        this.validator = validator;
    }

    public DurableRequests.Start start(byte[] requestJson) {
        return read(requestJson, "params", DurableRequests.Start.class);
    }

    public DurableRequests.Preview preview(byte[] requestJson) {
        return read(requestJson, "params", DurableRequests.Preview.class);
    }

    public DurableRequests.Effect effect(byte[] requestJson) {
        return read(requestJson, "result", DurableRequests.Effect.class);
    }

    private <T> T read(byte[] requestJson, String businessField, Class<T> type) {
        // The body-size filter bounds these bytes. Parse every token (including skipped values)
        // so malformed JSON and duplicate properties cannot reach admission or operator lookup.
        try (JsonParser parser = mapper.createParser(requestJson);
                TokenBuffer metadata = TokenBuffer.forGeneration()) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw malformed();
            }
            metadata.writeStartObject();
            JsonToken token;
            while ((token = parser.nextToken()) != JsonToken.END_OBJECT) {
                if (token != JsonToken.PROPERTY_NAME) {
                    throw malformed();
                }
                String name = parser.currentName();
                token = parser.nextToken();
                if (businessField.equals(name)) {
                    if (token != JsonToken.START_OBJECT && token != JsonToken.VALUE_NULL) {
                        throw malformed();
                    }
                    parser.skipChildren();
                } else {
                    metadata.writeName(name);
                    metadata.copyCurrentStructure(parser);
                }
            }
            metadata.writeEndObject();
            if (parser.nextToken() != null) {
                throw malformed();
            }
            T request = mapper.readValue(metadata, type);
            if (!validator.validate(request).isEmpty()) {
                throw ApiProblemException.invalidRequest("The request body failed validation");
            }
            return request;
        } catch (JacksonException failure) {
            RequestValidationException validation = RequestValidationException.findIn(failure);
            if (validation != null) {
                throw ApiProblemException.invalidRequest(validation.getMessage());
            }
            throw malformed();
        }
    }

    private static ApiProblemException malformed() {
        return ApiProblemException.of(HttpStatus.BAD_REQUEST, ApiProblems.MALFORMED_REQUEST_BODY,
                "Malformed request body", "The request body is invalid or malformed");
    }
}
