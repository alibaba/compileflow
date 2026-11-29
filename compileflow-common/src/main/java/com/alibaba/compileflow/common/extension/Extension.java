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
package com.alibaba.compileflow.common.extension;

/**
 * Common protocol for declared framework extensions.
 * @param <C> the operation context accepted by this extension
 */
public interface Extension<C extends ExtensionContext> {
    /**
     * Initializes this manager-owned instance once, before any operation can obtain it.
     * Implementations may retain borrowed collaborators but must not close them. A failure
     * rejects the lookup and closes this instance if it is closeable. Other initialized instances
     * remain owned by the manager until its owner closes it.
     * @param resources immutable resources supplied by the owning application
     */
    default void initialize(ExtensionResources resources) {}

    /**
     * Returns whether this extension applies to the current operation.
     * A null invocation context bypasses this predicate.
     * @param context current operation data
     * @return whether the extension participates
     */
    default boolean support(C context) {
        return true;
    }
}
