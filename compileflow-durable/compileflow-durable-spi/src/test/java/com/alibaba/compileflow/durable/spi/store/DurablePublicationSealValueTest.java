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
package com.alibaba.compileflow.durable.spi.store;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;

class DurablePublicationSealValueTest {
    private static final ProcessRunId RUN = ProcessRunId.random();
    private static final Instant SEALED = Instant.parse("2026-10-28T00:00:00Z");

    @Test
    void earlySealRemainsAnActiveRunAndHasNoFinalAcknowledgementBoundary() {
        var page = new DurableEmissionStore.EmissionPage(RUN, ProcessRunStatus.WAITING, 7, null, 7L, SEALED, List.of());
        assertThat(page.status().isTerminal()).isFalse();
        assertThat(page.sealedSequence()).isEqualTo(7L);
        assertThat(page.sealedAt()).isEqualTo(SEALED);
        assertThat(page.finalSequence()).isNull();
    }

    @Test
    void terminalOnlyPagesInferTheirSealWithoutInventingATimestamp() {
        var active = new DurableEmissionStore.EmissionPage(RUN, ProcessRunStatus.RUNNABLE, 2, null, List.of());
        var terminal = new DurableEmissionStore.EmissionPage(RUN, ProcessRunStatus.SUCCEEDED, 2, 2L, List.of());
        assertThat(active.sealedSequence()).isNull();
        assertThat(terminal.sealedSequence()).isEqualTo(2L);
        assertThat(terminal.sealedAt()).isNull();
    }

    @Test
    void boundaryRejectsPublicationGrowthAndMissingEarlySealTime() {
        assertThatThrownBy(() -> new DurableEmissionStore.EmissionPage(RUN, ProcessRunStatus.WAITING, 3, null, 2L,
                SEALED, List.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DurableEmissionStore.EmissionPage(RUN, ProcessRunStatus.WAITING, 3, null, 3L, null,
                List.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DurableEmissionStore.EmissionPage(RUN, ProcessRunStatus.WAITING, 3, null, null,
                SEALED, List.of()))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void terminalAndFinalBoundaryCannotBeSeparatedOrContradictTheSeal() {
        assertThatThrownBy(() -> new DurableEmissionStore.EmissionPage(RUN, ProcessRunStatus.WAITING, 3, 3L, 3L, SEALED,
                List.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DurableEmissionStore.EmissionPage(RUN, ProcessRunStatus.SUCCEEDED, 3, null, 3L,
                SEALED, List.of()))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new DurableEmissionStore.EmissionPage(RUN, ProcessRunStatus.SUCCEEDED, 3, 3L, null,
                null, List.of()))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void turnsKeepPublicationOpenUnlessSealingIsExplicit() {
        var next = new DurableStore.WaitingTurn(new DurableStore.Envelope(new byte[] {1}));
        assertThat(new DurableStore.TurnCommit(List.of(), List.of(), next).sealEmissions()).isFalse();
        assertThat(new DurableStore.TurnCommit(List.of(), List.of(), next, List.of()).sealEmissions()).isFalse();
        var sealed = new DurableStore.TurnCommit(List.of(), List.of(), next, List.of(), true);
        assertThat(sealed.sealEmissions()).isTrue();
        assertThat(sealed.state()).isSameAs(next);
    }
}
