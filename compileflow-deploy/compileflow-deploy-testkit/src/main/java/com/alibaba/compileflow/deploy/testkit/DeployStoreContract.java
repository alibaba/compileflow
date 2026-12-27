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
package com.alibaba.compileflow.deploy.testkit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.api.command.CreateRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.RetireAliasCommand;
import com.alibaba.compileflow.deploy.api.rollout.RolloutOperationKind;
import com.alibaba.compileflow.deploy.protocol.RoutingStateCodec;
import com.alibaba.compileflow.deploy.api.command.UpdateCanaryWeightCommand;
import com.alibaba.compileflow.deploy.api.rollout.RolloutEvent;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.rollout.ProcessRollout;
import com.alibaba.compileflow.deploy.api.rollout.RolloutPhase;
import com.alibaba.compileflow.deploy.spi.store.DeployStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasRecord;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionRecord;
import com.alibaba.compileflow.deploy.spi.store.PublishedVersionPageKey;
import com.alibaba.compileflow.deploy.spi.store.RolloutCreateRequest;
import com.alibaba.compileflow.deploy.spi.store.RolloutStoreQuery;
import com.alibaba.compileflow.deploy.spi.store.RoutingOutboxRecord;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.spi.routing.AliasTargeting;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Executable conformance contract for one complete Deploy persistence authority.
 *
 * <p>The contract deliberately observes only domain behavior. Provider SQL, connection handling,
 * schema layout, and transaction mechanisms remain private to each implementation.
 *
 * @author yusu
 */
public abstract class DeployStoreContract {
    private static final String NAMESPACE = "contract";
    private static final String CODE = "order-approval";
    private static final String ALIAS = "production";
    private DeployStore store;

    /**
     * Returns a newly migrated, empty provider store for the current test.
     */
    protected abstract DeployStore createEmptyStore() throws Exception;

    /**
     * Returns the store created for the current test.
     */
    protected final DeployStore store() {
        return store;
    }

    @BeforeEach
    final void initializeStore() throws Exception {
        store = createEmptyStore();
    }

