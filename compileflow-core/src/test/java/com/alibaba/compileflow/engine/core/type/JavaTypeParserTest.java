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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class JavaTypeParserTest {
    @Test
    void comparesBothWildcardBoundsWithoutGuessingRuntimeContents() {
        ClassLoader loader = getClass().getClassLoader();
        String integers = "java.util.List<? extends Integer>";
        assertThat(DataTypes.canMapDeclaredType("java.util.List<? extends java.util.ArrayList<String>>",
                "java.util.List<? extends java.util.List<Integer>>", loader))
            .isFalse();
        assertThat(DataTypes.canMapDeclaredType("java.util.List<? extends java.util.ArrayList<Integer>>",
                "java.util.List<? extends java.util.List<? extends java.lang.Number>>", loader))
            .isTrue();
        for (String other :
                List.of("java.util.Collection<? extends String>", "java.util.List<? super String>",
                        "java.util.ArrayList<? super java.lang.Number>",
                        "java.util.List<? extends java.lang.CharSequence>")) {
            assertThat(DataTypes.canMapDeclaredType(integers, other, loader)).as(other).isFalse();
            assertThat(DataTypes.canMapDeclaredType(other, integers, loader)).as(other).isFalse();
        }
        for (String other :
                List.of("java.util.List", "java.util.Collection<?>", "java.util.List<? super Integer>",
                        "java.util.List<? extends java.lang.Number>", "java.util.List<? extends java.io.Serializable>")) {
            assertThat(DataTypes.canMapDeclaredType(integers, other, loader)).as(other).isTrue();
            assertThat(DataTypes.canMapDeclaredType(other, integers, loader)).as(other).isTrue();
        }
        assertThat(DataTypes.canMapDeclaredType("java.util.List<? super String>", "java.util.List<? super Integer>",
                loader))
            .isTrue();
        assertThat(DataTypes.canMapDeclaredType("java.util.List<? extends java.lang.CharSequence>",
                "java.util.List<? extends java.io.Serializable>", loader))
            .isTrue();
    }

    private static void assertUnsupported(String type) {
        assertThatThrownBy(() -> DataTypes.getJavaClass(type)).isInstanceOf(
                DataTypeException.UnsupportedTypeException.class);
        assertThatThrownBy(() -> DataTypes.getJavaSourceTypeName(type))
            .isInstanceOf(DataTypeException.UnsupportedTypeException.class);
    }

    @Test
    void rendersResolvedNamesWithinNestedGenericWildcardAndArrayTypes() {
        String member = Member$Type.class.getName();
        String source = "java.util.Map$Entry<String, java.util.List<? extends " + member + "[]>>[][]";

        assertThat(DataTypes.getJavaSourceTypeName(source))
            .isEqualTo(
                    "java.util.Map.Entry<java.lang.String, java.util.List<? extends " + Member$Type.class
                        .getCanonicalName() + "[]>>[][]");
        assertThat(DataTypes.getJavaSourceTypeName("java.util.List<? super " + member + ">"))
            .isEqualTo("java.util.List<? super " + Member$Type.class.getCanonicalName() + ">");
        assertThat(DataTypes.getJavaSourceTypeName("java.util.List<int[]>")).isEqualTo("java.util.List<int[]>");
    }

    @Test
    void sourceNamesResolveAgainstTheExplicitClassLoader() {
        assertThatThrownBy(() -> DataTypes.getJavaSourceTypeName(Member$Type.class.getName(),
                ClassLoader.getPlatformClassLoader()))
            .isInstanceOf(DataTypeException.UnsupportedTypeException.class)
            .hasMessageContaining("not visible");
    }

    @Test
    void rejectsClassesWithoutASourceName() {
        class LocalType {
        }
        assertThatThrownBy(() -> DataTypes.getJavaSourceTypeName(LocalType.class))
            .isInstanceOf(DataTypeException.UnsupportedTypeException.class)
            .hasMessageContaining("no Java source name");
    }

    @Test
    void resolvesValidatedNestedGenericArrayTypes() {
        Class<?> resolved =
                DataTypes.getJavaClass("java.util.Map<java.lang.String, java.util.List<java.lang.Integer[]>> [] []");

        assertThat(resolved).isEqualTo(Map[][].class);
        assertThat(DataTypes.getTypeArguments(
                "java.util.Map<java.lang.String, java.util.List<java.lang.Integer[]>> [] []"))
            .containsExactly("java.lang.String", "java.util.List<java.lang.Integer[]>");
    }

    @Test
    void nestedWildcardArgumentsRemainValidAndComparable() {
        String source = "java.util.List<java.util.List<? extends java.lang.Number>>";
        String equivalent = "java.util.List < java.util.List <?extends java.lang.Number > >";
        String different = "java.util.List<java.util.List<? super java.lang.Integer>>";
        ClassLoader loader = getClass().getClassLoader();

        assertThat(DataTypes.getTypeArguments(source)).containsExactly("java.util.List<? extends java.lang.Number>");
        assertThat(DataTypes.getTypeArguments(equivalent)).isEqualTo(DataTypes.getTypeArguments(source));
        assertThat(DataTypes.getJavaClass(DataTypes.getTypeArguments(source).get(0))).isEqualTo(List.class);
        assertThat(DataTypes.canMapDeclaredType(source, equivalent, loader)).isTrue();
        assertThat(DataTypes.getTypeArguments(different)).containsExactly("java.util.List<? super java.lang.Integer>");
        assertThat(DataTypes.canMapDeclaredType(different, different, loader)).isTrue();
    }

    @Test
    void resolvesReferenceArraysAndCanonicalMemberClasses() {
        assertThat(DataTypes.getJavaClass("java.util.List<int[]>")).isEqualTo(List.class);
        assertThat(DataTypes.getJavaClass("java.util.List<? extends int[]>")).isEqualTo(List.class);
        assertThat(DataTypes.getJavaClass("java.util.Map.Entry<java.lang.String, java.lang.Integer>"))
            .isEqualTo(Map.Entry.class);
    }

    @Test
    void rejectsMalformedOrSemanticallyInvalidTypeDeclarations() {
        assertUnsupported("java.lang.String[] trailing");
        assertUnsupported("java.util.List<java.lang.String");
        assertUnsupported("java.util.List<int>");
        assertUnsupported("java.lang.String<java.lang.Integer>");
        assertUnsupported("java.util.Map<java.lang.String>");
        assertUnsupported("java.util.List<missing.Type>");
        assertUnsupported("int.value");
    }

    @Test
    void supportsTheGenericNestingBoundaryAndRejectsTheNextLevel() {
        String supported = "java.util.List<".repeat(64) + "java.lang.String" + ">".repeat(64);

        assertThat(DataTypes.getJavaClass(supported)).isEqualTo(List.class);
        assertThat(DataTypes.getJavaSourceTypeName(supported)).isEqualTo(supported);
        assertUnsupported("java.util.List<" + supported + ">");
    }

    @Test
    void wildcardBoundsAndUnboundedWildcardsShareTheGenericNestingBudget() {
        for (String prefix : List.of("java.util.List<? extends ", "java.util.List<? super ")) {
            String supported = prefix.repeat(64) + "java.lang.String" + ">".repeat(64);
            assertThat(DataTypes.getJavaClass(supported)).isEqualTo(List.class);
            assertThat(DataTypes.getJavaSourceTypeName(supported)).isEqualTo(supported);
            assertUnsupported(prefix + supported + ">");
        }

        String supported = "java.util.List<".repeat(64) + "?" + ">".repeat(64);
        assertThat(DataTypes.getJavaClass(supported)).isEqualTo(List.class);
        assertThat(DataTypes.getJavaSourceTypeName(supported)).isEqualTo(supported);
        assertUnsupported("java.util.List<" + supported + ">");
    }

    @Test
    void enforcesTheJvmArrayDimensionLimit() {
        String type = "java.lang.String" + "[]".repeat(256);

        assertUnsupported(type);
    }

    @Test
    void parsesIdentifiersByUnicodeCodePointAndRejectsInvisibleCharacters() {
        String supplementaryLetter = new String(Character.toChars(0x10400));
        String className = "example." + supplementaryLetter + "Type";

        assertThat(JavaTypeParser.parse(className).rawName()).isEqualTo(className);
        assertThat(JavaTypeParser.parse("example.module.with.Type").rawName()).isEqualTo("example.module.with.Type");
        assertUnsupported(("example.Customer" + (char) 0x200c + "Type"));
    }

    static class Member$Type {
    }
}
