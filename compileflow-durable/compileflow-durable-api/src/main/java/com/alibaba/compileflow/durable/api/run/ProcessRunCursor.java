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
package com.alibaba.compileflow.durable.api.run;

import com.alibaba.compileflow.durable.api.validation.DurableIdentifiers;

/**
 * Opaque continuation cursor for Run traversal in the embedded Java API.
 *
 * @param value opaque cursor value, a bounded identity of at most 1024 Unicode code points;
 *        decoding and query-filter validation occur when the cursor is used
 *
 * @author yusu
 */
public record ProcessRunCursor(String value) {
    public ProcessRunCursor {
        value = DurableIdentifiers.requireIdentity(value, "cursor", 1024);
    }
}
