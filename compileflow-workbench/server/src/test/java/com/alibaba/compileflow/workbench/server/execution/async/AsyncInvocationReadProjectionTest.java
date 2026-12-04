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
package com.alibaba.compileflow.workbench.server.execution.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import com.alibaba.compileflow.workbench.server.execution.ExecutionRoutingResponse;
import com.alibaba.compileflow.workbench.server.execution.ProcessExecutionResponse;
import com.alibaba.compileflow.workbench.server.execution.published.PublishedProcessExecutionService;
import com.alibaba.compileflow.deploy.api.runtime.ProcessVersionRuntime;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(properties = {"compileflow.workbench.server.async-invocation.dispatch-interval=1h",
        "compileflow.workbench.server.async-invocation.lease-duration=2h",
        "compileflow.workbench.server.async-invocation.lease-recovery-interval=1h"})
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD)
class AsyncInvocationReadProjectionTest {
    private static final String CODE = "payload.projection";
    private static final String LARGE_VALUE = "中".repeat(30_000);
    @Autowired
    private AsyncInvocationRepository repository;
    @Autowired
    private AsyncInvocationAttemptRepository attempts;
    @Autowired
    private AsyncInvocationStore store;
    @Autowired
    private AsyncInvocationService service;
    @Autowired
    private AsyncInvocationWorker managedWorker;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper mapper;

    @DynamicPropertySource
    static void registerSqlInspector(DynamicPropertyRegistry registry) {
        registry.add("spring.jpa.properties.hibernate.session_factory.statement_inspector", SqlCapture.class::getName);
    }

    @BeforeEach
    void prepare() {
        managedWorker.stop();
        attempts.deleteAllInBatch();
        repository.deleteAllInBatch();
    }

    @AfterEach
    void clean() {
        SqlCapture.stop();
        attempts.deleteAllInBatch();
        repository.deleteAllInBatch();
    }

    @Test
    void readyDispatchReadsOnlyInvocationIdentities() {
        store.insert(invocation("projection-dispatch", false));
        AsyncInvocationWorker worker = isolatedWorker();
        try {
            SqlCapture.start();
            worker.dispatchQueuedInvocations();
            List<String> queries = SqlCapture.stop();

            assertPayloadBlindSelects(queries);
            assertThat(repository.findById("projection-dispatch").orElseThrow().getStatus()).isEqualTo("queued");
        } finally {
            worker.stop();
        }
    }

    @Test
    void expiredRecoveryReadsOnlyAuthorityFields() {
        store.insert(invocation("projection-recovery", false));
        store.claim("projection-recovery", "old-worker", 60_000L).orElseThrow();
        jdbc.update("update cf_async_invocation set lease_until = ? where invocation_id = ?",
                store.currentTimeMillis() - 1L, "projection-recovery");
        AsyncInvocationWorker worker = isolatedWorker();
        try {
            SqlCapture.start();
            worker.recoverExpiredRunningInvocations();
            List<String> queries = SqlCapture.stop();

            assertPayloadBlindSelects(queries);
            AsyncInvocationEntity recovered = repository.findById("projection-recovery").orElseThrow();
            assertThat(recovered.getStatus()).isEqualTo("queued");
            assertThat(recovered.getTotalAttempts()).isOne();
            assertThat(recovered.getLeaseToken()).isNull();
            assertThat(attempts.findByInvocationIdAndSequenceGreaterThanOrderBySequenceAsc("projection-recovery", 0L,
                    org.springframework.data.domain.PageRequest.of(0, 10)))
                .singleElement()
                .satisfies(attempt -> {
                    assertThat(attempt.getOutcome()).isEqualTo("lease_expired");
                    assertThat(attempt.getDisposition()).isEqualTo("retry_scheduled");
                });
        } finally {
            worker.stop();
        }
    }

    @Test
    void healthReadsOnlyAggregates() {
        store.insert(invocation("projection-health", false));

        SqlCapture.start();
        AsyncInvocationHealthResponse health = service.health();
        List<String> queries = SqlCapture.stop();

        assertPayloadBlindSelects(queries);
        assertThat(health.readyQueuedCount()).isOne();
        assertThat(health.queuedCount()).isOne();
        assertThat(health.oldestReadyAgeMs()).isPositive();
    }

