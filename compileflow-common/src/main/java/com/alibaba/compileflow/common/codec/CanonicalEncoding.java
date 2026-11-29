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
package com.alibaba.compileflow.common.codec;

import java.security.MessageDigest;
import java.util.Objects;

/**
 * Explicit text and binary field encodings for deterministic identities.
 *
 * @author yusu
 */
public final class CanonicalEncoding {
    private CanonicalEncoding() {
    }

    /**
     * Appends one named text field using UTF-16 code-unit lengths and a negative length for {@code null}.
     *
     * @param target builder receiving the encoded field and trailing newline
     * @param name non-null field name
     * @param value field text, or {@code null} for the explicit absent-value encoding
     */
    public static void append(StringBuilder target, String name, String value) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(name, "name");
        target.append(name.length()).append(':').append(name).append('=');
        if (value == null) {
            target.append(-1).append(':');
        } else {
            target.append(value.length()).append(':').append(value);
        }
        target.append('\n');
    }

    /**
     * Updates a digest with a four-byte big-endian byte length followed by the exact field bytes.
     * Callers choose the field order and any character encoding.
     *
     * @param target digest receiving the encoded field
     * @param value exact field bytes
     */
    public static void updateLengthPrefixedBytes(MessageDigest target, byte[] value) {
        Objects.requireNonNull(target, "target");
        byte[] bytes = Objects.requireNonNull(value, "value");
        int length = bytes.length;
        target.update((byte) (length >>> 24));
        target.update((byte) (length >>> 16));
        target.update((byte) (length >>> 8));
        target.update((byte) length);
        target.update(bytes);
    }
}
