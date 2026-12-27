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
package com.alibaba.compileflow.engine.core.type;

import com.alibaba.compileflow.engine.core.java.JavaSourceLiteral;
import com.google.common.primitives.Primitives;
import java.lang.reflect.Array;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import org.apache.commons.lang3.reflect.TypeUtils;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import org.apache.commons.lang3.StringUtils;

/**
 * Utilities for converting and describing process data types.
 *
 * @author yusu
 */
public final class DataTypes {
    private static final DateTimeFormatter DATE_FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ISO_LOCAL_TIME;
    private static final DateTimeFormatter DATETIME_FORMATTER = DateTimeFormatter.ISO_LOCAL_DATE_TIME;
    private static final Map<Class<?>, ConversionType> TYPE_CONVERSION_MAP = createConversionTypes();

    private DataTypes() {
    }

    private static Map<Class<?>, ConversionType> createConversionTypes() {
        Map<Class<?>, ConversionType> conversionTypes = new LinkedHashMap<>();
        for (ConversionType type : ConversionType.values()) {
            conversionTypes.put(type.getWrapperType(), type);
            if (type.getPrimitiveType() != null) {
                conversionTypes.put(type.getPrimitiveType(), type);
            }
        }
        return Map.copyOf(conversionTypes);
    }

    public static Class<?> getJavaClass(String type) {
        return getJavaClass(type, contextClassLoader());
    }

    private static ClassLoader contextClassLoader() {
        ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
        if (classLoader == null) {
            classLoader = DataTypes.class.getClassLoader();
        }
        return classLoader;
    }

    /**
     * Resolves a process data type against one exact application ClassLoader.
     */
    public static Class<?> getJavaClass(String type, ClassLoader classLoader) {
        if (StringUtils.isBlank(type)) {
            throw new DataTypeException.UnsupportedTypeException(type);
        }
        ClassLoader loader = Objects.requireNonNull(classLoader, "classLoader");
        JavaTypeParser.ParsedType parsedType = JavaTypeParser.parse(type);
        for (JavaTypeParser.TypeReference reference : parsedType.typeReferences()) {
            resolveTypeReference(reference, loader);
        }
        // Class identity includes the defining ClassLoader. A JVM-global cache keyed only by the
        // type name can return a class from another application or plugin loader and pin that
        // loader in memory. Class loaders already cache their own definitions, so resolve against
        // the current compilation scope directly.
        return computeJavaClass(parsedType, loader);
    }

    /**
     * Renders a validated process type using canonical Java names, preserving its generic and array structure.
     */
    public static String getJavaSourceTypeName(String type) {
        return getJavaSourceTypeName(type, contextClassLoader());
    }

    /**
     * Renders each referenced type against the owning application's class loader.
     */
    public static String getJavaSourceTypeName(String type, ClassLoader classLoader) {
        if (StringUtils.isBlank(type)) {
            throw new DataTypeException.UnsupportedTypeException(type);
        }
        ClassLoader loader = Objects.requireNonNull(classLoader, "classLoader");
        JavaTypeParser.ParsedType parsedType = JavaTypeParser.parse(type);
        StringBuilder source = new StringBuilder(type.length());
        int cursor = 0;
        for (JavaTypeParser.TypeReference reference : parsedType.typeReferences()) {
            source.append(type, cursor, reference.start()).append(
                    getJavaSourceTypeName(resolveTypeReference(reference, loader)));
            cursor = reference.end();
        }
        return source.append(type, cursor, type.length()).toString();
    }

    /**
     * Returns the Java source name of a resolved class, rejecting classes that cannot be named in source.
     */
    public static String getJavaSourceTypeName(Class<?> type) {
        String canonicalName = type.getCanonicalName();
        if (canonicalName == null) {
            throw new DataTypeException.UnsupportedTypeException(type.getName(), "class has no Java source name");
        }
        return canonicalName;
    }

    private static Class<?> resolveTypeReference(JavaTypeParser.TypeReference reference, ClassLoader classLoader) {
        Class<?> referencedType = getJavaClassInner(reference.rawName(), classLoader);
        if (reference.argumentCount() > 0 && referencedType.getTypeParameters().length != reference.argumentCount()) {
            throw new DataTypeException.UnsupportedTypeException(reference.rawName(),
                    "expected " + referencedType.getTypeParameters().length + " generic arguments but found " + reference.argumentCount());
        }
        return referencedType;
    }

    /**
     * Returns the direct generic arguments of a syntactically valid Java source type.
     *
     * <p>Nested arguments remain part of their containing source string. Insignificant whitespace is removed
     * while wildcard bounds retain their required token separators, so each concrete argument remains valid Java source.</p>
     *
     * @param type process-model Java type
     * @return immutable direct argument list, or an empty list for a raw type
     */
    public static List<String> getTypeArguments(String type) {
        if (StringUtils.isBlank(type)) {
            throw new DataTypeException.UnsupportedTypeException(type);
        }
        return JavaTypeParser.parse(type).typeArguments();
    }

    private static Class<?> computeJavaClass(JavaTypeParser.ParsedType parsedType, ClassLoader classLoader) {
        Class<?> baseClass = getJavaClassInner(parsedType.rawName(), classLoader);
        if (parsedType.arrayDimensions() == 0) {
            return baseClass;
        }
        try {
            return Array.newInstance(baseClass, new int[parsedType.arrayDimensions()]).getClass();
        } catch (IllegalArgumentException failure) {
            throw new DataTypeException.UnsupportedTypeException(parsedType.rawName(), "invalid array type");
        }
    }

