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

import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;

/**
 * Provides non-executing development and diagnostic tooling.
 *
 * <p>Obtain this view from {@link ProcessEngine#tooling()}. The engine owns its resources and
 * rejects new operations through the view once shutdown begins.
 *
 * @author yusu
 */
public interface ProcessTooling {
    /**
     * Validates source semantics and optionally checks preparation of the selected runtime backend.
     *
     * <p>Definition-check failures are reported as stage results. The check may reuse an existing
     * runtime, but does not install a runtime, acquire a Version binding, or invoke process actions.
     * This is not a security sandbox: use only trusted definitions and configured extensions.
     *
     * <p>By default only the supplied definition is checked. Enable
     * {@link ProcessPreflightOptions.Builder#includeProcessCalls(boolean) includeProcessCalls}
     * to check the call graph as part of the runtime stage. A passing report describes the
     * dependencies observed during this check and does not pin them for later execution.
     *
     * @param definition explicit process definition
     * @param options    validation stages and timeouts
     * @return semantic validation and runtime preparation report
     */
    ProcessPreflightReport preflight(ProcessDefinition definition, ProcessPreflightOptions options);

    /**
     * Generates the compiled-backend Java source for an explicit definition.
     *
     * <p>This diagnostic is available in either runtime mode. It does not change the configured
     * execution backend, install a runtime, or invoke process actions.
     *
     * @param definition explicit process definition
     * @return generated Java source
     */
    String generateJavaCode(ProcessDefinition definition);
}