    @Test
    void modelTypeBelongsToTheExactVersion() {
        store.save(version(CODE, "v1", ProcessModelType.TBBPM, "<flow id=\"v1\"/>", 10L));

        store.save(version(CODE, "v2", ProcessModelType.BPMN, "<definitions id=\"v2\"/>", 20L));
        assertThat(store.find(NAMESPACE, CODE, "v2"))
            .get()
            .extracting(ProcessVersionRecord::getModelType)
            .isEqualTo(ProcessModelType.BPMN);
        assertThatThrownBy(() -> store.save(version(CODE, "v1", ProcessModelType.BPMN, "<flow id=\"v1\"/>", 30L)))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.VERSION_CONFLICT));
    }

    @Test
    void publishedProcessCatalogIsDistinctBoundedLiteralAndIndependentOfAliases() {
        for (String code : List.of("A", "a-1", "a.1", "a_1", "a_2", "ab1")) {
            store.save(version(code, "v1", ProcessModelType.TBBPM, "<flow/>", 10L));
            store.save(version(code, "v2", ProcessModelType.BPMN, "<definitions/>", 20L));
        }
        assertThat(store.countProcessesWithLiveAliases(NAMESPACE)).isZero();
        assertThat(store.listProcessCodes(NAMESPACE, null, null, 3)).containsExactly("A", "a-1", "a.1");
        assertThat(store.listProcessCodes(NAMESPACE, null, "a.1", 3)).containsExactly("a_1", "a_2", "ab1");
        assertThat(store.listProcessCodes(NAMESPACE, "a_", null, 100)).containsExactly("a_1", "a_2");
        assertThat(store.listProcessCodes(NAMESPACE, "A", null, 100)).containsExactly("A");
        assertThat(store.listProcessCodes("other", null, null, 100)).isEmpty();
        assertThat(store.listProcessCodes(NAMESPACE, null, "ab1", 100)).isEmpty();
        assertThatThrownBy(() -> store.listProcessCodes(NAMESPACE, null, null, 102))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void globalAliasScanUsesEveryIdentityComponentAndRejectsUnboundedPages() {
        List<ProcessRef.Alias> identities = List.of(ProcessRef.alias("a", "flow", "A"),
                ProcessRef.alias("a", "flow", "a"), ProcessRef.alias("a", "other", "prod"),
                ProcessRef.alias("b", "flow", "prod"));
        int requestId = 0;
        for (ProcessRef.Alias identity : identities) {
            ProcessDefinition.Inline definition =
                    ProcessDefinition.inline(ProcessModelType.TBBPM, identity.code(), "<flow/>");
            store.save(ProcessVersionRecord
                .builder()
                .namespace(identity.namespace())
                .code(identity.code())
                .version("v1")
                .processDefinition(definition)
                .artifactDigest(ProcessArtifactDigest.compute(definition, Map.of()))
                .actor("test")
                .createdAt(1L)
                .build());
            store.create(RolloutCreateRequest.deploy(CreateRolloutCommand
                .allAtOnce(identity, ProcessRef.version(identity.namespace(), identity.code(), "v1"), 0L)
                .idempotencyKey("scan-" + requestId++)
                .actor("test")
                .build()));
        }
        List<ProcessRef.Alias> providerOrder = store
            .scanAfter(null, 100)
            .stream()
            .map(alias -> ProcessRef.alias(alias.getNamespace(), alias.getCode(), alias.getAlias()))
            .toList();
        List<ProcessRef.Alias> scanned = new ArrayList<>();
        ProcessRef.Alias cursor = null;
        while (true) {
            List<ProcessAliasRecord> page = store.scanAfter(cursor, 1);
            assertThat(page).hasSizeLessThanOrEqualTo(1);
            if (page.isEmpty()) {
                break;
            }
            ProcessAliasRecord alias = page.get(0);
            assertThat(store.scanAfter(cursor, 1))
                .extracting(ProcessAliasRecord::getNamespace, ProcessAliasRecord::getCode, ProcessAliasRecord::getAlias)
                .containsExactly(Tuple.tuple(alias.getNamespace(), alias.getCode(), alias.getAlias()));
            cursor = ProcessRef.alias(alias.getNamespace(), alias.getCode(), alias.getAlias());
            assertThat(scanned).doesNotContain(cursor);
            scanned.add(cursor);
            assertThat(scanned).hasSizeLessThanOrEqualTo(identities.size());
        }
        assertThat(scanned).containsExactlyElementsOf(providerOrder);
        assertThat(scanned).containsExactlyInAnyOrderElementsOf(identities);
        assertThat(store.findAliases(List.of(identities.get(0), identities.get(3),
                ProcessRef.alias("a", "missing", "prod"))))
            .extracting(ProcessAliasRecord::getNamespace, ProcessAliasRecord::getCode, ProcessAliasRecord::getAlias)
            .containsExactlyInAnyOrder(Tuple.tuple("a", "flow", "A"), Tuple.tuple("b", "flow", "prod"));
        assertThatThrownBy(() -> store.findAliases(List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.findAliases(List.of(identities.get(0), identities.get(0))))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.findAliases(java.util.Collections.nCopies(201, identities.get(0))))
            .isInstanceOf(IllegalArgumentException.class);
        assertThat(store.scanAfter(ProcessRef.alias("a", "missing", "missing"), 2))
            .extracting(ProcessAliasRecord::getNamespace, ProcessAliasRecord::getCode)
            .containsExactly(Tuple.tuple("a", "other"), Tuple.tuple("b", "flow"));
        assertThatThrownBy(() -> store.scanAfter(null, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.scanAfter(null, 1001)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void immutableVersionReplayRequiresTheSameExecutableArtifact() {
        ProcessVersionRecord original = store.save(version(CODE, "v1", ProcessModelType.TBBPM, "<flow/>", 10L));
        ProcessVersionRecord replay = store.save(version(CODE, "v1", ProcessModelType.TBBPM, "<flow/>", 20L));

        assertThat(replay.getArtifactDigest()).isEqualTo(original.getArtifactDigest());
        assertThat(replay.getCreatedAt()).isEqualTo(original.getCreatedAt());
        assertThatThrownBy(() -> store.save(
                version(CODE, "v1", ProcessModelType.TBBPM, "<flow changed=\"true\"/>", 30L)))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.VERSION_CONFLICT));
    }

    @Test
    void processIdentityAndVersionComparisonAreExactAndCaseSensitive() {
        store.save(version("Order", "Release-A", ProcessModelType.TBBPM, "<flow id=\"upper\"/>", 10L));
        store.save(version("order", "release-a", ProcessModelType.BPMN, "<flow id=\"lower\"/>", 20L));

        assertThat(store.find(NAMESPACE, "Order", "Release-A"))
            .get()
            .extracting(ProcessVersionRecord::getModelType)
            .isEqualTo(ProcessModelType.TBBPM);
        assertThat(store.find(NAMESPACE, "order", "release-a"))
            .get()
            .extracting(ProcessVersionRecord::getModelType)
            .isEqualTo(ProcessModelType.BPMN);
        assertThat(store.find(NAMESPACE, "ORDER", "Release-A")).isEmpty();
    }

    @Test
    void rolloutCommitsAliasAuditAndOutboxAsOneObservableFact() {
        save("v1", 10L);

        ProcessRollout rollout = store.create(allAtOnce("deploy-v1", "v1", 0L));

        assertThat(rollout.getPhase()).isEqualTo(RolloutPhase.COMPLETED);
        assertThat(store.findAlias(NAMESPACE, CODE, ALIAS))
            .get()
            .satisfies(alias -> {
                assertThat(alias.getStableVersion()).isEqualTo("v1");
                assertThat(alias.getRevision()).isEqualTo(rollout.getAliasRevision());
            });
        assertThat(store.listEvents(rollout.getId(), 0L, 100))
            .singleElement()
            .satisfies(event -> {
                assertThat(event.getRolloutId()).isEqualTo(rollout.getId());
                assertThat(event.getSequence()).isOne();
                assertThat(event.getType()).isEqualTo("COMPLETED");
                assertThat(event.getFromPhase()).isNull();
                assertThat(event.getToPhase()).isEqualTo(RolloutPhase.COMPLETED);
                assertThat(event.getTargetWeightBps()).isEqualTo(10000);
                assertThat(event.getActor()).isEqualTo("contract-test");
                assertThat(event.getReason()).isNull();
            });
        assertThat(store.countByStatus(RoutingOutboxRecord.Status.PENDING))
            .isEqualTo(store.routingDelivery() == DeployStore.RoutingDelivery.OUTBOX ? 1L : 0L);
    }

    @Test
    void eventHistoryIsBoundedAndContinuesAfterItsImmutableSequence() {
        save("v1", 10L);
        save("v2", 20L);
        ProcessRollout baseline = store.create(allAtOnce("events-baseline", "v1", 0L));
        ProcessRollout canary = store.create(canary("events-canary", "v2", baseline.getAliasRevision()));
        for (int index = 0; index < 100; index++) {
            canary = store.updateCanary(
                    new UpdateCanaryWeightCommand(canary.getId(), 1_001 + index, canary.getRolloutRevision(),
                            "contract-test"));
        }
        String id = canary.getId();
        List<RolloutEvent> first = store.listEvents(id, 0L, 100);
        assertThat(first).hasSize(100);
        assertThat(first)
            .extracting(RolloutEvent::getSequence)
            .containsExactlyElementsOf(java.util.stream.LongStream.rangeClosed(1L, 100L).boxed().toList());
        assertThat(first)
            .extracting(RolloutEvent::getTargetWeightBps)
            .containsExactlyElementsOf(java.util.stream.IntStream.range(1000, 1100).boxed().toList());
        assertThat(store.listEvents(id, 0L, 101)).hasSize(101);
        store.updateCanary(new UpdateCanaryWeightCommand(id, 2_000, canary.getRolloutRevision(), "contract-test"));
        assertThat(store.listEvents(id, first.get(first.size() - 1).getSequence(), 100))
            .extracting(RolloutEvent::getSequence)
            .containsExactly(101L, 102L);
        assertThat(store.listEvents(id, 100L, 100)).extracting(RolloutEvent::getTargetWeightBps).containsExactly(1100,
                2000);
        assertThat(store.listEvents(id, 102L, 100)).isEmpty();
        assertThat(store.listEvents(id, Long.MAX_VALUE, 100)).isEmpty();
        assertThat(store.listEvents(baseline.getId(), 0L, 100)).hasSize(1);
        assertThatThrownBy(() -> store.listEvents(id, -1L, 100)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.listEvents(id, 0L, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> store.listEvents(id, 0L, 102)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void failedRolloutLeavesNoPartialAliasAuditOrOutboxState() {
        assertThatThrownBy(() -> store.create(allAtOnce("missing", "missing", 0L)))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.VERSION_NOT_FOUND));

        assertThat(store.findAlias(NAMESPACE, CODE, ALIAS)).isEmpty();
        assertThat(store.list(new RolloutStoreQuery(NAMESPACE, CODE, null, ALIAS, null, null, 10))).isEmpty();
        assertThat(store.countByStatus(RoutingOutboxRecord.Status.PENDING)).isZero();
    }

    @Test
    void rolloutIdempotencyAndAliasRevisionAreCompareAndSetBoundaries() {
        save("v1", 10L);
        save("v2", 20L);
        RolloutCreateRequest request = allAtOnce("stable-request", "v1", 0L);
        assertThat(store.findReplay(request)).isEmpty();
        ProcessRollout first = store.create(request);

        assertThat(store.create(request).getId()).isEqualTo(first.getId());
        assertThat(store.findReplay(request)).get().extracting(ProcessRollout::getId).isEqualTo(first.getId());
        assertThatThrownBy(() -> store.findReplay(allAtOnce("stable-request", "v2", first.getAliasRevision())))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.IDEMPOTENCY_CONFLICT));
        assertThat(store.countByStatus(RoutingOutboxRecord.Status.PENDING))
            .isEqualTo(store.routingDelivery() == DeployStore.RoutingDelivery.OUTBOX ? 1L : 0L);
        assertThatThrownBy(() -> store.create(allAtOnce("stable-request", "v2", first.getAliasRevision())))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.IDEMPOTENCY_CONFLICT));
        assertThatThrownBy(() -> store.create(allAtOnce("stale-revision", "v2", 0L)))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.CONCURRENT_MODIFICATION));
        assertThat(store.findAlias(NAMESPACE, CODE, ALIAS))
            .get()
            .extracting(ProcessAliasRecord::getStableVersion)
            .isEqualTo("v1");
    }

    @Test
    void retirementPreservesIdentityVersionHistoryAndMonotonicRevision() {
        save("v1", 10L);
        save("v2", 20L);
        ProcessRef.Alias ref = ProcessRef.alias(NAMESPACE, CODE, ALIAS);
        ProcessRollout initial = store.create(allAtOnce("deploy-v1", "v1", 0L));
        var request = RolloutCreateRequest.retire(
                new RetireAliasCommand(ref, initial.getAliasRevision(), "retire-v1", "contract-test",
                        "no longer serving"));
        ProcessRollout retired = store.create(request);
        assertThat(retired.getOperationKind()).isEqualTo(RolloutOperationKind.RETIRE);
        assertThat(retired.getPhase()).isEqualTo(RolloutPhase.COMPLETED);
        assertThat(retired.getTargetVersion()).isNull();
        assertThat(retired.getBaselineVersion()).isEqualTo(ProcessRef.version(NAMESPACE, CODE, "v1"));
        assertThat(retired.getTargetWeightBps()).isZero();
        assertThat(retired.getAliasRevision()).isEqualTo(2L);
        assertThat(store.findAlias(NAMESPACE, CODE, ALIAS).orElseThrow().isRetired()).isTrue();
        assertThat(store.findAliases(List.of(ref)))
            .singleElement()
            .satisfies(row -> {
                assertThat(row.isRetired()).isTrue();
                assertThat(row.getRevision()).isEqualTo(2L);
            });
        assertThat(store.countProcessesWithLiveAliases(NAMESPACE)).isZero();
        assertThat(store.find(NAMESPACE, CODE, "v1")).isPresent();
        assertThat(store.listEvents(retired.getId(), 0, 10))
            .singleElement()
            .satisfies(event -> {
                assertThat(event.getType()).isEqualTo("RETIRED");
                assertThat(event.getTargetWeightBps()).isZero();
            });
        assertThat(store.create(request).getId()).isEqualTo(retired.getId());
        assertThatThrownBy(() -> store.create(RolloutCreateRequest.retire(
                new RetireAliasCommand(ref, 1L, "retire-v1", "contract-test", "different reason"))))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.IDEMPOTENCY_CONFLICT));
        assertThatThrownBy(() -> store.create(allAtOnce("wrong-revision", "v2", 0L)))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.CONCURRENT_MODIFICATION));
        assertThatThrownBy(() -> store.create(canary("canary-without-baseline", "v2", 2L)))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.ROLLOUT_CONFLICT));
        var restored = store.create(allAtOnce("reactivate-v2", "v2", 2L));
        assertThat(restored.getAliasRevision()).isEqualTo(3L);
        assertThat(restored.getBaselineVersion()).isNull();
        assertThat(store.findAlias(NAMESPACE, CODE, ALIAS).orElseThrow().getStableVersion()).isEqualTo("v2");
        assertThat(store.countProcessesWithLiveAliases(NAMESPACE)).isOne();
        assertThat(store.create(request).getId()).isEqualTo(retired.getId());
        assertThat(store.findAlias(NAMESPACE, CODE, ALIAS).orElseThrow().getRevision()).isEqualTo(3L);
        if (store.routingDelivery() == DeployStore.RoutingDelivery.OUTBOX) {
            assertThat(store.claimPending(10, "retire-worker", 30_000L)).anySatisfy(row -> {
                var payload = RoutingStateCodec.parse(row.getPayload());
                assertThat(payload.isDeleted()).isTrue();
                assertThat(payload.getAliasRevision()).isEqualTo(2L);
            });
        } else {
            assertThat(store.countByStatus(RoutingOutboxRecord.Status.PENDING)).isZero();
        }
    }

    @Test
    void retirementRejectsAnActiveCanary() {
        save("v1", 10L);
        save("v2", 20L);
        var ref = ProcessRef.alias(NAMESPACE, CODE, ALIAS);
        store.create(allAtOnce("initial", "v1", 0L));
        var canary = store.create(canary("canary", "v2", 1L));
        assertThatThrownBy(() -> store.create(RolloutCreateRequest.retire(
                new RetireAliasCommand(ref, canary.getAliasRevision(), "retire-during-canary", "contract-test", null))))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.ROLLOUT_CONFLICT));
        assertThat(store.findAlias(NAMESPACE, CODE, ALIAS).orElseThrow().getCandidateVersion()).isEqualTo("v2");
    }

    @Test
    void onlyOneActiveCanaryMayOwnAnAlias() {
        save("v1", 10L);
        save("v2", 20L);
        save("v3", 30L);
        ProcessRollout initial = store.create(allAtOnce("deploy-v1", "v1", 0L));
        ProcessRollout canary = store.create(canary("canary-v2", "v2", initial.getAliasRevision()));

        assertThat(canary.getPhase()).isEqualTo(RolloutPhase.IN_PROGRESS);
        assertThatThrownBy(() -> store.create(canary("canary-v3", "v3", canary.getAliasRevision())))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                .isEqualTo(DeploymentErrorCode.ROLLOUT_CONFLICT));
        assertThat(store.list(new RolloutStoreQuery(NAMESPACE, CODE, null, ALIAS, RolloutPhase.IN_PROGRESS, null, 10)))
            .singleElement()
            .extracting(ProcessRollout::getId)
            .isEqualTo(canary.getId());
    }

    @Test
    void canaryRepairUsesTheSameDeliveryAsTheOriginalRollout() {
        if (store.routingDelivery() == DeployStore.RoutingDelivery.AUTHORITY_ONLY) {
            return;
        }
        save("v1", 10L);
        save("v2", 20L);
        store.create(allAtOnce("baseline", "v1", 0L));
        RoutingOutboxRecord first = store.claimPending(1, "baseline", 30_000L).get(0);
        assertThat(store.markDelivered(first.getId(), first.getLeaseToken())).isOne();

        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("zone", "west");
        parameters.put("region", "eu");
        store.create(RolloutCreateRequest.deploy(CreateRolloutCommand
            .canary(ProcessRef.alias(NAMESPACE, CODE, ALIAS), ProcessRef.version(NAMESPACE, CODE, "v2"), 2000, 1L)
            .targeting(new AliasTargeting("tenant", parameters))
            .idempotencyKey("targeted")
            .actor("contract-test")
            .build()));
        var alias = store.findAlias(NAMESPACE, CODE, ALIAS).orElseThrow();
        String repair = RoutingStateCodec.aliasStateJson(NAMESPACE, CODE, ALIAS, alias.getStableVersion(),
                alias.getCandidateVersion(), alias.getCandidateWeightBps(), alias.getTargeting(), alias.getRevision(),
                alias.getUpdatedBy(), alias.getUpdatedAt());
        RoutingOutboxRecord row = store.claimPending(1, "canary", 30_000L).get(0);
        assertThat(store.markFailed(row.getId(), row.getLeaseToken(), "failure", 1, 0L)).isOne();
        assertThat(store.ensurePending(NAMESPACE, CODE, ALIAS, row.getRoutingKey(), repair)).isFalse();
        assertThat(store.claimPending(1, "repair", 30_000L)).isEmpty();
        assertThat(store.countByStatus(RoutingOutboxRecord.Status.FAILED)).isOne();
        assertThat(row.getPayload()).isEqualTo(repair);
    }

    @Test
    void repairRecognizesPreviouslyStoredUnsortedTargetingWithoutResettingRetryState() {
        if (store.routingDelivery() == DeployStore.RoutingDelivery.AUTHORITY_ONLY) {
            return;
        }
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("region", "eu");
        parameters.put("zone", "west");
        String repair = RoutingStateCodec.aliasStateJson(NAMESPACE, CODE, ALIAS, "v1", "v2", 2000,
                new AliasTargeting("tenant", parameters), 2L, "test", 10L);
        String prior = repair.replace("\"region\":\"eu\",\"zone\":\"west\"", "\"zone\":\"west\",\"region\":\"eu\"");
        assertThat(prior).isNotEqualTo(repair);
        String key = "contract.routing.key";
        long id = store.appendPending(NAMESPACE, CODE, ALIAS, key, prior);
        assertThat(store.ensurePending(NAMESPACE, CODE, ALIAS, key, repair)).isFalse();
        var claim = store.claimPending(1, "canary", 30_000L).get(0);
        assertThat(store.ensurePending(NAMESPACE, CODE, ALIAS, key, repair)).isFalse();
        assertThat(store.markFailed(id, claim.getLeaseToken(), "dead letter", 1, 0L)).isOne();
        assertThat(store.ensurePending(NAMESPACE, CODE, ALIAS, key, repair)).isFalse();
        assertThat(store.claimPending(1, "repair", 30_000L)).isEmpty();
        assertThat(store.requeueFailed()).isOne();
        var retry = store.claimPending(1, "retry", 30_000L).get(0);
        assertThat(store.markDelivered(id, retry.getLeaseToken())).isOne();
        assertThat(store.ensurePending(NAMESPACE, CODE, ALIAS, key, repair)).isTrue();
        assertThat(store.ensurePending(NAMESPACE, CODE, ALIAS, key, repair)).isFalse();
        assertThat(store.claimPending(10, "repair", 30_000L))
            .singleElement()
            .satisfies(row -> {
                assertThat(row.getId()).isEqualTo(id);
                assertThat(row.getPayload()).isEqualTo(prior);
            });
        assertThat(store.ensurePending(NAMESPACE, CODE, ALIAS, key, repair.replace("\"eu\"", "\"us\""))).isTrue();
        assertThat(store.ensurePending(NAMESPACE, CODE, ALIAS, key + ".other", repair)).isTrue();
    }

    @Test
    void existingDeadLetterBlocksReactivationOfAnEquivalentDeliveredRow() {
        if (store.routingDelivery() == DeployStore.RoutingDelivery.AUTHORITY_ONLY) {
            return;
        }
        String key = "contract.routing.key";
        String canonical = RoutingStateCodec.aliasStateJson(NAMESPACE, CODE, ALIAS, "v1", "v2", 2000,
                new AliasTargeting("tenant", Map.of("a", "1", "b", "2")), 2L, "test", 10L);
        String prior = canonical.replace("\"a\":\"1\",\"b\":\"2\"", "\"b\":\"2\",\"a\":\"1\"");
        long delivered = store.appendPending(NAMESPACE, CODE, ALIAS, key, canonical);
        var first = store.claimPending(1, "old", 30_000L).get(0);
        assertThat(store.markDelivered(delivered, first.getLeaseToken())).isOne();
        long failed = store.appendPending(NAMESPACE, CODE, ALIAS, key, prior);
        var second = store.claimPending(1, "old", 30_000L).get(0);
        assertThat(store.markFailed(failed, second.getLeaseToken(), "dead letter", 1, 0L)).isOne();

        assertThat(store.ensurePending(NAMESPACE, CODE, ALIAS, key, canonical)).isFalse();
        assertThat(store.ensurePending(NAMESPACE, CODE, ALIAS, key, prior)).isFalse();
        assertThat(store.claimPending(1, "repair", 30_000L)).isEmpty();
        assertThat(store.ensurePending(NAMESPACE, CODE, ALIAS, key,
                canonical.replace("\"revision\":2", "\"revision\":3")))
            .isTrue();
        String external = prior + " ";
        store.appendPending(NAMESPACE, CODE, ALIAS, key + ".opaque", external);
        assertThat(store.ensurePending(NAMESPACE, CODE, ALIAS, key + ".opaque", external)).isFalse();
        // A standalone message with different envelope ordering retains its own delivery key.
        String envelope = canonical.replace("\"actor\":\"test\",", "");
        envelope = envelope.substring(0, envelope.length() - 1) + ",\"actor\":\"test\"}";
        assertThat(envelope).hasSameSizeAs(canonical).isNotEqualTo(canonical);
        assertThat(store.ensurePending(NAMESPACE, CODE, ALIAS, key, envelope)).isTrue();
        assertThat(store.ensurePending(NAMESPACE, CODE, ALIAS, key, envelope)).isFalse();
    }

    @Test
    void outboxLeaseTokenFencesLateWorkersAndDeliveredFactsCanBeReactivated() {
        if (store.routingDelivery() == DeployStore.RoutingDelivery.AUTHORITY_ONLY) {
            assertThatThrownBy(() -> store.appendPending(NAMESPACE, CODE, ALIAS, "key", "{}"))
                .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> store.ensurePending(NAMESPACE, CODE, ALIAS, "key", "{}"))
                .isInstanceOf(IllegalStateException.class);
            return;
        }
        long id = store.appendPending(NAMESPACE, CODE, ALIAS, "contract.routing.key", "{\"revision\":1}");
        RoutingOutboxRecord claim = store.claimPending(1, "contract-worker", 30_000L).get(0);

        assertThat(store.markDelivered(id, "stale-token")).isZero();
        assertThat(store.markFailed(id, "stale-token", "late", 3, 0L)).isZero();
        assertThat(store.markDelivered(id, claim.getLeaseToken())).isOne();
        assertThat(store.ensurePending(NAMESPACE, CODE, ALIAS, "contract.routing.key", "{\"revision\":1}")).isTrue();
        assertThat(store.countByStatus(RoutingOutboxRecord.Status.PENDING)).isOne();
    }

    @Test
    void keysetPaginationUsesCreatedTimeThenExactVersion() {
        save("v1", 10L);
        save("v2", 20L);
        save("v3", 20L);
        save("vZ", 20L);
        save("va", 20L);

        assertThat(store.list(NAMESPACE, CODE, null, null, 2))
            .extracting(version -> version.getRef().version())
            .containsExactly("va", "vZ");
        assertThat(store.list(NAMESPACE, CODE, null, new PublishedVersionPageKey(20L, "vZ"), 2))
            .extracting(version -> version.getRef().version())
            .containsExactly("v3", "v2");
        assertThat(store.list(NAMESPACE, CODE, null, new PublishedVersionPageKey(20L, "v2"), 2))
            .extracting(version -> version.getRef().version())
            .containsExactly("v1");
    }

    /**
     * Samples the provider's clock independently of the Store. The embedded fixtures bind
     * CLOCK_TIMESTAMP to Instant.now and round to the nearest millisecond on conversion to BIGINT.
     * Remote providers must sample the database instead of the test JVM.
     *
     * @return reference epoch milliseconds
     */
    protected long referenceTimeMillis() throws Exception {
        return Instant.now().plusNanos(500_000L).toEpochMilli();
    }

    @Test
    void providerClockIsAuthoritativeAndReturnsEpochMilliseconds() throws Exception {
        long before = referenceTimeMillis();
        long providerTime = store.currentTimeMillis();
        long after = referenceTimeMillis();

        assertThat(providerTime).isBetween(before, after);
    }

    private void save(String version, long createdAt) {
        store.save(version(CODE, version, ProcessModelType.TBBPM, "<flow id=\"" + version + "\"/>", createdAt));
    }

    private RolloutCreateRequest allAtOnce(String idempotencyKey, String version, long expectedRevision) {
        return RolloutCreateRequest.deploy(CreateRolloutCommand
            .allAtOnce(ProcessRef.alias(NAMESPACE, CODE, ALIAS), ProcessRef.version(NAMESPACE, CODE, version),
                    expectedRevision)
            .idempotencyKey(idempotencyKey)
            .actor("contract-test")
            .build());
    }

    private RolloutCreateRequest canary(String idempotencyKey, String version, long expectedRevision) {
        return RolloutCreateRequest.deploy(CreateRolloutCommand
            .canary(ProcessRef.alias(NAMESPACE, CODE, ALIAS), ProcessRef.version(NAMESPACE, CODE, version), 1_000,
                    expectedRevision)
            .idempotencyKey(idempotencyKey)
            .actor("contract-test")
            .build());
    }

    private ProcessVersionRecord version(String code, String version, ProcessModelType modelType, String content,
            long createdAt) {
        ProcessDefinition.Inline definition = ProcessDefinition.inline(modelType, code, content);
        return ProcessVersionRecord
            .builder()
            .namespace(NAMESPACE)
            .code(code)
            .version(version)
            .processDefinition(definition)
            .artifactDigest(ProcessArtifactDigest.compute(definition, Map.of()))
            .actor("contract-test")
            .createdAt(createdAt)
            .build();
    }
}
