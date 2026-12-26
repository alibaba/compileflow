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

import static org.assertj.core.api.Assertions.assertThat;
import java.util.Set;
import org.junit.jupiter.api.Test;

class JavaExpressionInspectorTest {
    @Test
    void recognizesOnlySingleReadsThroughJavaTrivia() {
        assertThat(JavaExpressionInspector.singleVariable("  ( /* comment */ (订单) ) // note")).isEqualTo("订单");
        assertThat(JavaExpressionInspector.singleVariable("\\u0028na\\u006de\\u0029")).isEqualTo("name");
        assertThat(JavaExpressionInspector.singleVariable("(𐐀value)")).isEqualTo("𐐀value");
        assertThat(JavaExpressionInspector.singleVariable(null)).isNull();
        for (String expression :
                Set.of("null", "false", "true", "()", "(a", "a)", "a/* */b", "a.b", "a()", "(String) \"\"", "\"value\"",
                        "'x'", "a ? b : c", "(java.util.List) a", "(a) + (b)")) {
            assertThat(JavaExpressionInspector.singleVariable(expression)).as(expression).isNull();
        }
    }

    @Test
    void extractsOnlyProcessStateReadsFromJavaCode() {
        assertThat(JavaExpressionInspector.referencedIdentifiers("""
                this.amount > order.amount
                    && status.equals("amount")
                    && helper(status)
                    // ignored
                    && note != null
                """,
                Set.of("amount", "order", "status", "helper", "note")))
            .containsExactly("amount", "order", "status", "note");
    }

    @Test
    void recognizesParenthesizedThisFieldsAndSupplementaryIdentifiers() {
        String supplementaryIdentifier = "𐐀value";

        assertThat(JavaExpressionInspector.referencedIdentifiers("(this).shared != null"
                + " && ((( /* receiver */ this ))).status != null" + " && this /* receiver */ . shared != null"
                + " && holder.shared != null" + " && holder /* receiver */ . status != null"
                + " && helper /* invocation */ (status)" + " && " + supplementaryIdentifier + " != null",
                Set.of("shared", "status", "holder", "helper", supplementaryIdentifier)))
            .containsExactly("shared", "status", "holder", supplementaryIdentifier);

        assertThat(JavaExpressionInspector.referencedIdentifiers("this // receiver\n . shared != null", Set.of("shared")))
            .containsExactly("shared");
    }

    @Test
    void recognizesIdentifierIgnorablesWithoutConfusingMembersOrLiterals() {
        Set<String> fields = Set.of("value", "holder", "other");
        for (int codePoint : new int[] {0x0000, 0x0008, 0x200C, 0x2060, 0xFEFF, 0xE0001}) {
            String ignored = new String(Character.toChars(codePoint));
            String value = "va" + ignored + "lue";
            String receiver = "th" + ignored + "is";
            assertThat(Character.isIdentifierIgnorable(codePoint)).isTrue();
            assertThat(JavaExpressionInspector.referencedIdentifiers(value + " != null", fields))
                .as("bare reference with U+%04X", codePoint)
                .containsExactly("value");
            assertThat(JavaExpressionInspector.referencedIdentifiers("((" + receiver + "))." + value
                    + " != null && holder." + value + " != null", fields))
                .as("field receivers with U+%04X", codePoint)
                .containsExactly("value", "holder");
            assertThat(JavaExpressionInspector.referencedIdentifiers("\"" + value + "\".equals(holder." + value
                    + ") /* " + receiver + " */", fields))
                .as("literal and member with U+%04X", codePoint)
                .containsExactly("holder");
            assertThat(JavaExpressionInspector.referencedIdentifiers("java.util.Objects.requireNonNull(" + receiver
                    + ").value", fields))
                .as("opaque receiver with U+%04X", codePoint)
                .containsExactlyInAnyOrderElementsOf(fields);
        }
    }

    @Test
    void retainsStateWhenTheProcessReceiverFlowsThroughAnotherExpression() {
        Set<String> fields = Set.of("input", "other");
        assertThat(JavaExpressionInspector.referencedIdentifiers("java.util.Objects.requireNonNull(this).input", fields))
            .containsExactlyInAnyOrderElementsOf(fields);
        assertThat(JavaExpressionInspector.referencedIdentifiers("(true ? this : this).input", fields))
            .containsExactlyInAnyOrderElementsOf(fields);
        assertThat(JavaExpressionInspector.referencedIdentifiers("this.getClass().getDeclaredFields()", fields))
            .containsExactlyInAnyOrderElementsOf(fields);
        assertThat(JavaExpressionInspector.referencedIdentifiers("\"this\".equals(holder.input) /* this */",
                Set.of("input", "other", "holder")))
            .containsExactly("holder");
    }

    @Test
    void acceptsComparisonsAndOperatorsWithoutMutation() {
        assertThat(JavaExpressionInspector.findDirectMutation(
                "amount >= 1 && amount <= 10 && status != null" + " && value == expected && flags.stream()"
                + ".anyMatch(flag -> flag == true)"))
            .isNull();
    }

    @Test
    void ignoresMutationSyntaxInsideLiteralsAndComments() {
        assertThat(JavaExpressionInspector.findDirectMutation(
                "\"value++\".equals(text) /* total = 1 */" + " && marker == '=' // count--\n" + " && active"))
            .isNull();
    }

    @Test
    void rejectsEveryDirectMutationFamilyAndUnicodeEscapes() {
        assertThat(JavaExpressionInspector.findDirectMutation("enabled = true")).isEqualTo("=");
        assertThat(JavaExpressionInspector.findDirectMutation("count++ > 0")).isEqualTo("++");
        assertThat(JavaExpressionInspector.findDirectMutation("--remaining > 0")).isEqualTo("--");
        assertThat(JavaExpressionInspector.findDirectMutation("(flags |= mask) != 0")).isEqualTo("|=");
        assertThat(JavaExpressionInspector.findDirectMutation("(bits >>>= 1) > 0")).isEqualTo(">>>=");
        assertThat(JavaExpressionInspector.findDirectMutation("enabled \\u003d true")).isEqualTo("=");
        assertThat(JavaExpressionInspector.findDirectMutation("count\\uu002b\\u002b > 0")).isEqualTo("++");
        assertThat(JavaExpressionInspector.findDirectMutation("// comment\\u000a count++")).isEqualTo("++");
        assertThat(JavaExpressionInspector.findDirectMutation("\\u0022value++\\u0022.equals(text)")).isNull();
        assertThat(JavaExpressionInspector.findDirectMutation("\"\\\\u003d\".equals(text)")).isNull();
        assertThat(JavaExpressionInspector.findDirectMutation("\"\\u005c\\u006e\".equals(text)")).isNull();
        assertThat(JavaExpressionInspector.findDirectMutation("enabled \\u00xx true")).isEqualTo("unicode escape");
    }
}
