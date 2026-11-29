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
package com.alibaba.compileflow.engine.core.java.codegen;

/**
 * Internal comment encoding shared by CompileFlow's Java generators.
 *
 * <p>Comment text is presentation only: encoding must never replace a model identity or a
 * persisted semantic coordinate. Unicode escapes are processed before Java comments, so even
 * a comment must neutralize backslashes as well as line and comment delimiters.</p>
 *
 * @author yusu
 */
public final class JavaSourceComment {
    private JavaSourceComment() {
    }

    /**
     * Encodes text for inclusion in one Java line or block comment.
     *
     * @param value exact display text
     * @return readable text that cannot end or escape the surrounding comment
     */
    public static String safeComment(String value) {
        StringBuilder safe = new StringBuilder(value.length());
        for (int offset = 0; offset < value.length(); ) {
            int codePoint = value.codePointAt(offset);
            offset += Character.charCount(codePoint);
            if (codePoint == '\\') {
                safe.append("\\\\");
            } else if (codePoint == '\r') {
                safe.append("\\r");
            } else if (codePoint == '\n') {
                safe.append("\\n");
            } else if (Character.isISOControl(codePoint) || Character.getType(codePoint) == Character.FORMAT
                    || Character.getType(codePoint) == Character.LINE_SEPARATOR
                    || Character.getType(codePoint) == Character.PARAGRAPH_SEPARATOR) {
                safe.append("\\x{").append(Integer.toHexString(codePoint)).append('}');
            } else {
                safe.appendCodePoint(codePoint);
            }
        }
        return safe.toString().replace("*/", "* /");
    }
}