    private static Class<?> getJavaClassInner(String type, ClassLoader classLoader) {
        Class<?> result = TypeAliases.getJavaClass(type);
        return result != null ? result : loadClass(type, classLoader);
    }

    private static Class<?> loadClass(String sourceName, ClassLoader classLoader) {
        // Process definitions use Java source (canonical) names, while
        // Class.forName requires JVM binary names for member classes. Try the
        // source name first, then progressively replace member separators from
        // right to left. Top-level classes normally succeed on the first try.
        String candidate = sourceName;
        while (true) {
            try {
                return Class.forName(candidate, false, classLoader);
            } catch (ClassNotFoundException notFound) {
                int separator = candidate.lastIndexOf('.');
                if (separator < 0) {
                    throw new DataTypeException.UnsupportedTypeException(sourceName,
                            "class is not visible to the current compilation class loader");
                }
                candidate = candidate.substring(0, separator) + '$' + candidate.substring(separator + 1);
            } catch (LinkageError | SecurityException failure) {
                throw new DataTypeException.UnsupportedTypeException(sourceName,
                        "class cannot be linked by the current compilation class loader");
            }
        }
    }

    public static Class<?> getWrapperClass(Class<?> type) {
        if (type == null || !type.isPrimitive()) {
            return type;
        }
        return Primitives.wrap(type);
    }

    public static String normalizeToObjectTypeName(String type) {
        if (StringUtils.isBlank(type)) {
            return type;
        }

        Class<?> known = TypeAliases.getJavaClass(type);
        if (known != null && (known.isPrimitive() || Primitives.isWrapperType(known))) {
            return Primitives.wrap(known).getName();
        }
        return type;
    }

    public static String getUnboxingMethodName(Class<?> primitiveType) {
        if (primitiveType == null) {
            throw new IllegalArgumentException("Primitive type cannot be null");
        }
        if (!primitiveType.isPrimitive()) {
            throw new IllegalArgumentException("Type " + primitiveType.getName() + " is not a primitive type");
        }

        if (primitiveType == short.class) {
            return "shortValue()";
        }
        if (primitiveType == int.class) {
            return "intValue()";
        }
        if (primitiveType == long.class) {
            return "longValue()";
        }
        if (primitiveType == double.class) {
            return "doubleValue()";
        }
        if (primitiveType == float.class) {
            return "floatValue()";
        }
        if (primitiveType == byte.class) {
            return "byteValue()";
        }
        if (primitiveType == char.class) {
            return "charValue()";
        }
        if (primitiveType == boolean.class) {
            return "booleanValue()";
        }

        throw new IllegalArgumentException("Unsupported primitive type: " + primitiveType.getName());
    }

    /**
     * Returns whether Java can assign the declared source type without a runtime conversion.
     */
    public static boolean isJavaAssignmentCompatible(Class<?> sourceType, Class<?> destType) {
        if (sourceType.equals(destType)) {
            return true;
        }
        if (!destType.isPrimitive()) {
            Class<?> sourceReference = getWrapperClass(sourceType);
            return destType.isAssignableFrom(sourceReference);
        }

        Class<?> sourcePrimitive = sourceType.isPrimitive() ? sourceType : Primitives.unwrap(sourceType);
        return isPrimitiveWideningConversion(sourcePrimitive, destType);
    }

    private static boolean isPrimitiveWideningConversion(Class<?> sourceType, Class<?> destType) {
        if (sourceType == null || !sourceType.isPrimitive() || !destType.isPrimitive()) {
            return false;
        }
        if (sourceType == destType) {
            return true;
        }
        if (sourceType == byte.class) {
            return destType == short.class || destType == int.class || destType == long.class || destType == float.class
                    || destType == double.class;
        }
        if (sourceType == short.class) {
            return destType == int.class || destType == long.class || destType == float.class
                    || destType == double.class;
        }
        if (sourceType == char.class) {
            return destType == int.class || destType == long.class || destType == float.class
                    || destType == double.class;
        }
        if (sourceType == int.class) {
            return destType == long.class || destType == float.class || destType == double.class;
        }
        if (sourceType == long.class) {
            return destType == float.class || destType == double.class;
        }
        // float -> double is a Java widening conversion, but keeping it on
        // the strict converter path preserves the public finite-number rule
        // for Float.NaN and infinities.
        return false;
    }

    /**
     * Generates Java for an explicitly supplied input literal.
     */
    public static DefaultValueCode generateInputLiteralCode(Class<?> type, String value) {
        requireInputLiteral(type, value);
        return generateDefaultValueCode(type, value);
    }

    /**
     * Parses an explicit input literal once the called process parameter type is known.
     */
    public static Object parseInputLiteral(Class<?> type, String value) {
        requireInputLiteral(type, value);
        return parseDefaultValue(type, value);
    }

    private static void requireInputLiteral(Class<?> type, String value) {
        Objects.requireNonNull(value, "input literal");
        Class<?> boxed = getWrapperClass(type);
        if (value.isBlank() && (boxed == Boolean.class || Number.class.isAssignableFrom(boxed))) {
            throw new DataTypeException("Blank input literal for " + type.getTypeName() + " requires an explicit value");
        }
    }

