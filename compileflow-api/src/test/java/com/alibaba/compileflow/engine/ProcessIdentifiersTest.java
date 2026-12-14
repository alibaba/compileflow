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
package com.alibaba.compileflow.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;

class ProcessIdentifiersTest {
    @Test
    void identifierAlphabetsMatchAtEveryAsciiPosition() {
        for (char character = 0; character < 128; character++) {
            for (String value : new String[] {character + "a", "a" + character, "a" + character + "a"}) {
                assertIdentity(ProcessIdentifiers::requireCode, value, "[A-Za-z0-9][A-Za-z0-9._-]*");
                assertIdentity(ProcessIdentifiers::requireInvocationId, value, "[A-Za-z0-9][A-Za-z0-9._:@-]*");
            }
            assertIdentity(value -> ProcessIdentifiers.requireSha256(value, "digest"), "a".repeat(63) + character,
                    "[0-9a-f]{64}");
        }
    }

    @Test
    void restrictedAlphabetsDoNotAcceptUnicodeLettersOrDigits() {
        assertIdentity(ProcessIdentifiers::requireCode, "É", "[A-Za-z0-9][A-Za-z0-9._-]*");
        assertIdentity(ProcessIdentifiers::requireInvocationId, "a９", "[A-Za-z0-9][A-Za-z0-9._:@-]*");
        assertIdentity(value -> ProcessIdentifiers.requireSha256(value, "digest"), "０" + "a".repeat(63), "[0-9a-f]{64}");
        assertThatThrownBy(() -> ProcessIdentifiers.requireSha256("a".repeat(63), "hash"))
            .hasMessage("hash must be a lowercase SHA-256 digest");
    }

    @Test
    void exactIdentitiesCountCodePointsAndPreserveInternalSpaces() {
        String value = "名😀 " + (char) 0x00a0 + "e" + (char) 0x0301;
        assertThat(ProcessIdentifiers.requireExactIdentity(value, "node", 6)).isSameAs(value);
        assertThatThrownBy(() -> ProcessIdentifiers.requireExactIdentity(value, "node", 5))
            .hasMessage("node must not exceed 5 characters");
    }

    @Test
    void validationKeepsTheMostSpecificFailureEvenForOverlongValues() {
        assertThatThrownBy(() -> ProcessIdentifiers.requireCode(" " + (char) 0xd800)).hasMessage(
                "code must be valid Unicode");
        assertThatThrownBy(() -> ProcessIdentifiers.requireCode("\t" + (char) 0x0085 + (char) 0x00a0 + " "))
            .hasMessage("code must not be blank");
        assertThatThrownBy(() -> ProcessIdentifiers.requireCode("a\n"))
            .hasMessage("code must not contain surrounding whitespace");
        String overlong = "!".repeat(129);
        assertThatThrownBy(() -> ProcessIdentifiers.requireCode(overlong + Character.toString(0xe0001)))
            .hasMessage("code must not contain control characters or Unicode format characters");
        assertThatThrownBy(() -> ProcessIdentifiers.requireCode(overlong)).hasMessage(
                "code must not exceed 128 characters");
    }

    private static void assertIdentity(UnaryOperator<String> validator, String value, String pattern) {
        if (value.matches(pattern)) {
            assertThat(validator.apply(value)).isSameAs(value);
        } else {
            assertThatThrownBy(() -> validator.apply(value)).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
