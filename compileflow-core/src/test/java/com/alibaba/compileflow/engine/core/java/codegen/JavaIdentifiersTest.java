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
package com.alibaba.compileflow.engine.core.java.codegen;

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.engine.core.java.JavaNames;
import java.util.Arrays;
import javax.lang.model.SourceVersion;
import org.junit.jupiter.api.Test;

class JavaIdentifiersTest {
    @Test
    void generatedIdentifiersRemainLegalForBlankAndPunctuationOnlyNames() {
        for (String raw : Arrays.asList(null, "", " ", "\t", "_", "__", "...", "123")) {
            String identifier = JavaIdentifiers.toJavaIdentifier(raw);
            assertThat(SourceVersion.isIdentifier(identifier)).as("identifier for %s", raw).isTrue();
            assertThat(SourceVersion.isKeyword(identifier, SourceVersion.RELEASE_17)).as("keyword for %s", raw).isFalse();
        }
        assertThat(JavaIdentifiers.toJavaIdentifier(" ")).isEqualTo("__");
    }

    @Test
    void packageNormalizationRetainsItsEmptySegmentFallback() {
        assertThat(JavaIdentifiers.toPackageName("orders..create")).isEqualTo("orders.x.create");
        assertThat(JavaIdentifiers.toPackageName("orders. .create")).isEqualTo("orders.x.create");
        assertThat(JavaIdentifiers.toPackageName("orders.!!!.create")).isEqualTo("orders.__.create");
    }

    @Test
    void sanitizesRestrictedJavaIdentifiers() {
        assertThat(JavaIdentifiers.toJavaIdentifier("record")).isEqualTo("_record");
    }

    @Test
    void sanitizesInvisibleIgnorableCharactersInGeneratedIdentifiers() {
        String visuallyAmbiguous = ("customer" + (char) 0x200c + "id");

        assertThat(JavaIdentifiers.toJavaIdentifier(visuallyAmbiguous)).isEqualTo("customer_id");
    }

    @Test
    void stableMethodSuffixPreservesIdentifiersThatReadableNormalizationCollapses() {
        assertThat(JavaIdentifiers.toMethodSuffix("a-b")).isEqualTo(JavaIdentifiers.toMethodSuffix("a_b"));

        String hyphenated = JavaIdentifiers.toStableMethodSuffix("a-b");
        String underscored = JavaIdentifiers.toStableMethodSuffix("a_b");

        assertThat(hyphenated)
            .startsWith("N")
            .hasSize(65)
            .isEqualTo(JavaIdentifiers.toStableMethodSuffix("a-b"))
            .isNotEqualTo(underscored);
        assertThat(JavaNames.isIdentifier(hyphenated)).isTrue();
        assertThat(JavaNames.isIdentifier(underscored)).isTrue();
    }
}
