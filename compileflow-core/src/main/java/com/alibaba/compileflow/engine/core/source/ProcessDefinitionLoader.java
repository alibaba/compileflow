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
package com.alibaba.compileflow.engine.core.source;

import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessRef;

/**
 * Loads direct definition sources into exact, bounded parser snapshots.
 *
 * @author yusu
 */
@FunctionalInterface
public interface ProcessDefinitionLoader {
    /**
     * Loads an unversioned standalone definition in the default namespace.
     *
     * @param definition explicit inline or classpath definition
     * @param classLoader exact class-loader scope used for classpath lookup
     * @return loaded snapshot
     */
    default ProcessDefinitionSnapshot load(ProcessDefinition definition, ClassLoader classLoader) {
        return load(definition, null, classLoader);
    }

    /**
     * Loads one direct source into an immutable byte snapshot with its optional exact binding.
     *
     * <p>The returned snapshot is the sole source for digesting, parsing, and compilation.
     * Implementations validate a supplied binding before reading content, read each selected
     * classpath resource at most once, and enforce resource access and size policies before returning.
     *
     * @param definition explicit inline or classpath definition
     * @param binding exact version identifying the same process, or {@code null} for an unversioned
     *                standalone definition in the default namespace
     * @param classLoader exact class-loader scope used for classpath lookup
     * @return loaded snapshot
     */
    ProcessDefinitionSnapshot load(ProcessDefinition definition, ProcessRef.Version binding, ClassLoader classLoader);
}
