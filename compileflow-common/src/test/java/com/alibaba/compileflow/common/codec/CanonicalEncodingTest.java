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
package com.alibaba.compileflow.common.codec;

import static org.assertj.core.api.Assertions.assertThat;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

class CanonicalEncodingTest {
    @Test
    void textFieldsPreserveNullEmptyAndUtf16CodeUnitLengths() {
        StringBuilder encoded = new StringBuilder();
        CanonicalEncoding.append(encoded, "值", "😀");
        CanonicalEncoding.append(encoded, "empty", "");
        CanonicalEncoding.append(encoded, "missing", null);
        CanonicalEncoding.append(encoded, "a:b", "x=\ny");
        assertThat(encoded.toString()).isEqualTo("1:值=2:😀\n5:empty=0:\n7:missing=-1:\n3:a:b=4:x=\ny\n");
    }

    @Test
    void binaryFieldsPreserveEmptyFieldsAndUtf8ByteLengths() {
        MessageDigest digest = Sha256.newDigest();
        CanonicalEncoding.updateLengthPrefixedBytes(digest, "abc".getBytes(StandardCharsets.UTF_8));
        CanonicalEncoding.updateLengthPrefixedBytes(digest, new byte[0]);
        CanonicalEncoding.updateLengthPrefixedBytes(digest, "中😀".getBytes(StandardCharsets.UTF_8));
        assertThat(HexFormat.of().formatHex(digest.digest()))
            .isEqualTo("6252c8881d082dac3f290fabf97a4b4b425d5374caa4de24b00d740c501fd018");
    }

    @Test
    void binaryLengthPreservesBigEndianByteOrderBeyondOneByte() {
        MessageDigest digest = Sha256.newDigest();
        CanonicalEncoding.updateLengthPrefixedBytes(digest, new byte[257]);
        assertThat(HexFormat.of().formatHex(digest.digest()))
            .isEqualTo("9397abd775dd597610e74bf7ff1ea28de6cbd1e40f829c10de7ababb09f6c1e9");
    }
}