    public static DefaultValueCode generateDefaultValueCode(Class<?> type, String value) {
        Class<?> targetType = Objects.requireNonNull(type, "type");
        if (value == null
                || (value.isBlank() && targetType != String.class && targetType != char.class
                && targetType != Character.class)) {
            return defaultValueCode(targetType, getNullValueString(targetType));
        }
        try {
            if (targetType.isPrimitive()) {
                return defaultValueCode(targetType, getPrimitiveDefaultValue(targetType, value));
            }
            return getObjectDefaultValue(targetType, value);
        } catch (DataTypeException.UnsupportedTypeException failure) {
            throw failure;
        } catch (DataTypeException.ConversionException failure) {
            // Parsing helpers report their immediate representation
            // (for example LocalDate). At the public boundary, diagnostics
            // must identify the type declared by the process definition.
            throw new DataTypeException.ConversionException("String", targetType.getName() + " literal");
        }
    }

    /**
     * Parses a declared default with the same rules used by generated Java source.
     */
    public static Object parseDefaultValue(Class<?> type, String value) {
        Class<?> targetType = Objects.requireNonNull(type, "type");
        generateDefaultValueCode(targetType, value);
        if (value == null
                || (value.isBlank() && targetType != String.class && targetType != char.class
                && targetType != Character.class)) {
            return targetType.isPrimitive() ? Array.get(Array.newInstance(targetType, 1), 0) : null;
        }
        return transfer(value, getWrapperClass(targetType));
    }

    private static String getPrimitiveDefaultValue(Class<?> type, String value) {
        String literal = value.trim();
        try {
            if (type == short.class) {
                return "(short)" + Short.parseShort(literal);
            }
            if (type == int.class) {
                return Integer.toString(Integer.parseInt(literal));
            }
            if (type == long.class) {
                return Long.toString(Long.parseLong(literal)) + "L";
            }
            if (type == double.class) {
                double parsed = Double.parseDouble(literal);
                requireFinite(parsed, value);
                return Double.toString(parsed);
            }
            if (type == float.class) {
                float parsed = Float.parseFloat(literal);
                requireFinite(parsed, value);
                return Float.toString(parsed) + "F";
            }
            if (type == byte.class) {
                return "(byte)" + Byte.parseByte(literal);
            }
            if (type == char.class) {
                if (value.length() != 1) {
                    throw new IllegalArgumentException("A char default must contain one character");
                }
                return JavaSourceLiteral.characterLiteral(value.charAt(0));
            }
            if (type == boolean.class) {
                if ("true".equalsIgnoreCase(literal)) {
                    return "true";
                }
                if ("false".equalsIgnoreCase(literal)) {
                    return "false";
                }
                throw new IllegalArgumentException("Not a boolean literal");
            }
        } catch (IllegalArgumentException failure) {
            throw new DataTypeException.ConversionException("String", type.getName() + " literal");
        }
        throw new DataTypeException.UnsupportedTypeException(type.getName());
    }

    private static DefaultValueCode getObjectDefaultValue(Class<?> type, String value) {
        if (type == String.class) {
            return defaultValueCode(type, JavaSourceLiteral.stringExpression(value));
        }
        if (type == Short.class) {
            return defaultValueCode(type,
                    "java.lang.Short.valueOf(" + getPrimitiveDefaultValue(short.class, value) + ")");
        }
        if (type == Integer.class) {
            return defaultValueCode(type,
                    "java.lang.Integer.valueOf(" + getPrimitiveDefaultValue(int.class, value) + ")");
        }
        if (type == Long.class) {
            return defaultValueCode(type, "java.lang.Long.valueOf(" + getPrimitiveDefaultValue(long.class, value) + ")");
        }
        if (type == Double.class) {
            return defaultValueCode(type,
                    "java.lang.Double.valueOf(" + getPrimitiveDefaultValue(double.class, value) + ")");
        }
        if (type == Float.class) {
            return defaultValueCode(type,
                    "java.lang.Float.valueOf(" + getPrimitiveDefaultValue(float.class, value) + ")");
        }
        if (type == Byte.class) {
            return defaultValueCode(type, "java.lang.Byte.valueOf(" + getPrimitiveDefaultValue(byte.class, value) + ")");
        }
        if (type == Character.class) {
            return defaultValueCode(type,
                    "java.lang.Character.valueOf(" + getPrimitiveDefaultValue(char.class, value) + ")");
        }
        if (type == Boolean.class) {
            return defaultValueCode(type,
                    "java.lang.Boolean.valueOf(" + getPrimitiveDefaultValue(boolean.class, value) + ")");
        }
        if (type == BigDecimal.class) {
            try {
                String canonical = new BigDecimal(value.trim()).toString();
                return defaultValueCode(type,
                        "new java.math.BigDecimal(" + JavaSourceLiteral.stringExpression(canonical) + ")");
            } catch (NumberFormatException failure) {
                throw new DataTypeException.ConversionException("String", BigDecimal.class.getName() + " literal");
            }
        }
        if (type == BigInteger.class) {
            try {
                String canonical = new BigInteger(value.trim()).toString();
                return defaultValueCode(type,
                        "new java.math.BigInteger(" + JavaSourceLiteral.stringExpression(canonical) + ")");
            } catch (NumberFormatException failure) {
                throw new DataTypeException.ConversionException("String", BigInteger.class.getName() + " literal");
            }
        }
        if (type == LocalDate.class) {
            LocalDate parsed = parseLocalDate(value);
            return defaultValueCode(type, "java.time.LocalDate.parse(\"" + parsed + "\")");
        }
        if (type == LocalTime.class) {
            LocalTime parsed = parseLocalTime(value);
            return defaultValueCode(type, "java.time.LocalTime.parse(\"" + parsed + "\")");
        }
        if (type == LocalDateTime.class) {
            LocalDateTime parsed = parseLocalDateTime(value);
            return defaultValueCode(type, "java.time.LocalDateTime.parse(\"" + parsed + "\")");
        }
        if (type == Instant.class) {
            Instant parsed = parseInstant(value);
            return defaultValueCode(type, "java.time.Instant.parse(\"" + parsed + "\")");
        }
        if (type == java.sql.Date.class) {
            LocalDate parsed = parseLocalDate(value);
            toSqlDateExact(parsed, value);
            return defaultValueCode(type, "java.sql.Date.valueOf(java.time.LocalDate.parse(\"" + parsed + "\"))",
                    LocalDate.class);
        }
        if (type == Time.class) {
            LocalTime parsed = parseLocalTime(value);
            if (parsed.getNano() != 0) {
                throw conversionFailure(value, Time.class);
            }
            return defaultValueCode(type, "java.sql.Time.valueOf(\"" + Time.valueOf(parsed) + "\")");
        }
        if (type == Timestamp.class) {
            return getTimestampDefaultValue(value);
        }
        if (type == Date.class) {
            Instant parsed = parseInstant(value);
            toUtilDateExact(parsed, value);
            return defaultValueCode(type, "new java.util.Date(" + parsed.toEpochMilli() + "L)");
        }
        throw new DataTypeException.UnsupportedTypeException(type.getName());
    }

