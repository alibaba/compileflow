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
package com.alibaba.compileflow.workbench.server.config;

import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties.Environment;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Keeps bean selection and the bound execution policy on one conversion and default contract.
 */
final class WorkbenchExecutionCondition implements Condition {
    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        ConditionalOnWorkbenchExecution selection =
                metadata.getAnnotations().get(ConditionalOnWorkbenchExecution.class).synthesize();
        WorkbenchExecutionProperties properties = Binder
            .get(context.getEnvironment())
            .bindOrCreate("compileflow.workbench.execution", WorkbenchExecutionProperties.class);
        if (properties.target() != selection.value()) {
            return false;
        }
        Environment[] environments = selection.environment();
        if (environments.length == 0) {
            return true;
        }
        for (Environment environment : environments) {
            if (properties.environment() == environment) {
                return true;
            }
        }
        return false;
    }
}
