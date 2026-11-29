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
package com.alibaba.compileflow.script.mvel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import com.alibaba.compileflow.engine.spi.script.ScriptException;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class MvelNumericLiteralTest {
    private final MvelScriptExecutor executor = new MvelScriptExecutor();

    @ParameterizedTest
    @ValueSource(strings = {"08", "09", "010", "0e1", "9223372036854775808", "-9223372036854775809", "1e+", "１"})
    void rejectsUnsupportedNumbersDuringBothPreparationEntrypoints(String source) {
        var spec = new ScriptProgramSpec("mvel", source, List.of(), null);

        assertThat(assertThrows(ScriptException.class, () -> executor.validate(spec)).kind())
            .isEqualTo(ScriptException.Kind.INVALID_SOURCE);
        assertThat(assertThrows(ScriptException.class, () -> executor.compile(spec)).kind())
            .isEqualTo(ScriptException.Kind.COMPILATION_FAILED);
    }

    @ParameterizedTest
    @MethodSource("supportedNumbers")
    void preparedNumbersKeepTheirValueAndRepresentationDuringEvaluation(String source, Number expected) {
        var spec = new ScriptProgramSpec("mvel", source, List.of(), expected.getClass().getName());
        executor.validate(spec);

        Object actual = executor.evaluate(executor.compile(spec), Map.of());
        assertThat(actual).isEqualTo(expected);
        if (expected instanceof Double floating) {
            assertThat(Double.doubleToRawLongBits((Double) actual)).isEqualTo(Double.doubleToRawLongBits(floating));
        }
    }

    private static Stream<Arguments> supportedNumbers() {
        return Stream.of(Arguments.of("0", 0), Arguments.of("9223372036854775807", Long.MAX_VALUE),
                Arguments.of("-9223372036854775808", Long.MIN_VALUE), Arguments.of("1e+3", 1000.0),
                Arguments.of("1e-3", 0.001), Arguments.of("0.0e1", 0.0), Arguments.of("-0.0", -0.0),
                Arguments.of("1e309", Double.POSITIVE_INFINITY));
    }
}
