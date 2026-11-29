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
package com.alibaba.compileflow.durable.runtime.codec;

/**
 * A resource limit exceeded while encoding a new Durable value.
 * Application callback failures and invalid retained bytes have separate semantics.
 *
 * @author yusu
 */
public final class DurableEncodingLimitException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;
    public static final String FAILURE_CODE = "ENCODING_LIMIT_EXCEEDED";
    public static final String FAILURE_MESSAGE = "Durable value exceeds the supported encoding limits";

    DurableEncodingLimitException(String message) {
        super(message);
    }

    DurableEncodingLimitException(String message, Throwable cause) {
        super(message, cause);
    }
}
