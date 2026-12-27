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

import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import java.time.Duration;

/**
 * Engine settings shared by JMH forks that load executable definitions.
 */
final class BenchmarkEngineConfig {
    static final String LOAD_TIMEOUT = "compileflow.benchmarks.runtimeLoadTimeout";

    private BenchmarkEngineConfig() {
    }

    static ProcessEngineConfig.Builder builder() {
        ProcessEngineConfig.Builder builder = ProcessEngineConfig.builder();
        String timeout = System.getProperty(LOAD_TIMEOUT);
        if (timeout != null) {
            builder.runtimeLoadTimeout(Duration.parse(timeout));
        }
        return builder;
    }
}
