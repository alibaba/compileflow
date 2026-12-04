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
package com.alibaba.compileflow.durable.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.runtime.process.DurableProcessIdentity;
import com.alibaba.compileflow.durable.spi.emission.DurableTurnEmissionSource;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class DurableEmissionExtensionSelectionTest {
    private static final List<String> CALLS = new CopyOnWriteArrayList<>();
    private static final List<Class<?>> CREATED = new CopyOnWriteArrayList<>();
    private static final List<Class<?>> CLOSED = new CopyOnWriteArrayList<>();
    private static final DurableStore.Emission FACT =
            new DurableStore.Emission("selected/1", new DurableStore.Envelope(new byte[] {1}));
    private static volatile boolean failExtraction;
    @TempDir
    Path directory;

    @BeforeEach
    void resetCalls() {
        CALLS.clear();
        CREATED.clear();
        CLOSED.clear();
        failExtraction = false;
    }

    @Test
    void higherPrioritySelectsOneSourceForExtractionAndSeal() throws Exception {
        verifySelection(false, LowerSource.class, PreferredSource.class);
    }

    @Test
    void equalHighestPriorityRejectsAmbiguousSourceRegardlessOfDeclarationOrder() throws Exception {
        for (Class<?>[] order :
                new Class<?>[][] {{TiedSource.class, PreferredSource.class},
                {PreferredSource.class, TiedSource.class}}) {
            try (URLClassLoader loader = DurableExtensionTestLoader.create(directory, order)) {
                DurableProcessEngineConfig config = DurableProcessEngineConfig
                    .builder(mock(DurableStore.class))
                    .classLoader(loader)
                    .runtimeMode(ProcessRuntimeMode.INTERPRETED)
                    .build();
                assertThatThrownBy(() -> {
                    try (var engine = DurableProcessEngineFactory.create(config)) {
                        engine.startWorkers();
                    }
                })
                    .isInstanceOf(CompileFlowException.ConfigurationException.class)
                    .hasMessageContaining("Ambiguous highest-priority extension")
                    .hasMessageContaining(PreferredSource.class.getName())
                    .hasMessageContaining(TiedSource.class.getName());
            }
        }
        assertThat(CREATED).isEmpty();
        assertThat(CALLS).isEmpty();
        assertThat(CLOSED).isEmpty();
    }

    @Test
    void selectedExtractionFailureDoesNotInvokeAnotherSource() throws Exception {
        verifySelection(true, LowerSource.class, PreferredSource.class);
    }

    private void verifySelection(boolean fail, Class<?> other, Class<?> preferred) throws Exception {
        failExtraction = fail;
        DurableStore store = mock(DurableStore.class);
        var claims = new ConcurrentLinkedQueue<DurableStore.RunClaim>();
        BlockingQueue<DurableStore.TurnCommit> commits = new LinkedBlockingQueue<>();
        CountDownLatch faulted = new CountDownLatch(1);
        when(store.claimRun(any())).thenAnswer(ignored -> Optional.ofNullable(claims.poll()));
        when(store.renewRunLeases(any(), any())).thenAnswer(call -> call.getArgument(0));
        when(store.commitTurn(any(), any())).thenAnswer(call -> {
            commits.add(call.getArgument(1));
            return true;
        });
        when(store.releaseRunAfterFault(any(), any(), any())).thenAnswer(ignored -> {
            faulted.countDown();
            return true;
        });
        byte[] definition = """
            <bpm code="emission.choice">
              <start id="start"><transition to="end"/></start>
              <end id="end"/>
            </bpm>
            """
            .getBytes(StandardCharsets.UTF_8);
        String digest = ProcessDefinitionDigest.compute(ProcessModelType.TBBPM, "emission.choice", definition);
        UUID processId = DurableProcessIdentity.fromDefinitionDigest(digest);
        DurableStore.StoredProcess stored = new DurableStore.StoredProcess(processId, "emission.choice",
                ProcessModelType.TBBPM, definition, digest, Instant.EPOCH);
        when(store.findProcess(processId)).thenReturn(Optional.of(stored));

        try (URLClassLoader loader = DurableExtensionTestLoader.create(directory, other, preferred);
                var engine = DurableProcessEngineFactory.create(DurableProcessEngineConfig
            .builder(store)
            .classLoader(loader)
            .runtimeMode(ProcessRuntimeMode.INTERPRETED)
            .shutdownTimeout(Duration.ofSeconds(2))
            .build())) {
            ProcessRunId runId = ProcessRunId.random();
            DurableStore.RunProcess process = new DurableStore.RunProcess(processId, "test", "emission.choice", null);
            DurableStore.NewRun initial = ((DefaultDurableProcessEngine) engine)
                .getProcessRuntimeManager()
                .createNewRun(runId, process, Map.of(), new DurableStore.Envelope(new byte[] {1}));
            claims.add(
                    new DurableStore.RunClaim(new DurableStore.RunLease(runId, UUID.randomUUID()), process,
                            initial.continuation(), 0L, List.of(), false, Instant.now().plusSeconds(30)));
            engine.startWorkers();
            if (fail) {
                assertThat(faulted.await(5, TimeUnit.SECONDS)).isTrue();
                verify(store, never()).commitTurn(any(), any());
            } else {
                DurableStore.TurnCommit accepted = commits.poll(5, TimeUnit.SECONDS);
                assertThat(accepted).isNotNull();
                assertThat(accepted.emissions()).containsExactly(FACT);
                assertThat(accepted.sealEmissions()).isTrue();
                assertThat(accepted.state()).isInstanceOf(DurableStore.SucceededTurn.class);
            }
        }
        assertThat(CALLS)
            .containsExactlyElementsOf(
                    fail
                    ? List.of(preferred.getName() + ".emissions")
                    : List.of(preferred.getName() + ".emissions", preferred.getName() + ".seal"));
        assertThat(CREATED).containsExactly(preferred);
        assertThat(CLOSED).containsExactly(preferred);
    }

    private abstract static class RecordingSource implements DurableTurnEmissionSource, AutoCloseable {
        protected RecordingSource() {
            CREATED.add(getClass());
        }

        private List<Map<String, Object>> previous;
        private List<Map<String, Object>> next;
        private Map<String, Object> terminal;

        @Override
        public List<DurableStore.Emission> deriveEmissions(ProcessRunId runId, UUID processId,
                List<Map<String, Object>> previous, List<Map<String, Object>> next, Map<String, Object> terminal) {
            CALLS.add(getClass().getName() + ".emissions");
            if (failExtraction) {
                throw new IllegalStateException("Selected source failed");
            }
            this.previous = previous;
            this.next = next;
            this.terminal = terminal;
            return List.of(FACT);
        }

        @Override
        public boolean shouldSealEmissions(ProcessRunId runId, UUID processId, List<Map<String, Object>> previous,
                List<Map<String, Object>> next, Map<String, Object> terminal) {
            CALLS.add(getClass().getName() + ".seal");
            assertThat(previous).isSameAs(this.previous);
            assertThat(next).isSameAs(this.next);
            assertThat(terminal).isSameAs(this.terminal);
            return true;
        }

        @Override
        public void close() {
            CLOSED.add(getClass());
        }
    }

    @ExtensionRealization(priority = 600)
    public static final class PreferredSource extends RecordingSource {
    }

    @ExtensionRealization(priority = 400)
    public static final class LowerSource extends RecordingSource {
    }

    @ExtensionRealization(priority = 600)
    public static final class TiedSource extends RecordingSource {
    }
}
