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
package com.alibaba.compileflow.benchmarks;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import java.time.Duration;
import java.time.format.DateTimeParseException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;
import org.junit.jupiter.api.parallel.Resources;

@ResourceLock(Resources.SYSTEM_PROPERTIES)
class BenchmarkEngineConfigTest {
    @Test
    void loadTimeoutRequiresAnExplicitValidOverrideAndPreservesTheRuntimeMode() {
        String property = BenchmarkEngineConfig.LOAD_TIMEOUT;
        String previous = System.clearProperty(property);
        try {
            Duration defaultTimeout = ProcessEngineConfig.builder().build().getRuntimeLoadTimeout();
            assertThat(BenchmarkEngineConfig.builder().build().getRuntimeLoadTimeout()).isEqualTo(defaultTimeout);

            System.setProperty(property, "PT2M");
            ProcessEngineConfig config =
                    BenchmarkEngineConfig.builder().runtimeMode(ProcessRuntimeMode.INTERPRETED).build();
            assertThat(config.getRuntimeLoadTimeout()).isEqualTo(Duration.ofMinutes(2));
            assertThat(config.getRuntimeMode()).isEqualTo(ProcessRuntimeMode.INTERPRETED);
            assertThat(ProcessEngineConfig.builder().build().getRuntimeLoadTimeout()).isEqualTo(defaultTimeout);

            System.setProperty(property, "PT0S");
            assertThatThrownBy(() -> BenchmarkEngineConfig.builder().build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("runtimeLoadTimeout");
            System.setProperty(property, "invalid");
            assertThatThrownBy(BenchmarkEngineConfig::builder).isInstanceOf(DateTimeParseException.class);
        } finally {
            if (previous == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, previous);
            }
        }
    }
}
