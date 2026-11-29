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
package com.alibaba.compileflow.common.extension;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * Immutable exact-type bindings for collaborators borrowed by a component's extensions.
 *
 * <p>The application owns these values. Neither this container nor the extension manager closes
 * them. They must remain usable until the owning component has finished closing its extensions.
 * Values are not extensions: declaration, discovery and construction remain with the manager.
 */
public final class ExtensionResources {
    private static final ExtensionResources EMPTY = new ExtensionResources(Map.of());
    private final Map<Class<?>, Object> values;

    private ExtensionResources(Map<Class<?>, Object> values) {
        this.values = Map.copyOf(values);
    }

    /**
     * Returns the shared immutable environment with no resource bindings.
     *
     * @return an empty resource environment
     */
    public static ExtensionResources empty() {
        return EMPTY;
    }

    /**
     * Creates a builder for exact-type bindings to application-owned collaborators.
     *
     * @return a new builder; each build captures its own immutable bindings
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Looks up only the exact key, without assignable-type guessing or any global fallback.
     * @param type exact resource key
     * @param <T> borrowed collaborator type
     * @return the bound value, if present
     */
    public <T> Optional<T> find(Class<T> type) {
        Objects.requireNonNull(type, "type");
        return Optional.ofNullable(type.cast(values.get(type)));
    }

    /**
     * Requires an exact-type resource binding.
     * @param type exact resource key
     * @param <T> borrowed collaborator type
     * @return the bound value
     * @throws ExtensionException if the required key is absent
     */
    public <T> T require(Class<T> type) {
        return find(type).orElseThrow(() -> new ExtensionException("Missing extension resource: " + type.getName()));
    }

    /**
     * Builder for exact-type bindings to application-owned collaborators.
     */
    public static final class Builder {
        private final Map<Class<?>, Object> values = new LinkedHashMap<>();

        private Builder() {
        }

        /**
         * Binds one borrowed value. Duplicate keys, nulls and extension instances are rejected.
         * @param type exact resource key
         * @param value application-owned collaborator
         * @param <T> borrowed collaborator type
         * @return this builder
         */
        public <T> Builder bind(Class<T> type, T value) {
            Objects.requireNonNull(type, "type");
            Objects.requireNonNull(value, "value");
            T checked = type.cast(value);
            if (checked instanceof Extension<?>) {
                throw new IllegalArgumentException("Extension instances must be discovered, not bound as resources");
            }
            if (values.putIfAbsent(type, checked) != null) {
                throw new IllegalArgumentException("Duplicate extension resource: " + type.getName());
            }
            return this;
        }

        /**
         * Captures the current bindings without taking ownership of their values.
         *
         * @return immutable bindings retaining the exact collaborator identities
         */
        public ExtensionResources build() {
            return values.isEmpty() ? empty() : new ExtensionResources(values);
        }
    }
}
