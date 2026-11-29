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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DurableJavaExpressionValidatorTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void rejectsAmbiguousOrRestrictedSlotNamesBeforeAttribution() {
        DurableJavaExpressionValidator validator = new DurableJavaExpressionValidator();
        for (String name : List.of("record", "sealed", "permits", "var", "yield", "_",
                ("customer" + (char) 0x200c + "id"))) {
            assertThatThrownBy(() -> validator.validate("true", Map.of(name, "int"),
                    DurableExpressionValidator.TargetType.BOOLEAN))
                .as(name)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Invalid Java expression slot: " + name);
        }
    }

    @Test
    void preservesExactUnicodeAndInternalSlotNames() {
        DurableJavaExpressionValidator validator = new DurableJavaExpressionValidator();
        for (String name : List.of("数量", "𐐀value", "_cf$slot", "__cf_slot")) {
            assertThat(validator.validate(name + " > 0", Map.of(name, "int"),
                    DurableExpressionValidator.TargetType.BOOLEAN))
                .as(name)
                .isEmpty();
        }
    }

    @Test
    void trailingLineCommentDoesNotConsumeTheGeneratedExpressionBoundary() {
        assertThat(new DurableJavaExpressionValidator()
            .validate("true // harmless comment", Map.of(), DurableExpressionValidator.TargetType.BOOLEAN))
            .isEmpty();
    }

    @Test
    void usesCanonicalSourceTypesForNestedClassesAndMultipleArrayDimensions() {
        for (String declaration :
                List.of("java.lang.String[][]", "java.lang.Thread$State", "java.lang.Thread$State[][]",
                        "java.util.List<java.lang.Thread$State>")) {
            assertThat(new DurableJavaExpressionValidator()
                .validate("value != null", Map.of("value", declaration), DurableExpressionValidator.TargetType.BOOLEAN))
                .as(declaration)
                .isEmpty();
        }
    }

    @Test
    void acceptsEqualityForTheSameConcreteEnumType() {
        DurableJavaExpressionValidator validator = new DurableJavaExpressionValidator();
        Map<String, String> types = Map.of("day", "java.time.DayOfWeek", "otherDay", "java.time.DayOfWeek");
        for (String expression :
                List.of("day == otherDay", "day != otherDay", "day == java.time.DayOfWeek.MONDAY",
                        "java.time.DayOfWeek.TUESDAY != day",
                        "java.time.DayOfWeek.MONDAY == java.time.DayOfWeek.TUESDAY", "day == null", "day != null")) {
            assertThat(validator.validate(expression, types, DurableExpressionValidator.TargetType.BOOLEAN))
                .as(expression)
                .isEmpty();
        }
    }

    @Test
    void rejectsIdentityComparisonForOtherReferenceTypes() {
        DurableJavaExpressionValidator validator = new DurableJavaExpressionValidator();
        for (String type : List.of("java.lang.Object", "java.lang.String", "java.lang.Integer", "java.lang.Enum")) {
            for (String expression : List.of("left == right", "left != right")) {
                assertThat(validator.validate(expression, Map.of("left", type, "right", type),
                        DurableExpressionValidator.TargetType.BOOLEAN))
                    .as(type + ": " + expression)
                    .anyMatch(problem -> problem.contains("Reference ==/!="));
            }
        }
        assertThat(validator.validate("day == value", Map.of("day", "java.time.DayOfWeek", "value", "java.lang.Object"),
                DurableExpressionValidator.TargetType.BOOLEAN))
            .anyMatch(problem -> problem.contains("Reference ==/!="));
    }

    @Test
    void rejectsWildcardEnumSlotTypesBeforeAttribution() {
        assertThatThrownBy(() -> new DurableJavaExpressionValidator()
            .validate("left == right", Map.of("left", "java.lang.Enum<?>", "right", "java.lang.Enum<?>"),
                    DurableExpressionValidator.TargetType.BOOLEAN))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Invalid Java expression slot type");
    }

    @Test
    void enumConstantsDoNotAllowEvaluatedQualifiersOrOtherStaticFields() {
        DurableJavaExpressionValidator validator = new DurableJavaExpressionValidator();
        Map<String, String> types = Map.of("day", "java.time.DayOfWeek");
        for (String expression : List.of("day.MONDAY == day", "java.time.DayOfWeek.valueOf(\"MONDAY\").MONDAY == day")) {
            assertThat(validator.validate(expression, types, DurableExpressionValidator.TargetType.BOOLEAN))
                .as(expression)
                .anyMatch(problem -> problem.contains("Enum constants must be qualified"));
        }
        assertThat(validator.validate("java.lang.Integer.MAX_VALUE == 42", Map.of(),
                DurableExpressionValidator.TargetType.BOOLEAN))
            .anyMatch(problem -> problem.contains("Field access is not allowed"));
    }

    @Test
    void attributesApplicationTypesFromTheExactDeploymentClassLoader() throws Exception {
        String typeName = "isolated.OrderValue";
        Path source = temporaryDirectory.resolve("isolated/OrderValue.java");
        Files.createDirectories(source.getParent());
        Files.writeString(source,
                "package isolated; public record OrderValue(int amount) {" + " public enum State { READY, DONE }"
                + " public long now() { return System.currentTimeMillis(); }"
                + " public java.util.UUID random() { return java.util.UUID.randomUUID(); } }", StandardCharsets.UTF_8);
        int result = ToolProvider
            .getSystemJavaCompiler()
            .run(null, null, null, "--release", "17", "-d", temporaryDirectory.toString(), source.toString());
        assertThat(result).isZero();

        Thread thread = Thread.currentThread();
        ClassLoader original = thread.getContextClassLoader();
        try (URLClassLoader applicationLoader =
                new URLClassLoader(new URL[] {temporaryDirectory.toUri().toURL()}, getClass().getClassLoader())) {
            thread.setContextClassLoader(applicationLoader);

            assertThat(new DurableJavaExpressionValidator()
                .validate("order.amount() > 0", Map.of("order", typeName), DurableExpressionValidator.TargetType.BOOLEAN))
                .isEmpty();
            assertThat(new DurableJavaExpressionValidator()
                .validate("state == isolated.OrderValue.State.READY", Map.of("state", typeName + "$State"),
                        DurableExpressionValidator.TargetType.BOOLEAN))
                .isEmpty();
            assertThat(new DurableJavaExpressionValidator()
                .validate("order.now() > 0", Map.of("order", typeName), DurableExpressionValidator.TargetType.BOOLEAN))
                .isNotEmpty();
            assertThat(new DurableJavaExpressionValidator()
                .validate("order.random() != null", Map.of("order", typeName),
                        DurableExpressionValidator.TargetType.BOOLEAN))
                .isNotEmpty();
        } finally {
            thread.setContextClassLoader(original);
        }
    }
}
