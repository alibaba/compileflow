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
package com.alibaba.compileflow.durable.testkit;

import static com.alibaba.compileflow.durable.testkit.DurableStoreContractFixtures.envelope;
import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Shared provider contract for accepted opaque publication and its independent retention fence.
 */
abstract class DurableEmissionStoreContract extends DurableWaitStoreContract {
    @Test
    void emissionsShareAcceptanceFenceAndFinalCursorAcrossFreshStore() {
        var run = startRun();
        var first = claimRun();
        var candidate = new DurableStore.TurnCommit(List.of(), List.of(),
                new DurableStore.RunnableTurn(envelope("next")), List.of(fact("one"), fact("two")));
        assertThat(store().commitTurn(new DurableStore.RunLease(run.runId(), UUID.randomUUID()), candidate)).isFalse();
        assertThat(store().listEmissions(run.runId(), 0, 256).items()).isEmpty();
        assertThat(store().commitTurn(first.lease(), candidate)).isTrue();
        assertThat(store().commitTurn(first.lease(), candidate)).isFalse();
        var reopened = reopenStore();
        var firstPage = reopened.listEmissions(run.runId(), 0, 1);
        assertThat(firstPage.items())
            .singleElement()
            .satisfies(item -> assertThat(item.sequence()).isOne());
        assertThat(firstPage.lastSequence()).isEqualTo(2);
        assertThat(firstPage.finalSequence()).isNull();
        assertThat(reopened.acknowledgeEmissions(run.runId(), 2)).isFalse();
        var second = reopened.claimRun(claimRequest()).orElseThrow();
        assertThat(reopened.commitTurn(second.lease(),
                new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.SucceededTurn(envelope("done")),
                        List.of(fact("three")))))
            .isTrue();
        var finalPage = reopenStore().listEmissions(run.runId(), 1, 256);
        assertThat(finalPage.items())
            .extracting(item -> item.sequence())
            .containsExactly(2L, 3L);
        assertThat(finalPage.finalSequence()).isEqualTo(3);
        assertThat(finalPage.lastSequence()).isEqualTo(3);
        var outbox = reopened.claimOutbox(new DurableStore.OutboxClaimRequest("publication", LEASE)).orElseThrow();
        assertThat(reopened.completeOutbox(outbox.lease())).isTrue();
        assertThat(reopened.purgeTerminalRunRows(Duration.ZERO, 100)).isZero();
        assertThat(reopened.acknowledgeEmissions(run.runId(), 2)).isFalse();
        assertThat(reopened.acknowledgeEmissions(run.runId(), 3)).isTrue();
        assertThat(reopened.purgeTerminalRunRows(Duration.ZERO, 100)).isPositive();
        assertThat(reopened.findRun(run.runId())).isEmpty();
    }

    @Test
    void stopWinsOverUnacceptedEmissionCandidate() {
        var run = startRun();
        var claim = claimRun();
        store().requestCancel(new DurableStore.CancelCommand(run.runId()));
        store()
            .commitTurn(claim.lease(),
                    new DurableStore.TurnCommit(List.of(), List.of(),
                            new DurableStore.SucceededTurn(envelope("must-not-publish")), List.of(fact("unaccepted"))));
        var page = store().listEmissions(run.runId(), 0, 256);
        assertThat(page.items()).isEmpty();
        assertThat(page.finalSequence()).isZero();
    }

    @Test
    void publicationPagesBoundAggregateBytesWithoutDroppingTheNextFact() {
        var run = startRun();
        byte[] payload = new byte[3 * 1024 * 1024];
        var large = new DurableStore.Emission("contract.large/v1", new DurableStore.Envelope(payload));
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.RunnableTurn(envelope("next")),
                            List.of(large))))
            .isTrue();
        assertThat(store()
            .commitTurn(claimRun().lease(),
                    new DurableStore.TurnCommit(List.of(), List.of(), new DurableStore.SucceededTurn(envelope("done")),
                            List.of(large))))
            .isTrue();
        var first = store().listEmissions(run.runId(), 0, 256);
        assertThat(first.items()).hasSize(1);
        assertThat(first.finalSequence()).isEqualTo(2);
        var second = store().listEmissions(run.runId(), first.items().get(0).sequence(), 256);
        assertThat(second.items())
            .singleElement()
            .satisfies(item -> assertThat(item.sequence()).isEqualTo(2));
    }

    private static DurableStore.Emission fact(String text) {
        return new DurableStore.Emission("contract.fact/v1", envelope(text));
    }
}
