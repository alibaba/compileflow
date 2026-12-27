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
package com.alibaba.compileflow.durable.runtime.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.spi.emission.DurableTurnEmissionSource;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Emission sources for terminal publication and sealing tests.
 */
final class DurableTurnTestEmissions {
    static final DurableStore.Emission TERMINAL_FACT =
            new DurableStore.Emission("example.terminal/1", new DurableStore.Envelope(new byte[] {1}));

    private DurableTurnTestEmissions() {
    }

    static DurableTurnEmissionSource terminalPublicationSource(int expectedCounter, List<Object> snapshots) {
        return new DurableTurnEmissionSource() {
            @Override
            public List<DurableStore.Emission> deriveEmissions(ProcessRunId runId, UUID processId,
                    List<Map<String, Object>> previous, List<Map<String, Object>> next, Map<String, Object> terminal) {
                assertThat(previous).containsExactly(Map.of("counter", 0));
                assertThat(next).containsExactly(Map.of("counter", expectedCounter));
                assertThat(terminal).isEmpty();
                assertThatThrownBy(() -> previous.add(Map.of())).isInstanceOf(UnsupportedOperationException.class);
                assertThatThrownBy(() -> next.add(Map.of())).isInstanceOf(UnsupportedOperationException.class);
                assertThatThrownBy(() -> previous.get(0).put("counter", 2)).isInstanceOf(
                        UnsupportedOperationException.class);
                assertThatThrownBy(() -> next.get(0).put("counter", 2)).isInstanceOf(
                        UnsupportedOperationException.class);
                snapshots.add(previous);
                snapshots.add(next);
                snapshots.add(terminal);
                return List.of(TERMINAL_FACT);
            }

            @Override
            public boolean shouldSealEmissions(ProcessRunId runId, UUID processId, List<Map<String, Object>> previous,
                    List<Map<String, Object>> next, Map<String, Object> terminal) {
                assertThat(previous).isSameAs(snapshots.get(0));
                assertThat(next).isSameAs(snapshots.get(1));
                assertThat(terminal).isSameAs(snapshots.get(2)).isEmpty();
                snapshots.add(Boolean.TRUE);
                return true;
            }
        };
    }

    static DurableTurnEmissionSource sealingSource(boolean fail) {
        return new DurableTurnEmissionSource() {
            @Override
            public List<DurableStore.Emission> deriveEmissions(ProcessRunId runId, UUID processId,
                    List<Map<String, Object>> previous, List<Map<String, Object>> next, Map<String, Object> terminal) {
                return List.of();
            }

            @Override
            public boolean shouldSealEmissions(ProcessRunId runId, UUID processId, List<Map<String, Object>> previous,
                    List<Map<String, Object>> next, Map<String, Object> terminal) {
                if (fail) {
                    throw new IllegalStateException("seal candidate unavailable");
                }
                return true;
            }
        };
    }
}
