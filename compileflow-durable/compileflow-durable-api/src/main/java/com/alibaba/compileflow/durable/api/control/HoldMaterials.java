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
package com.alibaba.compileflow.durable.api.control;

import com.alibaba.compileflow.common.codec.Sha256;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Fixed JSON vocabulary for native hold facts; no application object serialization.
 */
final class HoldMaterials {
    private HoldMaterials() {
    }

    static String identity(String value, String name) {
        if (value == null || !value.matches("[A-Za-z0-9._~-]{1,256}")) {
            throw new IllegalArgumentException(name + " must be an exact bounded identity");
        }
        return value;
    }

    static String reference(String value) {
        if (value == null || !value.matches("sha256:[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Expected typed SHA-256 reference");
        }
        return value;
    }

    static String scalar(String value) {
        if (value == null) {
            throw new IllegalArgumentException("Text must not be null");
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i >= value.length() || !Character.isLowSurrogate(value.charAt(i))) {
                    throw new IllegalArgumentException("Text contains an unpaired surrogate");
                }
            } else if (Character.isLowSurrogate(c)) {
                throw new IllegalArgumentException("Text contains an unpaired surrogate");
            }
        }
        return value;
    }

    static String reason(String value) {
        String text = scalar(value);
        int length = text.codePointCount(0, text.length());
        if (length < 1 || length > 512) {
            throw new IllegalArgumentException("Reason must contain 1..512 Unicode scalars");
        }
        return text;
    }

    static Instant time(Instant value) {
        if (value == null || !value.equals(value.truncatedTo(ChronoUnit.MICROS))) {
            throw new IllegalArgumentException("Native observation time must have microsecond precision");
        }
        return value;
    }

    static Map<String, Object> ref(ExternalControlRef value) {
        return Map.of("scope", value.scope(), "commandId", value.commandId());
    }

    static Map<String, Object> hold(RunHoldRef value) {
        return Map.of("runId", value.runId().value(), "authorityId", value.authorityId(), "cause", ref(value.cause()));
    }

    static byte[] bytes(Map<String, ?> value, int maximum) {
        StringBuilder out = new StringBuilder();
        write(out, value);
        byte[] bytes = out.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > maximum) {
            throw new IllegalArgumentException("Native hold material exceeds its bound");
        }
        return bytes;
    }

    static String digest(byte[] bytes) {
        return "sha256:" + Sha256.hexDigest(bytes);
    }

    private static void write(StringBuilder out, Object value) {
        if (value instanceof String text) {
            string(out, scalar(text));
            return;
        }
        if (value instanceof Boolean flag) {
            out.append(flag);
            return;
        }
        if (value instanceof Map<?, ?> object) {
            TreeMap<String, Object> sorted = new TreeMap<>();
            for (var entry : object.entrySet()) {
                if (!(entry.getKey() instanceof String key)) {
                    throw new IllegalArgumentException("Object key must be text");
                }
                sorted.put(scalar(key), entry.getValue());
            }
            out.append('{');
            boolean first = true;
            for (var entry : sorted.entrySet()) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                string(out, entry.getKey());
                out.append(':');
                write(out, entry.getValue());
            }
            out.append('}');
            return;
        }
        if (value instanceof List<?> list) {
            out.append('[');
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) {
                    out.append(',');
                }
                write(out, list.get(i));
            }
            out.append(']');
            return;
        }
        throw new IllegalArgumentException("Unsupported native hold material value");
    }

    private static void string(StringBuilder out, String text) {
        out.append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        out.append('"');
    }
}
