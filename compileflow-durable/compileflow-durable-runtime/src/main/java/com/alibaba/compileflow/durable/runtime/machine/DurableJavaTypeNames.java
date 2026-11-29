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
package com.alibaba.compileflow.durable.runtime.machine;

import com.alibaba.compileflow.engine.core.type.DataTypes;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Source-level names shared by Durable expression validation and both execution backends.
 *
 * @author yusu
 */
public final class DurableJavaTypeNames {
    private DurableJavaTypeNames() {
    }

    public static String sourceName(String declaration, ClassLoader classLoader) {
        Class<?> raw = DataTypes.getJavaClass(declaration, classLoader);
        int dimensions = 0;
        while (raw.isArray()) {
            dimensions++;
            raw = raw.getComponentType();
        }
        String name = raw.getCanonicalName();
        if (name == null) {
            throw new IllegalArgumentException("Type has no Java source name: " + declaration);
        }
        List<String> arguments = DataTypes.getTypeArguments(declaration);
        if (!arguments.isEmpty()) {
            name += arguments
                .stream()
                .map(argument -> sourceName(argument, classLoader))
                .collect(Collectors.joining(", ", "<", ">"));
        }
        return name + "[]".repeat(dimensions);
    }
}
