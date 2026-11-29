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
package com.alibaba.compileflow.engine.core.observability;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import org.slf4j.MDC;

/**
 * MDC helpers for process execution logging context.
 *
 * @author yusu
 */
public final class LogContext {
    private static final String TRACE_ID = "traceId";
    private static final String PROCESS_CODE = "processCode";

    private LogContext() {
    }

    public static String getTraceId() {
        return get(TRACE_ID);
    }

    public static void setTraceId(String value) {
        putOrRemove(TRACE_ID, value);
    }

    public static String getProcessCode() {
        return get(PROCESS_CODE);
    }

    public static void setProcessCode(String value) {
        putOrRemove(PROCESS_CODE, value);
    }

    /**
     * Captures caller-owned logging context. Empty Optional means capture failed; an empty map
     * means the caller had no context. Only a successful capture permits temporary replacement.
     */
    public static Optional<Map<String, String>> capture() {
        try {
            Map<String, String> context = MDC.getCopyOfContextMap();
            return Optional.of(context == null ? Map.of() : context);
        } catch (RuntimeException ignored) {
            return Optional.empty();
        }
    }

    public static void setContext(Map<String, String> contextMap) {
        try {
            if (contextMap == null || contextMap.isEmpty()) {
                MDC.clear();
            } else {
                MDC.setContextMap(new HashMap<>(contextMap));
            }
        } catch (RuntimeException ignored) {
            // Logging context must not change process behavior.
        }
    }

    private static String get(String key) {
        try {
            return MDC.get(key);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static void putOrRemove(String key, String value) {
        try {
            if (value == null) {
                MDC.remove(key);
            } else {
                MDC.put(key, value);
            }
        } catch (RuntimeException ignored) {
            // Logging context must not change process behavior.
        }
    }
}
