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
package com.alibaba.compileflow.durable.runtime.kernel;

/**
 * An explicit fixed-contract validation failure, distinct from application callback failures.
 * Only failures identified while validating retained continuation state or committed results
 * justify parking a Run; application execution failures do not.
 *
 * @author yusu
 */
public final class InvalidDurableStateException extends IllegalArgumentException {
    private static final long serialVersionUID = 1L;

    public InvalidDurableStateException(String message) {
        super(message);
    }

    public InvalidDurableStateException(String message, Throwable cause) {
        super(message, cause);
    }
}
