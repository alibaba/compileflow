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
package com.alibaba.compileflow.workbench.server.process;

import java.util.UUID;

/**
 * Opaque identity of one persisted draft snapshot; never an ordering counter.
 */
final class ProcessDraftRevision {
    private ProcessDraftRevision() {
    }

    static String next() {
        return UUID.randomUUID().toString();
    }

    static String require(String value) {
        try {
            if (value != null && UUID.fromString(value).toString().equals(value)) {
                return value;
            }
        } catch (IllegalArgumentException ignored) {
            // Map every malformed token to the same bounded request error.
        }
        throw new IllegalArgumentException("expectedRevision must be a canonical UUID snapshot token");
    }
}
