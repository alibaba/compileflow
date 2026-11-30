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
package com.alibaba.compileflow.engine.core.runtime.loading;

import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeEntry;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeRequest;
import com.alibaba.compileflow.engine.core.source.ProcessDefinitionSnapshot;
import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompiler.ProcessSemanticCompilation;

/**
 * Loads exact process definitions into engine-local executable runtimes.
 *
 * @author yusu
 */
public interface ProcessRuntimeLoader extends AutoCloseable {
    ProcessRuntimeEntry loadExactSync(ProcessRuntimeRequest request, ClassLoader classLoader);

    /**
     * Resolves the source and its exact identity without loading an executable runtime.
     */
    ProcessDefinitionSnapshot resolveDefinition(ProcessRuntimeRequest request, ClassLoader classLoader);

    /**
     * Returns a prepared runtime for validation without installing a binding or retaining the result.
     *
     * @param preparedCompilation successful compilation of this exact snapshot under the requested
     *                            ClassLoader by this loader's semantic compiler, or null to compile normally
     */
    ProcessRuntimeEntry prepareForPreflight(ProcessDefinitionSnapshot definition, ClassLoader classLoader,
            ProcessSemanticCompilation preparedCompilation);

    void loadBatch(String ownerId, ClassLoader classLoader, ProcessRuntimeRequest... requests);

    void loadExactBatch(ClassLoader classLoader, ProcessRuntimeRequest... requests);

    @Override
    void close();
}
