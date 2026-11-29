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
package com.alibaba.compileflow.workbench.server.api;

import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.engine.ProcessIdentifiers;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.commons.lang3.StringUtils;

/**
 * Parses primitive JSON request values at REST controller boundaries.
 *
 * @author yusu
 */
public final class RequestValueParser {
    /**
     * Largest page size accepted by Server REST list endpoints.
     */
    public static final int MAX_LIST_PAGE_SIZE = 100;
    /**
     * Canonical signed decimal syntax; the parser also enforces the signed 64-bit range.
     */
    public static final String DECIMAL_LONG_PATTERN = "^(?:0|-?[1-9][0-9]{0,18})$";
    /**
     * Canonical decimal syntax for zero or a positive signed 64-bit value.
     */
    public static final String NON_NEGATIVE_DECIMAL_LONG_PATTERN = "^(?:0|[1-9][0-9]{0,18})$";
    /**
     * Canonical decimal syntax for a positive signed 64-bit value.
     */
    public static final String POSITIVE_DECIMAL_LONG_PATTERN = "^[1-9][0-9]{0,18}$";

    private RequestValueParser() {
    }

    /**
     * Returns an immutable shallow copy of a dynamic request object.
     *
     * <p>Dynamic process values are validated by the process engine; the HTTP boundary only
     * prevents callers from mutating the request object after deserialization.</p>
     */
    public static <V> Map<String, V> immutableMap(Map<String, V> values) {
        if (values == null || values.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(values));
    }

    /**
     * Parses an optional integer field from a JSON object.
     *
     * @param body request body
     * @param key  field name
     * @return parsed integer, or {@code null} when the field is absent
     */
    public static Integer optionalInteger(Map<String, Object> body, String key) {
        Object value = body == null ? null : body.get(key);
        if (value == null) {
            return null;
        }
        return integerValue(value, key);
    }

    /**
     * Parses an optional integer field from a JSON object.
     *
     * @param body         request body
     * @param key          field name
     * @param defaultValue default value used when the field is absent
     * @return parsed integer or default value
     */
    public static int optionalInteger(Map<String, Object> body, String key, int defaultValue) {
        Integer value = optionalInteger(body, key);
        return value == null ? defaultValue : value;
    }

    /**
     * Requires one-based pagination values whose offset fits the JPA integer range.
     *
     * @param page     one-based page number
     * @param pageSize requested page size
     */
    public static void requireOneBasedPage(int page, int pageSize) {
        if (page < 1) {
            throw new IllegalArgumentException("page must be greater than or equal to 1");
        }
        if (pageSize <= 0) {
            throw new IllegalArgumentException("pageSize must be greater than 0");
        }
        if ((long) (page - 1) * pageSize > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("page offset must not exceed " + Integer.MAX_VALUE);
        }
    }

    /**
     * Requires one-based pagination values within a bounded page size.
     *
     * @param page        one-based page number
     * @param pageSize    requested page size
     * @param maxPageSize largest accepted page size
     */
    public static void requireOneBasedPage(int page, int pageSize, int maxPageSize) {
        requireOneBasedPage(page, pageSize);
        if (pageSize > maxPageSize) {
            throw new IllegalArgumentException("pageSize must be less than or equal to " + maxPageSize);
        }
    }

    /**
     * Requires a positive bounded result limit.
     *
     * @param limit accepted result count
     * @param name request field name
     * @param maximum largest accepted value
     */
    public static void requireLimit(int limit, String name, int maximum) {
        if (limit < 1 || limit > maximum) {
            throw new IllegalArgumentException(name + " must be between 1 and " + maximum);
        }
    }

    /**
     * Validates optional request text before ASCII trimming and empty-value omission.
     *
     * @param value request text, or null when absent
     * @param name field name used in validation errors
     * @return trimmed text, or null when absent or empty after trimming
     */
    public static String optionalTrimmedText(String value, String name) {
        return value == null ? null : StringUtils.trimToNull(UnicodeText.requireUnicode(value, name));
    }

