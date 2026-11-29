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
package com.alibaba.compileflow.engine.core.java;

import java.util.Set;
import javax.lang.model.SourceVersion;
import org.apache.commons.lang3.StringUtils;

/**
 * Java interoperation naming rules that are independent of code generation.
 *
 * @author yusu
 */
public final class JavaNames {
    private static final int MAX_CLASS_NAME_LENGTH = 500;
    private static final Set<String> RESTRICTED_IDENTIFIERS = Set.of("record", "sealed", "permits", "var", "yield");

    private JavaNames() {
    }

    public static boolean isIdentifier(String value) {
        if (StringUtils.isBlank(value)) {
            return false;
        }
        if (!SourceVersion.isIdentifier(value) || isKeyword(value)) {
            return false;
        }
        for (int offset = 0; offset < value.length(); ) {
            int codePoint = value.codePointAt(offset);
            if (Character.isIdentifierIgnorable(codePoint)) {
                return false;
            }
            offset += Character.charCount(codePoint);
        }
        return true;
    }

    /**
     * Checks Java 17 keywords, boolean and null literals, and restricted identifiers rejected by CompileFlow.
     */
    public static boolean isKeyword(String value) {
        return value != null
                && (SourceVersion.isKeyword(value, SourceVersion.RELEASE_17) || RESTRICTED_IDENTIFIERS.contains(value));
    }

    public static boolean isClassName(String className) {
        if (StringUtils.isBlank(className) || className.length() > MAX_CLASS_NAME_LENGTH || className.indexOf('/') >= 0
                || className.indexOf('\\') >= 0) {
            return false;
        }
        String[] segments = className.split("\\.", -1);
        for (String segment : segments) {
            if (!isIdentifier(segment)) {
                return false;
            }
        }
        return true;
    }

    public static String requireValidClassName(String className) {
        if (!isClassName(className)) {
            throw new IllegalArgumentException("Invalid Java class name: " + className);
        }
        return className;
    }
}
