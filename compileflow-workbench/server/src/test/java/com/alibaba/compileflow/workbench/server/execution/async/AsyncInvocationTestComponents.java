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
package com.alibaba.compileflow.workbench.server.execution.async;

import java.util.Set;

/**
 * Class tokens for the async components, including intentionally package-private implementations.
 */
public final class AsyncInvocationTestComponents {
    private AsyncInvocationTestComponents() {
    }

    public static Set<Class<?>> types() {
        return Set.of(AsyncInvocationService.class, AsyncInvocationWorker.class,
                AsyncInvocationSchedulingConfiguration.class, AsyncInvocationController.class);
    }
}
