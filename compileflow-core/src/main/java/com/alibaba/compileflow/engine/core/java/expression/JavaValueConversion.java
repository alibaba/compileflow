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
package com.alibaba.compileflow.engine.core.java.expression;

import com.alibaba.compileflow.engine.core.type.DataTypes;

/**
 * Emits the shared boundary between a declared Java assignment and an explicit data conversion.
 *
 * @author yusu
 */
public final class JavaValueConversion {
    private JavaValueConversion() {
    }

    /**
     * Emits an assignment-compatible value or an explicit dynamic conversion.
     * The caller assigns it to the complete target type so javac checks generic arguments.
     *
     * @param sourceType declared source type
     * @param targetType declared target type
     * @param expression already rendered source expression
     * @return source for the target assignment
     */
    public static String expression(String sourceType, String targetType, String expression) {
        return expression(DataTypes.getJavaClass(sourceType), DataTypes.getJavaClass(targetType), expression);
    }

    /**
     * Emits the same conversion from types already resolved in the owning runtime's class-loader scope.
     *
     * @param sourceType resolved source class
     * @param targetType resolved target class
     * @param expression already rendered source expression
     * @return source for the target assignment
     */
    public static String expression(Class<?> sourceType, Class<?> targetType, String expression) {
        if (DataTypes.isJavaAssignmentCompatible(sourceType, targetType)) {
            return expression;
        }
        return fromObject(expression, targetType);
    }

    /**
     * Converts an untyped boundary value, checking only the raw target class.
     *
     * @param expression already rendered untyped value
     * @param targetType declared target type
     * @return source for the explicit data conversion
     */
    public static String fromObject(String expression, String targetType) {
        return fromObject(expression, DataTypes.getJavaClass(targetType));
    }

    /**
     * Emits the same conversion with its generated arguments on separate lines.
     * The value expression is retained verbatim.
     *
     * @param expression already rendered untyped value
     * @param targetType declared target type
     * @param argumentIndent number of spaces before each generated argument
     * @return source for the explicit data conversion
     */
    public static String fromObject(String expression, String targetType, int argumentIndent) {
        return fromObject(expression, DataTypes.getJavaClass(targetType), "\n" + " ".repeat(argumentIndent));
    }

    private static String fromObject(String expression, Class<?> type) {
        return fromObject(expression, type, "");
    }

    private static String fromObject(String expression, Class<?> type, String continuation) {
        Class<?> raw = type.isPrimitive() ? DataTypes.getWrapperClass(type) : type;
        String conversion = "com.alibaba.compileflow.engine.core.type.DataTypes.transfer(" + continuation + expression
                + "," + (continuation.isEmpty() ? " " : continuation) + DataTypes.getJavaSourceTypeName(raw) + ".class)";
        return type.isPrimitive() ? conversion + "." + DataTypes.getUnboxingMethodName(type) : conversion;
    }
}
