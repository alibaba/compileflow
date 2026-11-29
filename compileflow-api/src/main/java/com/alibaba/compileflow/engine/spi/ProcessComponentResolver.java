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
package com.alibaba.compileflow.engine.spi;

import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import java.util.Objects;

/**
 * Resolves an application-owned business object by name and required type.
 *
 * <p>A plain Java host supplies this lookup to
 * {@link ProcessEngineFactory#create(com.alibaba.compileflow.engine.config.ProcessEngineConfig, ProcessComponentResolver)}.
 * Spring supplies its own lookup of the original container objects. The host owns the resolver and
 * returned objects and keeps them usable until engine execution has stopped; the engine never
 * closes them. Engines without a supplied lookup use {@link #disabled()}.
 * This interface does not participate in extension discovery.
 *
 * <p>Implementations must support concurrent lookup and return the application-owned object
 * without type conversion.
 *
 * @author yusu
 */
@FunctionalInterface
public interface ProcessComponentResolver {
    /**
     * Returns a resolver for engines without an application container.
     *
     * @return disabled component resolver
     */
    static ProcessComponentResolver disabled() {
        return new ProcessComponentResolver() {
            @Override
            public <T> T resolve(String name, Class<T> requiredType) {
                Objects.requireNonNull(name, "component name must not be null");
                Objects.requireNonNull(requiredType, "required component type must not be null");
                throw new CompileFlowException.ConfigurationException(ErrorCode.CF_CONFIG_003,
                        "Process component is not available: " + name);
            }
        };
    }

    /**
     * Resolves a component by name and required type.
     *
     * @param name         component name
     * @param requiredType required component type
     * @param <T>          component type
     * @return non-null resolved component
     * @throws CompileFlowException.ConfigurationException when the component is unavailable or
     *         incompatible
     */
    <T> T resolve(String name, Class<T> requiredType);
}
