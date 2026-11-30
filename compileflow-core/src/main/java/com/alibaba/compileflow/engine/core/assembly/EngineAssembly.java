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
package com.alibaba.compileflow.engine.core.assembly;

import com.alibaba.compileflow.engine.core.EngineDependencies;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.common.extension.ExtensionException;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.common.extension.ExtensionManager;
import com.alibaba.compileflow.engine.core.DefaultProcessEngine;
import com.alibaba.compileflow.engine.core.java.compiler.JdkJavaCompiler;
import com.alibaba.compileflow.engine.core.source.DefaultProcessDefinitionLoader;
import com.alibaba.compileflow.engine.core.runtime.script.ScriptExecutorRegistry;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import com.alibaba.compileflow.engine.core.routing.AliasAdmission;
import com.alibaba.compileflow.engine.core.routing.LocalReadyAliasRouteSource;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasRouteSource;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasTargetingPolicy;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import java.util.Objects;

/**
 * Constructs the internal collaborators for one process engine instance.
 *
 * @author yusu
 */
public final class EngineAssembly {
    private EngineAssembly() {
    }

    /**
     * Creates an engine through the canonical resource assembly.
     * @param config immutable engine configuration
     * @return newly owned engine
     */
    public static DefaultProcessEngine create(ProcessEngineConfig config) {
        return create(config, assemble(config));
    }

    /**
     * Creates an engine from dependencies sharing the host's admission state.
     * The engine constructor owns cleanup if construction fails.
     * @param config immutable engine configuration
     * @param dependencies assembled dependencies transferred to the engine
     * @return newly owned engine
     */
    public static DefaultProcessEngine create(ProcessEngineConfig config, EngineDependencies dependencies) {
        return new DefaultProcessEngine(config, dependencies);
    }

    /**
     * Assembles all concrete dependencies for one process engine.
     *
     * @param config validated process engine configuration
     * @return dependency set whose ownership must be transferred to an engine or closed
     */
    public static EngineDependencies assemble(ProcessEngineConfig config) {
        return assemble(config, new LocalRoutingState());
    }

    /**
     * Assembles an engine around an existing version-state owner.
     *
     * @param config            validated process engine configuration
     * @param localRoutingState node-local state shared with the deployment runtime
     * @return dependency set whose ownership must be transferred to an engine or closed
     */
    public static EngineDependencies assemble(ProcessEngineConfig config, LocalRoutingState localRoutingState) {
        return assemble(config, localRoutingState, null, ProcessComponentResolver.disabled());
    }

    /**
     * Assembles an engine with shared local-ready Alias admission.
     *
     * @param config            validated process engine configuration
     * @param localRoutingState node-local state shared with the deployment runtime
     * @param aliasAdmission    shared local-ready Alias admission
     * @return dependency set whose ownership must be transferred to an engine or closed
     */
    public static EngineDependencies assemble(ProcessEngineConfig config, LocalRoutingState localRoutingState,
            AliasAdmission aliasAdmission) {
        return assemble(config, localRoutingState, Objects.requireNonNull(aliasAdmission, "aliasAdmission"),
                ProcessComponentResolver.disabled());
    }

    /**
     * Assembles an engine with application business-object lookup.
     *
     * <p>The application owns the resolved objects. The extension manager owns extensions.
     *
     * @param config validated process engine configuration
     * @param localRoutingState node-local state shared with the deployment runtime
     * @param aliasAdmission shared admission, or null to use the configured or local authority
     * @param componentResolver application business-object lookup
     * @return dependencies transferred to an engine or closed by the caller
     */
    public static EngineDependencies assemble(ProcessEngineConfig config, LocalRoutingState localRoutingState,
            AliasAdmission aliasAdmission, ProcessComponentResolver componentResolver) {
        ProcessEngineConfig engineConfig = Objects.requireNonNull(config, "config");
        Objects.requireNonNull(localRoutingState, "localRoutingState");
        Objects.requireNonNull(componentResolver, "componentResolver");
        ExtensionManager extensions = null;
        try {
            extensions = new ExtensionManager(engineConfig.getClassLoader(), engineConfig.getExtensionResources());
            var targetingPolicies = extensions.getNamedExtensions(ProcessAliasTargetingPolicy.EXT_CODE, ProcessAliasTargetingPolicy.class, policy -> {
                return ProcessAliasTargetingPolicy.requireCanonicalName(policy.name());
            });
            AliasAdmission admission;
            if (aliasAdmission == null) {
                ProcessAliasRouteSource routeSource = engineConfig.getAliasRouteSource();
                admission = new AliasAdmission(routeSource == null
                        ? LocalReadyAliasRouteSource.from(localRoutingState.getAliasRouteState())
                        : routeSource, targetingPolicies);
            } else {
                admission = aliasAdmission.withTargetingPolicies(targetingPolicies);
            }
            DefaultProcessDefinitionLoader definitionLoader =
                    new DefaultProcessDefinitionLoader(engineConfig.getDefinitionConfig());
            JdkJavaCompiler javaCompiler = new JdkJavaCompiler();
            ScriptExecutorRegistry scripts = ScriptExecutorRegistry.discover(extensions);
            return new EngineDependencies(definitionLoader, scripts, javaCompiler, localRoutingState, admission,
                    componentResolver, extensions);
        } catch (RuntimeException | Error failure) {
            if (extensions != null) {
                closeAfterFailure(extensions, failure);
            }
            if (failure instanceof ExtensionException) {
                throw new CompileFlowException.ConfigurationException(ErrorCode.CF_CONFIG_001, failure.getMessage(),
                        failure);
            }
            throw failure;
        }
    }

    private static void closeAfterFailure(AutoCloseable resource, Throwable failure) {
        try {
            resource.close();
        } catch (Exception | Error closeFailure) {
            if (closeFailure != failure) {
                failure.addSuppressed(closeFailure);
            }
        }
    }
}