    private static DefaultValueCode getTimestampDefaultValue(String value) {
        try {
            LocalDateTime parsed = parseLocalDateTime(value);
            toSqlTimestampExact(parsed, value);
            return defaultValueCode(Timestamp.class,
                    "java.sql.Timestamp.valueOf(java.time.LocalDateTime.parse(\"" + parsed + "\"))", LocalDateTime.class);
        } catch (DataTypeException.ConversionException localFailure) {
            Instant parsed = parseInstant(value);
            toSqlTimestampExact(parsed, value);
            return defaultValueCode(Timestamp.class,
                    "java.sql.Timestamp.from(java.time.Instant.parse(\"" + parsed + "\"))", Instant.class);
        }
    }

    private static DefaultValueCode defaultValueCode(Class<?> targetType, String expression,
            Class<?>... additionalTypes) {
        List<Class<?>> referencedTypes = new ArrayList<>(1 + additionalTypes.length);
        if (!targetType.isPrimitive()) {
            referencedTypes.add(targetType);
        }
        for (Class<?> additionalType : additionalTypes) {
            referencedTypes.add(additionalType);
        }
        return new DefaultValueCode(expression, referencedTypes);
    }

    private static void requireFinite(double value, String source) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("Non-finite numeric default: " + source);
        }
    }

    private static void requireFinite(float value, String source) {
        if (!Float.isFinite(value)) {
            throw new IllegalArgumentException("Non-finite numeric default: " + source);
        }
    }

    private static String getNullValueString(Class<?> type) {
        if (type.isPrimitive()) {
            if (type == boolean.class) {
                return "false";
            }
            if (type == char.class) {
                return "'\\0'";
            }
            return "0";
        }
        return "null";
    }

    /**
     * Checks whether a non-null value of the declared source type could reach the target
     * through an identity assignment or one of the built-in conversions. Value-dependent
     * checks such as numeric range and date parsing still take place during conversion.
     */
    public static boolean canTransfer(Class<?> source, Class<?> target) {
        Class<?> from = getWrapperClass(source);
        Class<?> to = getWrapperClass(target);
        if (typesOverlap(from, to)) {
            return true;
        }
        ConversionType conversion = TYPE_CONVERSION_MAP.get(to);
        return conversion != null && conversion.acceptsSource(from);
    }

    /**
     * Rejects declared mappings that cannot produce a compatible non-null value.
     * Value-dependent narrowing and erased type information remain runtime concerns.
     */
    public static boolean canMapDeclaredType(String source, String target, ClassLoader loader) {
        Class<?> from = getJavaClass(source, loader);
        Class<?> to = getJavaClass(target, loader);
        if (!canTransfer(from, to)) {
            return false;
        }
        if (from.isArray() && to.isArray()) {
            return canMapDeclaredType(arrayComponent(source), arrayComponent(target), loader);
        }
        if (!from.isAssignableFrom(to) && !to.isAssignableFrom(from)) {
            return true;
        }
        Class<?> common = from.isAssignableFrom(to) ? from : to;
        if (common.getTypeParameters().length == 0) {
            return true;
        }
        return declaredArgumentsMayOverlap(declaredType(source, loader), declaredType(target, loader), common);
    }

    private static boolean declaredArgumentsMayOverlap(Type source, Type target, Class<?> common) {
        Map<TypeVariable<?>, Type> sourceArguments = TypeUtils.getTypeArguments(source, common);
        Map<TypeVariable<?>, Type> targetArguments = TypeUtils.getTypeArguments(target, common);
        if (sourceArguments == null || targetArguments == null) {
            return true;
        }
        for (TypeVariable<?> parameter : common.getTypeParameters()) {
            Type left = sourceArguments.containsKey(parameter)
                    ? TypeUtils.unrollVariables(sourceArguments, sourceArguments.get(parameter))
                    : null;
            Type right = targetArguments.containsKey(parameter)
                    ? TypeUtils.unrollVariables(targetArguments, targetArguments.get(parameter))
                    : null;
            if (!genericArgumentsMayOverlap(left, right)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Checks the readable element type of an Iterable, including its inherited generic declaration.
     * An unresolved raw element remains a runtime check.
     */
    public static boolean canReadIterableElementAs(String collectionType, String itemType) {
        ClassLoader loader = contextClassLoader();
        Map<TypeVariable<?>, Type> arguments =
                TypeUtils.getTypeArguments(declaredType(collectionType, loader), Iterable.class);
        if (arguments == null) {
            return false;
        }
        Type element = arguments.get(Iterable.class.getTypeParameters()[0]);
        if (element != null) {
            element = TypeUtils.unrollVariables(arguments, element);
        }
        if (element instanceof WildcardType wildcard) {
            element = TypeUtils.getImplicitUpperBounds(wildcard)[0];
        }
        if (element == null || element instanceof TypeVariable<?>) {
            return true;
        }
        return TypeUtils.isAssignable(element, declaredType(normalizeToObjectTypeName(itemType), loader));
    }

    /**
     * Compares exact Java type declarations, including nested arguments, wildcard bounds and arrays.
     */
    public static boolean sameDeclaredType(String left, String right) {
        ClassLoader loader = contextClassLoader();
        return TypeUtils.equals(declaredType(left, loader), declaredType(right, loader));
    }

    private static String arrayComponent(String type) {
        int end = type.lastIndexOf('[');
        return type.substring(0, end).stripTrailing();
    }

    private static Type declaredType(String source, ClassLoader loader) {
        JavaTypeParser.ParsedType parsed = JavaTypeParser.parse(source);
        Class<?> raw = getJavaClassInner(parsed.rawName(), loader);
        Type type = raw;
        if (!parsed.typeArguments().isEmpty()) {
            Type[] arguments =
                    parsed
                .typeArguments()
                .stream()
                .map(argument -> declaredArgument(argument, loader))
                .toArray(Type[]::new);
            type = TypeUtils.parameterize(raw, arguments);
        }
        for (int dimension = 0; dimension < parsed.arrayDimensions(); dimension++) {
            type = type instanceof Class<?> component
                    ? Array.newInstance(component, 0).getClass()
                    : TypeUtils.genericArrayType(type);
        }
        return type;
    }

    private static Type declaredArgument(String argument, ClassLoader loader) {
        if (argument.equals("?")) {
            return TypeUtils.WILDCARD_ALL;
        }
        if (argument.startsWith("? extends ")) {
            return TypeUtils
                .wildcardType()
                .withUpperBounds(declaredType(argument.substring("? extends ".length()), loader))
                .build();
        }
        if (argument.startsWith("? super ")) {
            return TypeUtils
                .wildcardType()
                .withLowerBounds(declaredType(argument.substring("? super ".length()), loader))
                .build();
        }
        return declaredType(argument, loader);
    }

    private static boolean genericArgumentsMayOverlap(Type left, Type right) {
        if (left == null || right == null || left instanceof TypeVariable<?> || right instanceof TypeVariable<?>) {
            return true;
        }
        if (TypeUtils.equals(left, right)) {
            return true;
        }
        if (left instanceof WildcardType first && right instanceof WildcardType second) {
            return wildcardBoundsMayOverlap(first, second);
        }
        if (left instanceof WildcardType) {
            return TypeUtils.isAssignable(right, left);
        }
        if (right instanceof WildcardType) {
            return TypeUtils.isAssignable(left, right);
        }
        return false;
    }

    private static boolean wildcardBoundsMayOverlap(WildcardType first, WildcardType second) {
        // A Java wildcard has a single explicit bound. A common type argument must be
        // above each lower bound and below both upper bounds. No scalar conversions apply.
        Type left = TypeUtils.getImplicitUpperBounds(first)[0];
        Type right = TypeUtils.getImplicitUpperBounds(second)[0];
        if (first.getLowerBounds().length > 0) {
            return TypeUtils.isAssignable(first.getLowerBounds()[0], right);
        }
        if (second.getLowerBounds().length > 0) {
            return TypeUtils.isAssignable(second.getLowerBounds()[0], left);
        }
        Class<?> a = TypeUtils.getRawType(left, null);
        Class<?> b = TypeUtils.getRawType(right, null);
        if (a == null || b == null) {
            return true;
        }
        // Unrelated open interfaces may still have a common implementation.
        if (!a.isAssignableFrom(b) && !b.isAssignableFrom(a)) {
            return typesOverlap(a, b);
        }
        Class<?> common = a.isAssignableFrom(b) ? a : b;
        return common.getTypeParameters().length == 0 || declaredArgumentsMayOverlap(left, right, common);
    }

    private static boolean typesOverlap(Class<?> first, Class<?> second) {
        return first.isAssignableFrom(second) || second.isAssignableFrom(first)
                || (first.isInterface() && !java.lang.reflect.Modifier.isFinal(second.getModifiers()))
                || (second.isInterface() && !java.lang.reflect.Modifier.isFinal(first.getModifiers()));
    }

    @SuppressWarnings("unchecked")
    public static <T> T transfer(Object value, Class<T> type) {
        Class<T> targetType = Objects.requireNonNull(type, "type");
        if (value == null) {
            return null;
        }

        if (targetType.isInstance(value)) {
            return (T) value;
        }

        ConversionType conversionType = TYPE_CONVERSION_MAP.get(targetType);
        if (conversionType != null) {
            try {
                return (T) conversionType.convert(value);
            } catch (SourceReadFailure failure) {
                throw new DataTypeException.SourceReadException(value.getClass().getName(), targetType.getName());
            } catch (DataTypeException failure) {
                throw failure;
            } catch (RuntimeException failure) {
                throw new DataTypeException.ConversionException(value.getClass().getName(), targetType.getName());
            }
        }

        throw new DataTypeException.ConversionException(value.getClass().getName(), targetType.getName());
    }

    // Conversion failures do not imply that an application accessor returned an invalid value.
    // Keep this marker private and never retain the callback exception or its potentially sensitive text.
    private static final class SourceReadFailure extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private static <T> T readSource(Supplier<T> read) {
        try {
            return read.get();
        } catch (RuntimeException failure) {
            throw new SourceReadFailure();
        }
    }

    private static Object safeShortValue(Object value) {
        try {
            long converted = toExactLong(value);
            if (converted < Short.MIN_VALUE || converted > Short.MAX_VALUE) {
                throw new ArithmeticException("short overflow");
            }
            return (short) converted;
        } catch (ArithmeticException | NumberFormatException failure) {
            throw conversionFailure(value, Short.class);
        }
    }

    // --------- Strict conversion helpers ---------
    private static Object safeIntValue(Object value) {
        try {
            long converted = toExactLong(value);
            if (converted < Integer.MIN_VALUE || converted > Integer.MAX_VALUE) {
                throw new ArithmeticException("integer overflow");
            }
            return (int) converted;
        } catch (ArithmeticException | NumberFormatException failure) {
            throw conversionFailure(value, Integer.class);
        }
    }

    private static Object safeLongValue(Object value) {
        try {
            return toExactLong(value);
        } catch (ArithmeticException | NumberFormatException failure) {
            throw conversionFailure(value, Long.class);
        }
    }

    private static Object safeByteValue(Object value) {
        try {
            long converted = toExactLong(value);
            if (converted < Byte.MIN_VALUE || converted > Byte.MAX_VALUE) {
                throw new ArithmeticException("byte overflow");
            }
            return (byte) converted;
        } catch (ArithmeticException | NumberFormatException failure) {
            throw conversionFailure(value, Byte.class);
        }
    }

    private static Object safeDoubleValue(Object value) {
        double converted;
        try {
            converted = value instanceof Number
                    ? readSource(((Number) value)::doubleValue)
                    : Double.parseDouble(requireText(value));
        } catch (NumberFormatException failure) {
            throw conversionFailure(value, Double.class);
        }
        if (!Double.isFinite(converted)) {
            throw conversionFailure(value, Double.class);
        }
        return converted;
    }

    private static Object safeFloatValue(Object value) {
        float converted;
        try {
            converted = value instanceof Number
                    ? readSource(((Number) value)::floatValue)
                    : Float.parseFloat(requireText(value));
        } catch (NumberFormatException failure) {
            throw conversionFailure(value, Float.class);
        }
        if (!Float.isFinite(converted)) {
            throw conversionFailure(value, Float.class);
        }
        return converted;
    }

    private static Object safeBigDecimalValue(Object value) {
        try {
            return toBigDecimal(value);
        } catch (NumberFormatException failure) {
            throw conversionFailure(value, BigDecimal.class);
        }
    }

    private static Object safeBigIntegerValue(Object value) {
        try {
            if (value instanceof BigInteger integer) {
                return integer;
            }
            if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
                return BigInteger.valueOf(((Number) value).longValue());
            }
            if (value instanceof Float || value instanceof Double) {
                // Integer targets need the actual binary value, not its shortest decimal rendering.
                return new BigDecimal(((Number) value).doubleValue()).toBigIntegerExact();
            }
            return toBigDecimal(value).toBigIntegerExact();
        } catch (ArithmeticException | NumberFormatException failure) {
            throw conversionFailure(value, BigInteger.class);
        }
    }

    private static long toExactLong(Object value) {
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
            return ((Number) value).longValue();
        }
        if (value instanceof BigInteger integer) {
            return integer.longValueExact();
        }
        if (value instanceof Float || value instanceof Double) {
            double number = ((Number) value).doubleValue();
            // Long.MAX_VALUE rounds up to 2^63 as a double. The upper bound must be exclusive.
            if (number >= -0x1.0p63 && number < 0x1.0p63 && number == (long) number) {
                return (long) number;
            }
            throw new ArithmeticException("Expected a finite integral value in the long range");
        }
        return toBigDecimal(value).longValueExact();
    }

    private static BigDecimal toBigDecimal(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof BigInteger integer) {
            return new BigDecimal(integer);
        }
        if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
            return BigDecimal.valueOf(((Number) value).longValue());
        }
        if (value instanceof Double number && !Double.isFinite(number)) {
            throw new NumberFormatException("Non-finite double");
        }
        if (value instanceof Float number && !Float.isFinite(number)) {
            throw new NumberFormatException("Non-finite float");
        }
        if (value instanceof Number || value instanceof CharSequence) {
            return new BigDecimal(requireText(value));
        }
        throw new NumberFormatException("Unsupported numeric source type");
    }

    private static Object safeBooleanValue(Object value) {
        if (value instanceof Boolean) {
            return value;
        }
        if (value instanceof CharSequence) {
            String text = requireText(value);
            if ("true".equalsIgnoreCase(text)) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(text)) {
                return Boolean.FALSE;
            }
        }
        throw conversionFailure(value, Boolean.class);
    }

    private static Object safeCharValue(Object value) {
        if (value instanceof Character) {
            return value;
        }
        if (value instanceof CharSequence sequence && readSource(sequence::length) == 1) {
            return readSource(() -> sequence.charAt(0));
        }
        throw conversionFailure(value, Character.class);
    }

    private static Object safeStringValue(Object value) {
        return value instanceof String ? value : readSource(value::toString);
    }

    private static Object safeLocalDateValue(Object value) {
        if (value instanceof java.sql.Date date) {
            return readSource(date::toLocalDate);
        }
        return parseLocalDate(temporalText(value));
    }

    private static Object safeLocalTimeValue(Object value) {
        if (value instanceof Time time) {
            return readSource(time::toLocalTime);
        }
        return parseLocalTime(temporalText(value));
    }

    private static Object safeLocalDateTimeValue(Object value) {
        if (value instanceof Timestamp timestamp) {
            return readSource(timestamp::toLocalDateTime);
        }
        return parseLocalDateTime(temporalText(value));
    }

    private static Instant readInstant(Date date) {
        // These two JDBC types deliberately do not implement Date.toInstant().
        if (date instanceof java.sql.Date || date instanceof Time) {
            throw conversionFailure(date, Instant.class);
        }
        return readSource(date::toInstant);
    }

    private static Object safeInstantValue(Object value) {
        if (value instanceof Date date) {
            return readInstant(date);
        }
        return parseInstant(temporalText(value));
    }

    private static Object safeSqlDateValue(Object value) {
        try {
            LocalDate date = value instanceof LocalDate localDate ? localDate : parseLocalDate(temporalText(value));
            return toSqlDateExact(date, value);
        } catch (SourceReadFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw conversionFailure(value, java.sql.Date.class);
        }
    }

    private static Object safeSqlTimeValue(Object value) {
        try {
            LocalTime time = value instanceof LocalTime localTime ? localTime : parseLocalTime(temporalText(value));
            if (time.getNano() != 0) {
                throw conversionFailure(value, Time.class);
            }
            return Time.valueOf(time);
        } catch (SourceReadFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw conversionFailure(value, Time.class);
        }
    }

    private static Object safeSqlTimestampValue(Object value) {
        try {
            if (value instanceof LocalDateTime dateTime) {
                return toSqlTimestampExact(dateTime, value);
            }
            if (value instanceof Instant instant) {
                return toSqlTimestampExact(instant, value);
            }
            if (value instanceof Date date) {
                return toSqlTimestampExact(readInstant(date), value);
            }
            String text = temporalText(value);
            try {
                return toSqlTimestampExact(parseLocalDateTime(text), value);
            } catch (DataTypeException.ConversionException localFailure) {
                return toSqlTimestampExact(parseInstant(text), value);
            }
        } catch (SourceReadFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw conversionFailure(value, Timestamp.class);
        }
    }

    private static java.sql.Date toSqlDateExact(LocalDate date, Object source) {
        try {
            java.sql.Date converted = java.sql.Date.valueOf(date);
            if (!converted.toLocalDate().equals(date)) {
                throw conversionFailure(source, java.sql.Date.class);
            }
            return converted;
        } catch (RuntimeException failure) {
            throw conversionFailure(source, java.sql.Date.class);
        }
    }

    private static Timestamp toSqlTimestampExact(LocalDateTime dateTime, Object source) {
        try {
            Timestamp converted = Timestamp.valueOf(dateTime);
            if (!converted.toLocalDateTime().equals(dateTime)) {
                throw conversionFailure(source, Timestamp.class);
            }
            return converted;
        } catch (RuntimeException failure) {
            throw conversionFailure(source, Timestamp.class);
        }
    }

    private static Timestamp toSqlTimestampExact(Instant instant, Object source) {
        try {
            Timestamp converted = Timestamp.from(instant);
            if (!converted.toInstant().equals(instant)) {
                throw conversionFailure(source, Timestamp.class);
            }
            return converted;
        } catch (RuntimeException failure) {
            throw conversionFailure(source, Timestamp.class);
        }
    }

    private static Object safeUtilDateValue(Object value) {
        try {
            Instant instant = value instanceof Instant source ? source : parseInstant(temporalText(value));
            return toUtilDateExact(instant, value);
        } catch (SourceReadFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw conversionFailure(value, Date.class);
        }
    }

    private static Date toUtilDateExact(Instant instant, Object source) {
        try {
            Date converted = Date.from(instant);
            if (!converted.toInstant().equals(instant)) {
                throw conversionFailure(source, Date.class);
            }
            return converted;
        } catch (DataTypeException failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw conversionFailure(source, Date.class);
        }
    }

    private static LocalDate parseLocalDate(String source) {
        try {
            return LocalDate.parse(source.trim(), DATE_FORMATTER);
        } catch (DateTimeParseException failure) {
            throw conversionFailure(source, LocalDate.class);
        }
    }

    private static LocalTime parseLocalTime(String source) {
        try {
            return LocalTime.parse(source.trim(), TIME_FORMATTER);
        } catch (DateTimeParseException failure) {
            throw conversionFailure(source, LocalTime.class);
        }
    }

    private static LocalDateTime parseLocalDateTime(String source) {
        try {
            return LocalDateTime.parse(source.trim(), DATETIME_FORMATTER);
        } catch (DateTimeParseException failure) {
            throw conversionFailure(source, LocalDateTime.class);
        }
    }

    private static Instant parseInstant(String source) {
        try {
            return Instant.parse(source.trim());
        } catch (DateTimeParseException failure) {
            throw conversionFailure(source, Instant.class);
        }
    }

    private static String temporalText(Object value) {
        if (!(value instanceof CharSequence)) {
            throw new IllegalArgumentException("Expected ISO temporal text");
        }
        return requireText(value);
    }

    private static String requireText(Object value) {
        if (!(value instanceof CharSequence) && !(value instanceof Number)) {
            throw new IllegalArgumentException("Value is not textual or numeric");
        }
        String text = readSource(value::toString).trim();
        if (text.isEmpty()) {
            throw new IllegalArgumentException("Value is blank");
        }
        return text;
    }

    private static DataTypeException.ConversionException conversionFailure(Object value, Class<?> targetType) {
        return new DataTypeException.ConversionException(value == null ? "null" : value.getClass().getName(),
                targetType.getName());
    }

    // Type conversion strategy pattern for O(1) lookup
    private enum ConversionType {
        SHORT(Short.class, short.class, DataTypes::safeShortValue, Number.class, CharSequence.class),
        INTEGER(Integer.class, int.class, DataTypes::safeIntValue, Number.class, CharSequence.class),
        LONG(Long.class, long.class, DataTypes::safeLongValue, Number.class, CharSequence.class),
        DOUBLE(Double.class, double.class, DataTypes::safeDoubleValue, Number.class, CharSequence.class),
        FLOAT(Float.class, float.class, DataTypes::safeFloatValue, Number.class, CharSequence.class),
        BYTE(Byte.class, byte.class, DataTypes::safeByteValue, Number.class, CharSequence.class),
        BOOLEAN(Boolean.class, boolean.class, DataTypes::safeBooleanValue, CharSequence.class),
        CHARACTER(Character.class, char.class, DataTypes::safeCharValue, CharSequence.class),
        STRING(String.class, null, DataTypes::safeStringValue, Object.class),
        SQL_DATE(java.sql.Date.class, null, DataTypes::safeSqlDateValue, CharSequence.class, LocalDate.class),
        SQL_TIME(Time.class, null, DataTypes::safeSqlTimeValue, CharSequence.class, LocalTime.class),
        SQL_TIMESTAMP(Timestamp.class, null, DataTypes::safeSqlTimestampValue, CharSequence.class, Date.class,
                LocalDateTime.class, Instant.class),
        UTIL_DATE(Date.class, null, DataTypes::safeUtilDateValue, CharSequence.class, Instant.class),
        LOCAL_DATE(LocalDate.class, null, DataTypes::safeLocalDateValue, CharSequence.class, java.sql.Date.class),
        LOCAL_TIME(LocalTime.class, null, DataTypes::safeLocalTimeValue, CharSequence.class, Time.class),
        LOCAL_DATE_TIME(LocalDateTime.class, null, DataTypes::safeLocalDateTimeValue, CharSequence.class,
                Timestamp.class),
        INSTANT(Instant.class, null, DataTypes::safeInstantValue, CharSequence.class, Date.class),
        BIG_DECIMAL(BigDecimal.class, null, DataTypes::safeBigDecimalValue, Number.class, CharSequence.class),
        BIG_INTEGER(BigInteger.class, null, DataTypes::safeBigIntegerValue, Number.class, CharSequence.class);
        private final Class<?> wrapperType;
        private final Class<?> primitiveType;
        private final Function<Object, Object> converter;
        private final Class<?>[] sourceTypes;

        ConversionType(Class<?> wrapperType, Class<?> primitiveType, Function<Object, Object> converter,
                Class<?>... sourceTypes) {
            this.wrapperType = wrapperType;
            this.primitiveType = primitiveType;
            this.converter = converter;
            this.sourceTypes = sourceTypes;
        }

        boolean acceptsSource(Class<?> source) {
            // JDBC date-only and time-only values do not implement Date.toInstant().
            if ((this == INSTANT || this == SQL_TIMESTAMP)
                    && (java.sql.Date.class.isAssignableFrom(source) || Time.class.isAssignableFrom(source))) {
                return false;
            }
            for (Class<?> accepted : sourceTypes) {
                if (typesOverlap(source, accepted)) {
                    return true;
                }
            }
            return false;
        }

        public Class<?> getWrapperType() {
            return wrapperType;
        }

        public Class<?> getPrimitiveType() {
            return primitiveType;
        }

        public Object convert(Object value) {
            return converter.apply(value);
        }
    }

    /**
     * One validated Java default-value expression with fully qualified type references.
     *
     * @param expression      Java source expression
     * @param referencedTypes types available for collision-aware import shortening
     */
    public record DefaultValueCode(String expression, List<Class<?>> referencedTypes) {
        public DefaultValueCode {
            expression = Objects.requireNonNull(expression, "expression");
            referencedTypes = List.copyOf(Objects.requireNonNull(referencedTypes, "referencedTypes"));
        }
    }
}
