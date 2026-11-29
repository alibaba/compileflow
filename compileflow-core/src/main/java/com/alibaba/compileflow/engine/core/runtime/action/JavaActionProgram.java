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
package com.alibaba.compileflow.engine.core.runtime.action;

import java.util.concurrent.Callable;

/**
 * Disposable, javac-bound invocation of a typed class or bean Action.
 *
 * @author yusu
 */
@FunctionalInterface
public interface JavaActionProgram {
    Object invoke(Object component, Object[] arguments, InvocationBoundary boundary) throws Exception;

    /**
     * Captures an invocation that has no declared reference result target.
     */
    static Object capture(Callable<?> action) throws Exception {
        return action.call();
    }

    /**
     * Captures a void invocation using the same invocation-expression syntax.
     */
    static Object capture(VoidInvocation action) throws Exception {
        action.run();
        return null;
    }

    @FunctionalInterface
    interface VoidInvocation {
        void run() throws Exception;
    }
}
