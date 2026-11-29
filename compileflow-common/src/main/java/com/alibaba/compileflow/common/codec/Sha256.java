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

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * SHA-256 calculations over exact bytes.
 *
 * <p>Callers own character encoding, field framing and identity domains.
 *
 * @author yusu
 */
public final class Sha256 {
    private Sha256() {
    }

    /**
     * Creates an independent digest for one streaming calculation.
     *
     * @return a new SHA-256 digest owned by the caller
     */
    public static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 is required by every Java runtime", unavailable);
        }
    }

    /**
     * Calculates the lowercase hexadecimal SHA-256 digest of the exact bytes.
     *
     * @param source bytes to digest
     * @return lowercase hexadecimal digest
     */
    public static String hexDigest(byte[] source) {
        return HexFormat.of().formatHex(newDigest().digest(Objects.requireNonNull(source, "source")));
    }
}
