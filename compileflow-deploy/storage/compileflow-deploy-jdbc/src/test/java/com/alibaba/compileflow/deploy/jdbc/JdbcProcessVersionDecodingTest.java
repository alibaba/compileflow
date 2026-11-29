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
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionRecord;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class JdbcProcessVersionDecodingTest {
    private static final ProcessDefinition.Inline DEFINITION = ProcessDefinition.inline(ProcessModelType.TBBPM, "order",
            "<bpm code=\"order\"><start id=\"start\"><transition to=\"end\"/></start><end id=\"end\"/></bpm>");

    @ParameterizedTest
    @MethodSource("invalidJsonFields")
    void rejectsMissingOrBlankRequiredJson(String callBindings, String metadata) {
        JdbcProcessVersionStore store = store(callBindings, metadata);

        assertThatThrownBy(() -> store.find("sales", "order", "v1"))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.STORAGE_ERROR));
    }

    private static Stream<Arguments> invalidJsonFields() {
        return Stream.of(Arguments.of(null, null), Arguments.of("", null), Arguments.of(" \t\n", null),
                Arguments.of("[]", ""), Arguments.of("[]", " \t\n"), Arguments.of("null", null),
                Arguments.of("[]", "null"), Arguments.of("[]", "{\"note\":1}"), Arguments.of("[]", "{\"note\":true}"),
                Arguments.of("[]", "{\"note\":null}"),
                Arguments.of("[{\"callSiteId\":\"call\",\"namespace\":\"sales\",\"code\":\"child\",\"version\":1}]",
                        null),
                Arguments.of("[{\"callSiteId\":\"call\",\"namespace\":\"sales\",\"code\":\"child\",\"version\":"
                        + "\"v1\",\"old\":\"x\"}]", null));
    }

    @ParameterizedTest
    @MethodSource("validJsonFields")
    void readsEmptyBindingsAndOptionalMetadata(String metadata, Map<String, String> expectedMetadata) {
        ProcessVersionRecord record = store("[]", metadata).find("sales", "order", "v1").orElseThrow();

        assertThat(record.getCallBindings()).isEmpty();
        assertThat(record.getMetadata()).isEqualTo(expectedMetadata);
    }

    private static Stream<Arguments> validJsonFields() {
        return Stream.of(Arguments.of(null, Map.of()), Arguments.of("{}", Map.of()),
                Arguments.of("{\"note\":\"release\"}", Map.of("note", "release")));
    }

    private static JdbcProcessVersionStore store(String callBindings, String metadata) {
        Map<String, String> row = new HashMap<>();
        row.put("namespace", "sales");
        row.put("code", "order");
        row.put("version", "v1");
        row.put("model_type", DEFINITION.modelType().name());
        row.put("content", DEFINITION.content());
        row.put("digest", ProcessArtifactDigest.compute(DEFINITION, Map.of()));
        row.put("call_bindings", callBindings);
        row.put("metadata", metadata);
        row.put("actor", "operator");
        AtomicBoolean unread = new AtomicBoolean(true);
        ResultSet result = proxy(ResultSet.class, (target, method, arguments) -> switch (method.getName()) {
            case "next" -> unread.getAndSet(false);
            case "getString" -> row.get((String) arguments[0]);
            case "getLong" -> 1L;
            case "close" -> null;
            default -> throw new AssertionError("Unexpected ResultSet operation: " + method.getName());
        });
        PreparedStatement statement = proxy(PreparedStatement.class, (target, method, arguments) -> switch (method.getName()) {
            case "executeQuery" -> result;
            case "setString", "close" -> null;
            default -> throw new AssertionError("Unexpected statement operation: " + method.getName());
        });
        Connection connection = proxy(Connection.class, (target, method, arguments) -> switch (method.getName()) {
            case "getAutoCommit" -> true;
            case "prepareStatement" -> statement;
            case "close" -> null;
            default -> throw new AssertionError("Unexpected connection operation: " + method.getName());
        });
        DataSource source = proxy(DataSource.class, (target, method, arguments) -> {
            if (method.getName().equals("getConnection")) {
                return connection;
            }
            throw new AssertionError("Unexpected DataSource operation: " + method.getName());
        });
        return new JdbcProcessVersionStore(source, JdbcDeployStore.Dialect.POSTGRESQL);
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
