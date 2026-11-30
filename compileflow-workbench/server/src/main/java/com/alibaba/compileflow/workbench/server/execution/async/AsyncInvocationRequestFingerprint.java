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

import com.alibaba.compileflow.workbench.server.execution.ExecutionRoutingRequest;
import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.engine.ProcessRef;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Immutable admission identity, independent of execution pins and retry progress.
 * Routing inputs are hashed here and never copied into the persisted routing envelope.
 *
 * @author yusu
 */
final class AsyncInvocationRequestFingerprint {
    private AsyncInvocationRequestFingerprint() {
    }

    static String compute(String invocationId, String processCode, Map<String, Object> params,
            ExecutionRoutingRequest routing, int maxAttempts, long retryDelayMs) {
        Map<String, Object> route = new TreeMap<>();
        route.put("namespace", ProcessRef.DEFAULT_NAMESPACE);
        if (routing.version() != null) {
            route.put("version", routing.version());
        } else {
            route.put("alias", routing.alias());
            route.put("routingKey", routing.routingKey() == null ? invocationId : routing.routingKey());
            route.put("attributes", routing.attributes());
        }
        Map<String, Object> request = Map.of("invocationId", invocationId, "processCode", processCode, "params", params,
                "routing", route, "maxAttempts", maxAttempts, "retryDelayMs", retryDelayMs);
        String canonical = new AsyncInvocationPayloadCodec().write(canonicalValue(request));
        return Sha256.hexDigest(UnicodeText.encodeUtf8(canonical, "Async invocation request"));
    }

    private static Object canonicalValue(Object value) {
        // Params have already round-tripped through the payload codec. Their numeric
        // representation, including decimal scale and signed zero, can affect execution.
        if (value instanceof Map<?, ?> object) {
            Map<String, Object> sorted = new TreeMap<>();
            object.forEach((key, child) -> sorted.put((String) key, canonicalValue(child)));
            return sorted;
        }
        if (value instanceof List<?> array) {
            return array.stream().map(AsyncInvocationRequestFingerprint::canonicalValue).toList();
        }
        return value;
    }
}
