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
package com.alibaba.compileflow.common.text;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class UnicodeTextTest {
    @Test
    void validatesAndStripsUnicodeText() {
        assertThat(UnicodeText.requireUnicode("😀", "text")).isEqualTo("😀");
        assertThat(UnicodeText.strip(("" + (char) 0x00a0 + " value " + (char) 0x3000))).isEqualTo("value");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> UnicodeText.requireNonBlank(("" + (char) 0x00a0 + (char) 0x3000), "text"))
            .withMessage("text must not be blank");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> UnicodeText.requireUnicode("\uD800", "text"))
            .withMessage("text must be valid Unicode");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> UnicodeText.requireUnicode("a\u0000b", "text"))
            .withMessage("text must not contain null");
    }

    @Test
    void recognizesUnicodeNextLineAsWhitespace() {
        String nextLine = Character.toString(0x0085);
        assertThat(UnicodeText.strip(nextLine + "value" + nextLine)).isEqualTo("value");
        assertThat(UnicodeText.strip(nextLine)).isEmpty();
        assertThatIllegalArgumentException()
            .isThrownBy(() -> UnicodeText.requireNonBlank(nextLine, "text"))
            .withMessage("text must not be blank");
        assertThat(UnicodeText.requireNonBlank("a" + nextLine + "b", "text")).isEqualTo("a" + nextLine + "b");
    }

    @Test
    void encodesAndDecodesUtf8Strictly() {
        String unicode = "流程";
        assertThat(UnicodeText.decodeUtf8(UnicodeText.encodeUtf8(unicode, "text"), "text")).isEqualTo(unicode);
        assertThatIllegalArgumentException()
            .isThrownBy(() -> UnicodeText.encodeUtf8("\uD800", "text"))
            .withMessage("text must be valid Unicode");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> UnicodeText.decodeUtf8(new byte[] {(byte) 0xc3, 0x28}, "text"))
            .withMessage("text must be valid UTF-8");
        assertThat(UnicodeText.decodeUtf8("\u0000".getBytes(StandardCharsets.UTF_8), "text")).isEqualTo("\u0000");
    }

    @Test
    void truncatesAtCodePointBoundaries() {
        String value = "a😀b";

        assertThat(UnicodeText.truncateCodePoints(value, 2)).isEqualTo("a😀");
        assertThat(UnicodeText.truncateCodePoints(value, 0)).isEmpty();
        assertThat(UnicodeText.truncateCodePoints(value, 3)).isSameAs(value);
        assertThatIllegalArgumentException()
            .isThrownBy(() -> UnicodeText.truncateCodePoints(value, -1))
            .withMessage("maximumCodePoints must not be negative");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> UnicodeText.truncateCodePoints("\uD800", 1))
            .withMessage("value must be valid Unicode");
    }
}
