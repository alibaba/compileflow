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
package com.alibaba.compileflow.engine.core.java.compiler;

import com.alibaba.compileflow.engine.core.java.JavaNames;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable snapshot of compiled class bytes keyed by binary name.
 *
 * @author yusu
 */
public final class CompiledClasses {
    private final Map<String, byte[]> classBytes;

    private CompiledClasses(Map<String, byte[]> classBytes) {
        this.classBytes = classBytes;
    }

    /**
     * Creates a snapshot that owns defensive copies of every class byte array.
     */
    public static CompiledClasses copyOf(Map<String, byte[]> classBytes) {
        Objects.requireNonNull(classBytes, "classBytes");
        if (classBytes.isEmpty()) {
            throw new IllegalArgumentException("Compiled classes must not be empty");
        }
        Map<String, byte[]> copy = new LinkedHashMap<>(classBytes.size());
        for (Map.Entry<String, byte[]> entry : classBytes.entrySet()) {
            String name = JavaNames.requireValidClassName(entry.getKey());
            byte[] bytes = Objects.requireNonNull(entry.getValue(), "class bytes must not be null");
            if (bytes.length == 0) {
                throw new IllegalArgumentException("class bytes must not be empty");
            }
            copy.put(name, bytes.clone());
        }
        return new CompiledClasses(copy);
    }

    void requirePrimaryClass(String primaryClassName) {
        if (!classBytes.containsKey(primaryClassName)) {
            throw new IllegalStateException("Compiler did not emit primary class: " + primaryClassName);
        }
    }

    /**
     * Returns an unmodifiable map containing defensive copies of every class byte array.
     */
    public Map<String, byte[]> copyClassBytes() {
        Map<String, byte[]> copy = new LinkedHashMap<>(classBytes.size());
        for (Map.Entry<String, byte[]> entry : classBytes.entrySet()) {
            copy.put(entry.getKey(), entry.getValue().clone());
        }
        return Collections.unmodifiableMap(copy);
    }
}