    /**
     * Validates an optional exact process code filter.
     *
     * @param value process code, or null when the filter is absent
     * @return the validated code unchanged, or null when absent
     */
    public static String optionalProcessCode(String value) {
        return value == null ? null : ProcessIdentifiers.requireCode(value);
    }

    /**
     * Validates an optional log-safe invocation identifier without rewriting it.
     *
     * @param value caller-provided invocation identifier
     * @return the unchanged identifier, or {@code null} when absent
     * @throws IllegalArgumentException when blank, surrounded by whitespace, or otherwise invalid
     */
    public static String optionalInvocationId(String value) {
        return ProcessIdentifiers.optionalInvocationId(value);
    }

    /**
     * Validates a required log-safe invocation identifier without rewriting it.
     *
     * @param value caller-provided invocation identifier
     * @return the unchanged non-null identifier
     * @throws IllegalArgumentException when absent, blank, surrounded by whitespace, or otherwise invalid
     */
    public static String requiredInvocationId(String value) {
        return ProcessIdentifiers.requireInvocationId(value);
    }

    /**
     * Parses an exact identity, revision, or sequence without a JavaScript number conversion.
     *
     * @param value canonical decimal wire value
     * @param name request field name used in a bounded validation message
     * @param minimum smallest value allowed by this field's existing domain
     * @return the exact signed 64-bit value
     */
    public static long requiredDecimalLong(String value, String name, long minimum) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed >= minimum && Long.toString(parsed).equals(value)) {
                return parsed;
            }
        } catch (NumberFormatException ignored) {
            // Do not echo caller-controlled input in public validation errors.
        }
        throw new IllegalArgumentException(
                name + " must be a canonical decimal integer between " + minimum + " and " + Long.MAX_VALUE);
    }

    /**
     * Parses an optional decimal identity; only an absent value is treated as missing.
     *
     * @param value canonical decimal wire value, or null when absent
     * @param name request field name
     * @param minimum smallest value allowed by this field's existing domain
     * @return the exact value, or null when absent
     */
    public static Long optionalDecimalLong(String value, String name, long minimum) {
        return value == null ? null : requiredDecimalLong(value, name, minimum);
    }

    private static int integerValue(Object value, String key) {
        if (!(value instanceof Number)) {
            throw new IllegalArgumentException(key + " must be an integer");
        }
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
            return toInt(((Number) value).longValue(), key);
        }
        if (value instanceof BigInteger) {
            return toInt((BigInteger) value, key);
        }
        if (value instanceof BigDecimal) {
            return toInt((BigDecimal) value, key);
        }
        throw new IllegalArgumentException(key + " must be an integer");
    }

    private static int toInt(BigDecimal value, String key) {
        if (value.signum() == 0) {
            return 0;
        }
        BigDecimal integral = value.scale() > 0 ? value.stripTrailingZeros() : value;
        if (integral.scale() > 0) {
            throw new IllegalArgumentException(key + " must be an integer");
        }
        // Check the expanded decimal length before any conversion that materializes powers of ten.
        if ((long) integral.precision() - integral.scale() > 10L) {
            throw new IllegalArgumentException(key + " must fit in a 32-bit integer");
        }
        try {
            return integral.intValueExact();
        } catch (ArithmeticException failure) {
            throw new IllegalArgumentException(key + " must fit in a 32-bit integer", failure);
        }
    }

    private static int toInt(BigInteger value, String key) {
        try {
            return value.intValueExact();
        } catch (ArithmeticException failure) {
            throw new IllegalArgumentException(key + " must fit in a 32-bit integer", failure);
        }
    }

    private static int toInt(long value, String key) {
        try {
            return Math.toIntExact(value);
        } catch (ArithmeticException failure) {
            throw new IllegalArgumentException(key + " must fit in a 32-bit integer", failure);
        }
    }
}
