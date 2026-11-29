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
package com.alibaba.compileflow.deploy.jdbc;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.spi.routing.AliasTargeting;
import java.sql.SQLException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.core.exc.StreamConstraintsException;

class JdbcDeployJsonTest {
    @Test
    void writerRejectsBindingsThatThePersistenceReaderCannotRead() {
        Map<String, String> binding =
                Map.of("callSiteId", "call", "code", "child", "namespace", "shop", "version", "v1");
        List<Map<String, String>> accepted = Collections.nCopies(19_999, binding);

        assertThat(JdbcDeployJson.readStringMapList(JdbcDeployJson.writeStringMapList(accepted))).isEqualTo(accepted);
        assertThatThrownBy(() -> JdbcDeployJson.writeStringMapList(Collections.nCopies(20_000, binding)))
            .isInstanceOf(StreamConstraintsException.class);
    }

    @Test
    void refusesCoercionAndNonObjectValuesAtBothPersistenceBoundaries() {
        for (String json :
                List.of("null", "[]", "\"text\"", "{\"x\":null}", "{\"x\":1}", "{\"x\":true}", "{\"x\":{}}",
                        "{\"x\":[]}")) {
            assertThatThrownBy(() -> JdbcDeployJson.readStringMap(json)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> JdbcDeployJson.readStringMapList("[" + json + "]"))
                .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> JdbcDeployJson.readStringMapList("null")).isInstanceOf(IllegalArgumentException.class);
        Map<String, String> invalid = new LinkedHashMap<>();
        invalid.put("x", null);
        assertThatThrownBy(() -> JdbcDeployJson.writeStringMap(invalid)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> JdbcDeployJson.writeStringMapList(List.of(invalid)))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void targetingReadsRequireAValidPolicyAndExactStringParameters() throws SQLException {
        assertThat(JdbcDeployJson.readTargeting(null, "{}")).isNull();
        assertThat(JdbcDeployJson.readTargeting("enterprise-cohort", "{}")).isEqualTo(
                new AliasTargeting("enterprise-cohort"));
        assertThat(JdbcDeployJson.readTargeting("enterprise-cohort", "{\"tenant\":\"shop\"}"))
            .isEqualTo(new AliasTargeting("enterprise-cohort", Map.of("tenant", "shop")));

        assertThatThrownBy(() -> JdbcDeployJson.readTargeting(null, "{\"tenant\":\"shop\"}"))
            .isInstanceOf(SQLException.class)
            .hasMessage("Stored Alias targeting configuration is invalid");
        assertThatThrownBy(() -> JdbcDeployJson.readTargeting("EnterpriseCohort", "{}")).isInstanceOf(
                SQLException.class);
        for (String invalid : List.of("", "null", "[]", "{\"tenant\":null}", "{\"tenant\":1}")) {
            assertThatThrownBy(() -> JdbcDeployJson.readTargeting("enterprise-cohort", invalid)).isInstanceOf(
                    SQLException.class);
        }
        assertThatThrownBy(() -> JdbcDeployJson.readTargeting(null, null)).isInstanceOf(SQLException.class);
    }

    @Test
    void metadataWritePreservesEscapesAndUnicodeWithoutChangingTheRepresentation() {
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put("x".repeat(512), (" \\ \" \n " + (char) 0x2028 + " " + (char) 0x2029 + " "));

        assertThat(JdbcDeployJson.readStringMap(JdbcDeployJson.writeStringMap(metadata))).isEqualTo(metadata);
        assertThatThrownBy(() -> JdbcDeployJson.writeStringMap(Map.of("x".repeat(513), "value")))
            .isInstanceOf(StreamConstraintsException.class);
    }
}
