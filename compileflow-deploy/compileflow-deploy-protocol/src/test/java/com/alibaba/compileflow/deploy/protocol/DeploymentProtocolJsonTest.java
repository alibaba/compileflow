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
package com.alibaba.compileflow.deploy.protocol;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.assertThat;
import java.lang.reflect.Modifier;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.core.exc.StreamConstraintsException;

class DeploymentProtocolJsonTest {
    @Test
    void keepsConstructionClosed() {
        assertThat(DeploymentProtocolJson.class.getDeclaredConstructors())
            .allSatisfy(constructor -> assertThat(Modifier.isPrivate(constructor.getModifiers())).isTrue());
    }

    @Test
    void writeChecksTheFinalDocumentAgainstTheReadersTokenBudget() {
        // Object, property, array boundaries, and 199,995 scalar values total 200,000 tokens.
        Map<String, Object> atLimit = Map.of("values", Collections.nCopies(199_995, 0));
        String json = DeploymentProtocolJson.write(atLimit);
        assertThat(DeploymentProtocolJson.readObject(json)).isEqualTo(atLimit);

        assertThatThrownBy(() -> DeploymentProtocolJson.write(Map.of("values", Collections.nCopies(199_996, 0))))
            .isInstanceOf(StreamConstraintsException.class);
    }

    @Test
    void writePreservesScalarValuesAndChecksNamesNumbersAndNesting() {
        assertThat(DeploymentProtocolJson.write(null)).isEqualTo("null");
        assertThat(DeploymentProtocolJson.write("text")).isEqualTo("\"text\"");
        assertThat(DeploymentProtocolJson.write(new BigDecimal("1.00"))).isEqualTo("1.00");
        Map<String, Object> text =
                Map.of("x".repeat(512), (" \\ \" \n " + (char) 0x2028 + " " + (char) 0x2029 + " ").repeat(1_024));
        assertThat(DeploymentProtocolJson.readObject(DeploymentProtocolJson.write(text))).isEqualTo(text);

        assertThatThrownBy(() -> DeploymentProtocolJson.write(Map.of("x".repeat(513), true)))
            .isInstanceOf(StreamConstraintsException.class);
        assertThatThrownBy(() -> DeploymentProtocolJson.write(new BigInteger("1".repeat(1_001))))
            .isInstanceOf(StreamConstraintsException.class);
        Object nested = 0;
        for (int depth = 0; depth < 65; depth++) {
            nested = List.of(nested);
        }
        Object excessiveNesting = nested;
        assertThatThrownBy(() -> DeploymentProtocolJson.write(excessiveNesting)).isInstanceOf(
                StreamConstraintsException.class);
    }

    @Test
    void rejectsPayloadsThatExceedStructuralResourceLimits() {
        String excessiveNesting = "{\"value\":" + "[".repeat(65) + "0" + "]".repeat(65) + "}";
        String excessiveName = "{\"" + "x".repeat(513) + "\":true}";
        String excessiveNumber = "{\"value\":" + "1".repeat(1_001) + "}";

        assertThatThrownBy(() -> DeploymentProtocolJson.readObject(excessiveNesting))
            .isInstanceOf(StreamConstraintsException.class);
        assertThatThrownBy(() -> DeploymentProtocolJson.readObject(excessiveName))
            .isInstanceOf(StreamConstraintsException.class);
        assertThatThrownBy(() -> DeploymentProtocolJson.readObject(excessiveNumber))
            .isInstanceOf(StreamConstraintsException.class);
    }
}
