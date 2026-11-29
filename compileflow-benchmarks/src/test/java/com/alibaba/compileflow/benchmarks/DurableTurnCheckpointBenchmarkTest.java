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
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Proves the timed path advances original state rather than measuring a rejected or empty claim.
 */
class DurableTurnCheckpointBenchmarkTest {
    @ParameterizedTest(name = "{0}, frontiers={1}, chars={2}, emissions={3}")
    @MethodSource("checkpoints")
    void bothBackendsCommitTheExpectedCheckpoint(ProcessRuntimeMode mode, int width, int chars, boolean emissions)
            throws Exception {
        DurableTurnCheckpointBenchmark benchmark = new DurableTurnCheckpointBenchmark();
        benchmark.runtimeMode = mode;
        benchmark.frontiers = width;
        benchmark.stateChars = chars;
        benchmark.emissions = emissions;
        try {
            benchmark.setup();
            benchmark.verifyCheckpoint(benchmark.checkpointTurn());
            benchmark.verifyCheckpoint(benchmark.checkpointTurn());
            assertThat(benchmark.inputContinuationBytes()).isGreaterThan(chars);
            assertThat(benchmark.outputContinuationBytes()).isGreaterThan(chars);
            System.out.printf("CF_CHECKPOINT_FIXTURE mode=%s frontiers=%d stateChars=%d emissions=%s inputBytes=%d "
                    + "outputBytes=%d%n", mode, width, chars, emissions, benchmark.inputContinuationBytes(),
                    benchmark.outputContinuationBytes());
        } finally {
            benchmark.tearDown();
        }
    }

    private static Stream<Arguments> checkpoints() {
        return Stream
            .of(ProcessRuntimeMode.COMPILED, ProcessRuntimeMode.INTERPRETED)
            .flatMap(mode -> Stream
                .of(1, 32)
                .flatMap(width -> Stream
                    .of(1024, 65536)
                    .flatMap(chars -> Stream
                        .of(false, true)
                        .map(emissions -> Arguments.of(mode, width, chars, emissions)))));
    }
}
