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
package com.alibaba.compileflow.durable.api.validation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Bounded snapshot validation for Durable portable values.
 *
 * <p>Maps, lists, sets, and byte arrays are recursively copied. Copied containers are unmodifiable;
 * copied byte arrays remain mutable. Other application objects are retained by reference here.
 * Typed Durable serializers must detach values before they cross a persisted execution boundary.</p>
 *
 * @author yusu
 */
public final class DurablePayload {
    public static final int MAX_INPUT_ENTRIES = 1_024;
    public static final int MAX_KEY_CHARACTERS = 256;
    private static final Set<String> RESERVED_KEYS = Set.of("@class", "@type", "$type");
    private static final int DEFAULT_MAX_ENCODED_BYTES = 256 * 1024;
    private static final int MAX_DEPTH = 64;
    private static final int MAX_COLLECTION_ENTRIES = 100_000;

    private DurablePayload() {
    }

    /**
     * Checks the same type metadata names at definition admission and on persisted JSON objects.
     *
     * @param key object field name
     * @return whether a Durable codec rejects this field name
     */
    public static boolean isReservedKey(String key) {
        return RESERVED_KEYS.contains(key);
    }

    /**
     * Returns the default typed-value byte budget shared by definition eligibility and runtime codecs.
     *
     * @return default maximum encoded payload size in bytes
     */
    public static int defaultMaxEncodedBytes() {
        return DEFAULT_MAX_ENCODED_BYTES;
    }

    /**
     * Validates a payload and copies its supported containers and byte arrays.
     * Entry budgets count the actual traversal, not a container's size observation.
     * A null source is an empty payload. This checks at most 1,024 top-level entries, 256 code points
     * per top-level key, 100,000 total traversed collection entries, and depth 64. Cyclic containers
     * are rejected. The snapshot does not check the typed schema or the encoded byte budget.
     *
     * @param source source payload
     * @param name field name used in failures
     * @return an unmodifiable payload map containing the copied supported values
     */
    public static Map<String, Object> immutablePayload(Map<String, ?> source, String name) {
        if (source == null) {
            return Collections.emptyMap();
        }
        Map<String, Object> copy = new LinkedHashMap<>();
        IdentityHashMap<Object, Boolean> active = new IdentityHashMap<>();
        int[] remainingEntries = {MAX_COLLECTION_ENTRIES};
        enterContainer(source, active, name);
        try {
            for (Map.Entry<String, ?> entry : source.entrySet()) {
                if (copy.size() >= MAX_INPUT_ENTRIES) {
                    throw new IllegalArgumentException(
                            name + " must not contain more than " + MAX_INPUT_ENTRIES + " entries");
                }
                consumeEntry(remainingEntries, name);
                String key = DurableIdentifiers.requireIdentity(entry.getKey(), name + " key", MAX_KEY_CHARACTERS);
                if (copy.containsKey(key)) {
                    throw new IllegalArgumentException(name + " contains duplicate key: " + key);
                }
                copy.put(key, immutableValue(entry.getValue(), active, remainingEntries, 1, name));
            }
        } finally {
            active.remove(source);
        }
        return copy.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(copy);
    }

    private static Object immutableValue(Object value, IdentityHashMap<Object, Boolean> active, int[] remainingEntries,
            int depth, String name) {
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException(name + " exceeds the maximum nested depth of " + MAX_DEPTH);
        }
        if (value instanceof byte[] bytes) {
            return bytes.clone();
        }
        if (value instanceof List<?> list) {
            enterContainer(list, active, name);
            try {
                List<Object> copy = new ArrayList<>();
                for (Object item : list) {
                    consumeEntry(remainingEntries, name);
                    copy.add(immutableValue(item, active, remainingEntries, depth + 1, name));
                }
                return Collections.unmodifiableList(copy);
            } finally {
                active.remove(list);
            }
        }
        if (value instanceof Set<?> set) {
            enterContainer(set, active, name);
            try {
                Set<Object> copy = new LinkedHashSet<>();
                for (Object item : set) {
                    consumeEntry(remainingEntries, name);
                    if (!copy.add(immutableValue(item, active, remainingEntries, depth + 1, name))) {
                        throw new IllegalArgumentException(name + " contains duplicate nested set element");
                    }
                }
                return Collections.unmodifiableSet(copy);
            } finally {
                active.remove(set);
            }
        }
        if (value instanceof Map<?, ?> map) {
            enterContainer(map, active, name);
            try {
                Map<Object, Object> copy = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    consumeEntry(remainingEntries, name);
                    Object key = immutableValue(entry.getKey(), active, remainingEntries, depth + 1, name);
                    if (copy.containsKey(key)) {
                        throw new IllegalArgumentException(name + " contains duplicate nested key");
                    }
                    copy.put(key, immutableValue(entry.getValue(), active, remainingEntries, depth + 1, name));
                }
                return Collections.unmodifiableMap(copy);
            } finally {
                active.remove(map);
            }
        }
        return value;
    }

    private static void enterContainer(Object value, IdentityHashMap<Object, Boolean> active, String name) {
        if (active.put(value, Boolean.TRUE) != null) {
            throw new IllegalArgumentException("Cyclic " + name + " value graph is not supported");
        }
    }

    private static void consumeEntry(int[] remainingEntries, String name) {
        if (remainingEntries[0] == 0) {
            throw new IllegalArgumentException(
                    name + " total nested collection entries exceed " + MAX_COLLECTION_ENTRIES + " entries");
        }
        remainingEntries[0]--;
    }
}
