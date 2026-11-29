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
package com.alibaba.compileflow.script.qlexpress;

import com.alibaba.compileflow.engine.spi.script.ScriptException;
import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Copies the QL data-input graph without exposing borrowed mutable values to the interpreter.
 * Container contents are traversed iteratively; aliases and cycles are retained within one evaluation.
 */
final class QlInputSnapshots {
    private static final int MAX_DIAGNOSTIC_PATH_CHARACTERS = 512;
    private final Map<Object, Object> copies = new IdentityHashMap<>();
    private final Deque<Runnable> pending = new ArrayDeque<>();

    private QlInputSnapshots() {
    }

    static Map<String, Object> copy(Map<String, ?> source) {
        checkInterrupted();
        Map<String, ?> input = Objects.requireNonNull(source, "context");
        Map<String, Object> result = new LinkedHashMap<>();
        QlInputSnapshots snapshot = new QlInputSnapshots();
        snapshot.copies.put(input, result);
        int index = 0;
        for (Map.Entry<String, ?> entry : input.entrySet()) {
            checkInterrupted();
            if (result.containsKey(entry.getKey())) {
                throw duplicate(InputPath.ROOT, "map key");
            }
            result.put(entry.getKey(),
                    snapshot.copyValue(entry.getValue(), InputPath.ROOT.child(inputLabel(entry.getKey(), index++))));
        }
        while (!snapshot.pending.isEmpty()) {
            checkInterrupted();
            snapshot.pending.removeFirst().run();
        }
        return result;
    }

    private Object copyValue(Object value, InputPath path) {
        if (isScalar(value)) {
            return value;
        }
        Object existing = copies.get(value);
        if (existing != null) {
            return existing;
        }
        if (value instanceof Map<?, ?> source) {
            Map<Object, Object> target = new LinkedHashMap<>();
            copies.put(value, target);
            pending.addLast(() -> copyMap(source, target, path));
            return target;
        }
        if (value instanceof List<?> source) {
            List<Object> target = new ArrayList<>();
            copies.put(value, target);
            pending.addLast(() -> copyList(source, target, path));
            return target;
        }
        if (value instanceof Set<?> source) {
            Set<Object> target = new LinkedHashSet<>();
            copies.put(value, target);
            pending.addLast(() -> copySet(source, target, path));
            return target;
        }
        Class<?> type = value.getClass();
        if (type.isArray()) {
            Class<?> component = type.getComponentType();
            int length = Array.getLength(value);
            Object target = Array.newInstance(component, length);
            copies.put(value, target);
            if (component.isPrimitive()) {
                System.arraycopy(value, 0, target, 0, length);
            } else {
                pending.addLast(() -> copyArray(value, target, component, length, path));
            }
            return target;
        }
        throw unsupported(path, "value", value);
    }

    private void copyMap(Map<?, ?> source, Map<Object, Object> target, InputPath path) {
        int index = 0;
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            checkInterrupted();
            Object key = entry.getKey();
            if (!isScalar(key)) {
                throw unsupported(path.child("{key#" + index + "}"), "map key", key);
            }
            if (target.containsKey(key)) {
                throw duplicate(path, "map key");
            }
            // Nested map keys are business data, not diagnostic field names.
            target.put(key, copyValue(entry.getValue(), path.child("{value#" + index + "}")));
            index++;
        }
    }

    private void copyList(List<?> source, List<Object> target, InputPath path) {
        int index = 0;
        for (Object value : source) {
            checkInterrupted();
            target.add(copyValue(value, path.child("[" + index + "]")));
            index++;
        }
    }

    private void copySet(Set<?> source, Set<Object> target, InputPath path) {
        int index = 0;
        for (Object value : source) {
            checkInterrupted();
            if (!isScalar(value)) {
                throw unsupported(path.child("[" + index + "]"), "set element", value);
            }
            if (!target.add(value)) {
                throw duplicate(path, "set element");
            }
            index++;
        }
    }

    private void copyArray(Object source, Object target, Class<?> component, int length, InputPath path) {
        for (int index = 0; index < length; index++) {
            checkInterrupted();
            InputPath elementPath = path.child("[" + index + "]");
            Object value = copyValue(Array.get(source, index), elementPath);
            if (value != null && !component.isInstance(value)) {
                throw new ScriptException(ScriptException.Kind.EVALUATION_FAILED,
                        "Unsupported QL input at " + elementPath.render() + ": copied value of type "
                        + value.getClass().getTypeName() + " does not fit array component " + component.getTypeName());
            }
            Array.set(target, index, value);
        }
    }

    private static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) {
            throw new ScriptException(ScriptException.Kind.CANCELLED, "QL input snapshot was interrupted");
        }
    }

    private static ScriptException duplicate(InputPath path, String role) {
        return new ScriptException(ScriptException.Kind.EVALUATION_FAILED,
                "Unsupported QL input at " + path.render() + ": duplicate " + role + " under value equality");
    }

    private static boolean isScalar(Object value) {
        if (value == null) {
            return true;
        }
        Class<?> type = value.getClass();
        return type == String.class || type == Boolean.class || type == Character.class || type == Byte.class
                || type == Short.class || type == Integer.class || type == Long.class || type == Float.class
                || type == Double.class || type == BigInteger.class || type == BigDecimal.class;
    }

    private static ScriptException unsupported(InputPath path, String role, Object value) {
        return new ScriptException(ScriptException.Kind.EVALUATION_FAILED,
                "Unsupported QL input " + role + " at " + path.render() + ": " + value.getClass().getTypeName());
    }

    private static String inputLabel(String name, int index) {
        if (name != null && !name.isEmpty() && name.length() <= 128
                && Character.isJavaIdentifierStart(name.codePointAt(0))
                && name
                    .codePoints()
                    .allMatch(codePoint -> Character.isJavaIdentifierPart(codePoint)
                            && !Character.isIdentifierIgnorable(codePoint))) {
            return "[" + name + "]";
        }
        return "{input#" + index + "}";
    }

    private record InputPath(InputPath parent, String segment) {
        private static final InputPath ROOT = new InputPath(null, "$");

        private InputPath child(String segment) {
            return new InputPath(this, segment);
        }

        private String render() {
            Deque<String> segments = new ArrayDeque<>();
            int length = 0;
            for (InputPath path = this; path != null; path = path.parent()) {
                if (length + path.segment().length() > MAX_DIAGNOSTIC_PATH_CHARACTERS - 6) {
                    return "$[...]" + String.join("", segments);
                }
                segments.addFirst(path.segment());
                length += path.segment().length();
            }
            return String.join("", segments);
        }
    }
}