    @ParameterizedTest
    @CsvSource(
            value = {"NULL,NULL", "succeeded,NULL", "NULL,payload.projection", "succeeded,payload.projection"},
            nullValues = "NULL")
    void listOmitsBusinessPayloadWhileDetailStillReturnsIt(String status, String processCode) {
        store.insert(invocation("projection-list", true));

        SqlCapture.start();
        var page = service.list(status, processCode, 1, 20);
        List<String> queries = SqlCapture.stop();
        var row = mapper.valueToTree(page).at("/data/0");
        var detail = service.get("projection-list").orElseThrow();

        assertPayloadBlindSelects(queries);
        assertThat(page.total()).isOne();
        assertThat(page.data())
            .singleElement()
            .satisfies(item -> assertThat(item.invocationId()).isEqualTo("projection-list"));
        assertThat(row.has("response")).isFalse();
        assertThat(detail.response().result().get("value")).isEqualTo(LARGE_VALUE);
    }

    private AsyncInvocationWorker isolatedWorker() {
        return new AsyncInvocationWorker(repository, store, mock(PublishedProcessExecutionService.class),
                mock(ProcessVersionRuntime.class),
                ignored -> {
                    throw new RejectedExecutionException("Do not run business actions in query projection tests");
                }, 1, Duration.ofSeconds(30));
    }

    private static AsyncInvocationEntity invocation(String id, boolean succeeded) {
        AsyncInvocationEntity row = new AsyncInvocationEntity();
        row.setInvocationId(id);
        row.setProcessCode(CODE);
        row.setRequestFingerprint("a".repeat(64));
        row.setStatus(succeeded ? "succeeded" : "queued");
        row.setAttempts(succeeded ? 1 : 0);
        row.setTotalAttempts(succeeded ? 1L : 0L);
        row.setRedriveCount(0);
        row.setMaxAttempts(2);
        row.setRetryDelayMs(0L);
        row.setAvailableAt(1L);
        row.setCreatedAt(1L);
        row.setUpdatedAt(1L);
        AsyncInvocationPayloadCodec codec = new AsyncInvocationPayloadCodec();
        row.setParamsJson(codec.write(Map.of("input", LARGE_VALUE)));
        row.setRoutingJson("{\"namespace\":\"default\",\"version\":\"v1\",\"effectiveVersion\":\"v1\"}");
        if (succeeded) {
            row.setStartedAt(1L);
            row.setCompletedAt(1L);
            row.setTraceId("trace-projection");
            row.setDurationMs(0L);
            row.setResultJson(codec.write(
                    new ProcessExecutionResponse(true, "Completed", "trace-projection", id, CODE, 0L,
                            new ExecutionRoutingResponse("default", "v1", null, "v1", null, null, null), null,
                            Map.of("value", LARGE_VALUE), null, null)));
        }
        return row;
    }

    private static void assertPayloadBlindSelects(List<String> queries) {
        List<String> selects = queries
            .stream()
            .map(sql -> sql.toLowerCase(Locale.ROOT))
            .filter(sql -> sql.startsWith("select ") && sql.contains("cf_async_invocation"))
            .toList();
        assertThat(selects).isNotEmpty();
        assertThat(selects).allSatisfy(sql -> assertThat(sql).doesNotContain("params_json", "result_json"));
    }

    /**
     * Captures actual Hibernate statements on the calling thread, before the driver executes them.
     */
    public static final class SqlCapture implements StatementInspector {
        private static final long serialVersionUID = 1L;
        private static final ThreadLocal<List<String>> QUERIES = new ThreadLocal<>();

        static void start() {
            QUERIES.set(new ArrayList<>());
        }

        static List<String> stop() {
            List<String> queries = QUERIES.get();
            QUERIES.remove();
            return queries == null ? List.of() : List.copyOf(queries);
        }

        @Override
        public String inspect(String sql) {
            List<String> queries = QUERIES.get();
            if (queries != null) {
                queries.add(sql);
            }
            return sql;
        }
    }
}
