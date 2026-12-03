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
package com.alibaba.compileflow.engine.core.semantic.rules;

import com.alibaba.compileflow.engine.core.java.JavaNames;

/**
 * Process-level naming policy shared by source formats and execution targets.
 *
 * <p>CompileFlow deliberately keeps process variable and mapping names Java-compatible so
 * compiled and interpreted targets expose the same definition contract. This class owns that
 * Process rule; code generators only adapt already-valid names to generated symbols.</p>
 *
 * @author yusu
 */
public final class ProcessNames {
    private ProcessNames() {
    }

    public static boolean isIdentifier(String value) {
        return JavaNames.isIdentifier(value);
    }

    public static boolean isReserved(String value) {
        return value != null && (value.startsWith("_cf$") || value.startsWith("__cf_"));
    }
}
