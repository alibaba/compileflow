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
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.wait.WaitToken;
import com.alibaba.compileflow.durable.postgres.PostgresDurableStore;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.durable.runtime.codec.DurableKernelJsonCodec;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.postgresql.ds.PGSimpleDataSource;

/**
 * Backend-only local acceptance fixture. A protected read-only lookup obtains
 * the real committed Wait payload; only the native SDK changes runtime state.
 * The capability never enters a browser, a file, or diagnostic output.
 */
public final class CompleteWaitEvidence {
    public static void main(String[] args) {
        try {
            if (args.length != 1) throw new IllegalArgumentException("Expected Run ID");
            complete(new ProcessRunId(args[0]));
        } catch (Exception | LinkageError failure) {
            System.err.println("Wait SDK acceptance failed: " + failure.getClass().getSimpleName());
            System.exit(1);
        }
    }

    private static void complete(ProcessRunId runId) throws Exception {
        DurableKernelJsonCodec json = new DurableKernelJsonCodec();
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setURL(System.getenv("SPRING_DATASOURCE_URL"));
        dataSource.setUser(System.getenv("SPRING_DATASOURCE_USERNAME"));
        dataSource.setPassword(System.getenv("SPRING_DATASOURCE_PASSWORD"));
        dataSource.setConnectTimeout(5);
        dataSource.setSocketTimeout(10);
        DurableStore store = new PostgresDurableStore(dataSource);
        DurableProcessEngineConfig.Worker defaults = DurableProcessEngineConfig.Worker.defaults();
        DurableProcessEngineConfig config = DurableProcessEngineConfig.builder(store)
                .worker(new DurableProcessEngineConfig.Worker(false, null, defaults.leaseDuration(),
                        defaults.idlePollDelay(), defaults.turnFaultBackoff(), defaults.turnMaxSteps(),
                        defaults.maxActiveIterations(), 1, 1, 1))
                .build();
        try (DurableProcessEngine engine = DurableProcessEngineFactory.create(config)) {
            ProcessRun observed = engine.getRun(runId).orElseThrow();
            if (!observed.processCode().startsWith("workbench.operator.")) {
                throw new IllegalArgumentException("Only this acceptance fixture is eligible");
            }
            byte[] storedPayload;
            try (var connection = dataSource.getConnection()) {
                connection.setReadOnly(true);
                try (var statement = connection.prepareStatement(
                        "SELECT payload_envelope FROM public.cf_durable_outbox "
                        + "WHERE run_id = ? AND event_type = 'WAIT_COMMITTED' AND status = 'PENDING'")) {
                    statement.setQueryTimeout(5);
                    statement.setObject(1, UUID.fromString(runId.value()));
                    try (var rows = statement.executeQuery()) {
                        if (!rows.next()) throw new IllegalStateException("Expected one pending Wait delivery");
                        storedPayload = rows.getBytes(1);
                        if (rows.next()) throw new IllegalStateException("Expected exactly one Wait delivery");
                    }
                }
            }
            Map<String, Object> delivery =
                    json.decode(DurableStore.Envelope.fromStoredBytes(storedPayload).payload());
            WaitToken token = new WaitToken((String) delivery.get("waitToken"));
            ProcessRun first = engine.completeWait(runId, token, Map.of());
            ProcessRun replay = engine.completeWait(runId, token, Map.of());
            if (!first.runId().equals(runId) || !replay.runId().equals(runId)) {
                throw new IllegalStateException("Completion receipt identity changed");
            }
            System.out.println(new String(json.encode(Map.of(
                    "runId", runId.value(), "completionAccepted", true,
                    "replayAccepted", true, "status", replay.status().name())), StandardCharsets.UTF_8));
        }
    }
}
