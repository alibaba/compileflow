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
package com.alibaba.compileflow.engine.core;

import com.alibaba.compileflow.engine.core.java.compiler.JavaSourceCompiler;
import com.alibaba.compileflow.engine.core.source.ProcessDefinitionLoader;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.routing.AliasAdmission;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.common.extension.ExtensionManager;
import java.util.Objects;

/**
 * Engine-scoped dependencies resolved once during process engine construction.
 *
 * <p>The returned instance owns its automatically constructed extensions until it is transferred to
 * an engine. An assembly that is not transferred must be closed by its caller.
 *
 * @author yusu
 */
public record EngineDependencies(ProcessDefinitionLoader definitionLoader, ScriptExecutorRegistry scriptExecutors,
        JavaSourceCompiler javaCompiler, LocalRoutingState localRoutingState, AliasAdmission aliasAdmission,
        ProcessComponentResolver componentResolver, ExtensionManager extensions) implements AutoCloseable {
    public EngineDependencies {
        Objects.requireNonNull(definitionLoader, "definitionLoader");
        Objects.requireNonNull(scriptExecutors, "scriptExecutors");
        Objects.requireNonNull(javaCompiler, "javaCompiler");
        Objects.requireNonNull(localRoutingState, "localRoutingState");
        Objects.requireNonNull(aliasAdmission, "aliasAdmission");
        Objects.requireNonNull(componentResolver, "componentResolver");
        Objects.requireNonNull(extensions, "extensions");
    }

    @Override
    public void close() {
        extensions.close();
    }
}
