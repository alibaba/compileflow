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

import com.alibaba.compileflow.workbench.server.execution.published.PublishedProcessExecutionService;
import com.alibaba.compileflow.engine.ProcessAliasTarget;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Typed view of the routing state stored with an asynchronous invocation.
 *
 * <p>Owns the persisted routing fields and their typed accessors. Alias selections are fixed at
 * admission and retained across execution attempts.</p>
 *
 * @author yusu
 */
final class PersistedInvocationRouting {
    static final String NAMESPACE = "namespace";
    static final String VERSION = "version";
    static final String ALIAS = "alias";
    static final String EFFECTIVE_VERSION = "effectiveVersion";
    static final String ROUTE_REVISION = "routeRevision";
    static final String TARGET = "target";
    private final Map<String, Object> values;

    private PersistedInvocationRouting(Map<String, Object> values) {
        this.values = new LinkedHashMap<>(Objects.requireNonNull(values, "values"));
    }

    static PersistedInvocationRouting of(Map<String, Object> values) {
        return new PersistedInvocationRouting(values);
    }

    void validatePersisted() {
        if (!isCanonicalText(NAMESPACE)) {
            throw new IllegalArgumentException("namespace is required");
        }
        if (values.containsKey(VERSION)) {
            if ((!values.keySet().equals(Set.of(NAMESPACE, VERSION))
                    && !values.keySet().equals(Set.of(NAMESPACE, VERSION, EFFECTIVE_VERSION)))
                    || !isCanonicalText(VERSION)
                    || (values.containsKey(EFFECTIVE_VERSION)
                    && !Objects.equals(version(), values.get(EFFECTIVE_VERSION)))) {
                throw new IllegalArgumentException("Invalid exact Version routing");
            }
        } else if (!values.keySet().equals(Set.of(NAMESPACE, ALIAS, EFFECTIVE_VERSION, ROUTE_REVISION, TARGET))
                || !isCanonicalText(ALIAS) || !isCanonicalText(EFFECTIVE_VERSION) || routeRevision() == null
                || target() == null) {
            throw new IllegalArgumentException("Invalid pinned Alias routing");
        }
    }

    private boolean isCanonicalText(String field) {
        String value = AsyncInvocationPayloadCodec.stringValue(values.get(field));
        return value != null && value.equals(values.get(field));
    }

    String namespace() {
        return AsyncInvocationPayloadCodec.stringValue(values.get(NAMESPACE));
    }

    String version() {
        return AsyncInvocationPayloadCodec.stringValue(values.get(VERSION));
    }

    String alias() {
        return AsyncInvocationPayloadCodec.stringValue(values.get(ALIAS));
    }

    String effectiveVersion() {
        return AsyncInvocationPayloadCodec.stringValue(values.get(EFFECTIVE_VERSION));
    }

    Long routeRevision() {
        return AsyncInvocationPayloadCodec.routeRevision(values.get(ROUTE_REVISION));
    }

    ProcessAliasTarget target() {
        return AsyncInvocationPayloadCodec.routeTarget(values.get(TARGET));
    }

    String exactVersion() {
        return version() != null ? version() : effectiveVersion();
    }

    PersistedInvocationRouting pin(PublishedProcessExecutionService.AliasPin pin) {
        Map<String, Object> pinned = asMap();
        pinned.put(EFFECTIVE_VERSION, pin.version());
        pinned.put(ROUTE_REVISION, pin.routeRevision());
        pinned.put(TARGET, pin.target().name());
        return of(pinned);
    }

    PersistedInvocationRouting recordExecutedVersion(String executedVersion) {
        // Alias admission already owns the immutable selection. For exact requests,
        // a result can confirm the requested version but cannot replace it.
        if (version() == null || !version().equals(executedVersion) || effectiveVersion() != null) {
            return this;
        }
        Map<String, Object> updated = asMap();
        updated.put(EFFECTIVE_VERSION, executedVersion);
        return of(updated);
    }

    Map<String, Object> asMap() {
        return new LinkedHashMap<>(values);
    }
}
