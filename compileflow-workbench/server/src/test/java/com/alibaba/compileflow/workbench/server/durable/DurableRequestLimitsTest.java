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
package com.alibaba.compileflow.workbench.server.durable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.workbench.server.api.ApiProblemException;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties;
import org.junit.jupiter.api.Test;

class DurableRequestLimitsTest {
    @Test
    void admissionSaturationDoesNotBlockQueriesAndFailureReleasesCapacity() {
        var policy = new WorkbenchExecutionProperties(WorkbenchExecutionProperties.Target.DURABLE,
                WorkbenchExecutionProperties.Environment.PRODUCTION, true, false, false, 1, 1, 1, 1);
        var limits = new DurableRequestLimits(policy);
        limits.admit(() -> {
            assertThatThrownBy(() -> limits.admit(() -> "second")).isInstanceOf(ApiProblemException.class);
            assertThat(limits.query(() -> "read")).isEqualTo("read");
            return null;
        });
        assertThatThrownBy(() -> limits.admit(() -> {
            throw new IllegalStateException("failure");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(limits.admit(() -> "next")).isEqualTo("next");
    }
}
