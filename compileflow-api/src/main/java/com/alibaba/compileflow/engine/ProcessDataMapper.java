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
package com.alibaba.compileflow.engine;

import com.alibaba.compileflow.common.extension.Extension;
import com.alibaba.compileflow.common.extension.ExtensionContext;
import com.alibaba.compileflow.common.extension.ExtensionPoint;
import java.util.Map;

/**
 * Maps application objects to and from the engine's canonical process-variable map.
 *
 * <p>Each engine owns its mapper. Implementations must be thread-safe and bounded because engine
 * invocations can overlap. Mapping failures fail the caller operation without fallback. The mapper
 * is closed on engine shutdown when it implements AutoCloseable.
 *
 * @author yusu
 */
public interface ProcessDataMapper extends Extension<ExtensionContext> {
    /**
     * Operation code for conversion to process variables.
     */
    String EXT_CODE = "com.alibaba.compileflow.engine.ProcessDataMapper.toVariables";
    /**
     * Operation code for reconstruction from variables.
     */
    String EXT_FROM_VARIABLES_CODE = "com.alibaba.compileflow.engine.ProcessDataMapper.fromVariables";

    /**
     * Converts application input into process variables.
     *
     * <p>The default mapper snapshots a string-keyed Map or binds top-level application bean/record
     * properties discovered through Jackson metadata. Map keys must be unique under string equality.
     * It retains member values, including nulls,
     * rather than recursively serializing them to a JSON tree. A DTO member and an equivalent
     * Map entry therefore supply the same Java value type to the canonical boundary.
     *
     * <p>For {@link ProcessEngine#execute(ProcessRef, Map, ProcessExecutionOptions) execute}, keys
     * must be declared {@code param} variables. For
     * {@link ProcessEngine#trigger(ProcessRef, ProcessTrigger, Map, ProcessExecutionOptions) trigger},
     * the mapped state seed may contain any declared root variable, including {@code return} and
     * {@code inner}. The canonical Map boundary performs the final definition-aware validation;
     * a mapper must not rely on extra properties being ignored.
     *
     * @param value application input value
     * @return mutable or immutable string-keyed process variables
     */
    @ExtensionPoint(code = EXT_CODE)
    Map<String, Object> toVariables(Object value);

    /**
     * Converts process variables into an application result type.
     *
     * <p>The supplied map and its reachable values are borrowed, read-only input. Implementations
     * must not mutate them while reconstructing the result.
     *
     * <p>The default mapper reconstructs the requested type with Jackson. Nested values may be
     * recreated; Java object identity is not part of the typed output contract.
     * A non-null result must be an instance of the requested type (its wrapper type for a
     * primitive class token). The engine returns canonical map output directly for {@code Map.class}
     * without invoking this method.
     *
     * @param variables  process result variables
     * @param targetType requested application result type
     * @param <T>        result type
     * @return mapped application result
     */
    @ExtensionPoint(code = EXT_FROM_VARIABLES_CODE)
    <T> T fromVariables(Map<String, ?> variables, Class<T> targetType);
}
