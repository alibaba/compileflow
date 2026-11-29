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
package com.alibaba.compileflow.engine.core.java;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

class JavaNamesTest {
    @Test
    void usesStableJava17KeywordRules() {
        assertThat(JavaNames.isIdentifier("customerId")).isTrue();
        assertThat(JavaNames.isIdentifier("record")).isFalse();
        assertThat(JavaNames.isIdentifier("sealed")).isFalse();
        assertThat(JavaNames.isIdentifier("permits")).isFalse();
        assertThat(JavaNames.isIdentifier("var")).isFalse();
        assertThat(JavaNames.isIdentifier("yield")).isFalse();
        assertThat(JavaNames.isKeyword("class")).isTrue();
        assertThat(JavaNames.isKeyword("record")).isTrue();
        assertThat(JavaNames.isKeyword("customerId")).isFalse();
    }

    @Test
    void rejectsInvisibleIgnorableCharactersInIdentifiersAndClassNames() {
        String visuallyAmbiguous = ("customer" + (char) 0x200c + "id");

        assertThat(Character.isJavaIdentifierPart(0x200C)).isTrue();
        assertThat(Character.isIdentifierIgnorable(0x200C)).isTrue();
        assertThat(JavaNames.isIdentifier(visuallyAmbiguous)).isFalse();
        assertThat(JavaNames.isClassName("example." + visuallyAmbiguous)).isFalse();
    }
}
