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
package com.alibaba.compileflow.engine.core.semantic.rules;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.api.Test;

class ProcessNamesTest {
    @Test
    void recognizesGeneratedAndMetadataNamespacesAsEngineOwned() {
        assertThat(ProcessNames.isReserved("_cf$nodeId")).isTrue();
        assertThat(ProcessNames.isReserved("__cf_metadata")).isTrue();
        assertThat(ProcessNames.isReserved("customerId")).isFalse();
    }
}
