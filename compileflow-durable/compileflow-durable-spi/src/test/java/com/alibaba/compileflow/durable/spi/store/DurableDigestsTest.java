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
package com.alibaba.compileflow.durable.spi.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import org.junit.jupiter.api.Test;

class DurableDigestsTest {
    @Test
    void hashesRawProtocolTextAndBytes() {
        assertThat(DurableDigests.sha256("CompileFlow/α😀"))
            .isEqualTo("fb26422a99669c7911b3d1ff71163b7824a079ee68781a631fe52c1092a9673d");
        assertThat(DurableDigests.sha256("CompileFlow/α😀".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
            .isEqualTo("fb26422a99669c7911b3d1ff71163b7824a079ee68781a631fe52c1092a9673d");
    }

    @Test
    void keepsLengthPrefixedIdentityDigestV1Stable() {
        // Independent SHA-256 vector covers UTF-8 byte lengths, empty fields and literal delimiters.
        assertThat(DurableDigests.sha256Fields("协议/α", "", "a:b;c", "雪", "😀"))
            .isEqualTo("f103c33cddd65e768e31b40f38dc0fe89876b91ab0b0cd7bdc2a5da3e2ba67d0");
        // Field count is itself length-prefixed: no fields differs from one empty field.
        assertThat(DurableDigests.sha256Fields("domain"))
            .isEqualTo("069a7e8f60191b286aeeb834a5be2af98be24fd9574c92d7d35c25e7836fd2b3");
        assertThat(DurableDigests.sha256Fields("domain", ""))
            .isEqualTo("55c08458b4c7610a8b247bf1525730d72a2cdb50af7e366d2f2385727a48e46d");
    }

    @Test
    void rejectsMalformedUnicodeText() {
        assertThatIllegalArgumentException()
            .isThrownBy(() -> DurableDigests.sha256("\uD800"))
            .withMessage("Digest text must be valid Unicode");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> DurableDigests.sha256Fields("\uD800", "value"))
            .withMessage("Digest text must be valid Unicode");
        assertThatIllegalArgumentException()
            .isThrownBy(() -> DurableDigests.sha256Fields("domain", "\uDC00"))
            .withMessage("Digest text must be valid Unicode");
    }
}
