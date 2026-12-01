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
package com.alibaba.compileflow.engine.spi.routing;

import com.alibaba.compileflow.common.extension.Extension;
import com.alibaba.compileflow.common.extension.ExtensionContext;
import com.alibaba.compileflow.common.extension.ExtensionPoint;
import com.alibaba.compileflow.engine.ProcessAliasTarget;
import com.alibaba.compileflow.engine.ProcessIdentifiers;
import java.util.Optional;

/**
 * Applies an explicit enterprise targeting override before standard Alias percentage routing.
 *
 * <p>A policy may force only the stable or candidate target authorized by the supplied context.
 * An empty result delegates to CompileFlow's fixed deterministic percentage selector. Policy
 * implementations must be thread-safe, deterministic, bounded, and free of blocking remote I/O
 * or mutable ambient state. A {@link RuntimeException}, {@link LinkageError}, or null result
 * selects stable with explicit error attribution. An unavailable named policy fails admission;
 * other {@link Error} instances are not isolated. None of these cases changes the fixed percentage
 * algorithm. Framework-created policies belong to their engine and are closed on shutdown when
 * they implement AutoCloseable.
 *
 * @author yusu
 */
public interface ProcessAliasTargetingPolicy extends Extension<ExtensionContext> {
    /**
     * Operation code used by the extension framework.
     */
    String EXT_CODE = "com.alibaba.compileflow.engine.spi.routing.ProcessAliasTargetingPolicy.target";
    int MAX_NAME_CHARACTERS = 256;

    /**
     * Validates a stable lowercase kebab-case policy name.
     *
     * @param name policy name
     * @return validated name unchanged
     */
    static String requireCanonicalName(String name) {
        String value = ProcessIdentifiers.requireExactIdentity(name, "Alias targeting policy name", MAX_NAME_CHARACTERS);
        if (!value.matches("[a-z][a-z0-9]*(?:-[a-z0-9]+)*")) {
            throw new IllegalArgumentException("Alias targeting policy name must use lowercase kebab-case: " + value);
        }
        return value;
    }

    /**
     * Returns the stable semantic name referenced by Alias routes.
     *
     * @return lowercase kebab-case policy name
     */
    String name();

    /**
     * Returns an explicit target override, or empty to use standard percentage routing.
     *
     * @param context immutable route targeting configuration and invocation inputs
     * @return stable/candidate override or empty
     */
    @ExtensionPoint(code = EXT_CODE)
    Optional<ProcessAliasTarget> target(ProcessAliasTargetingContext context);
}
