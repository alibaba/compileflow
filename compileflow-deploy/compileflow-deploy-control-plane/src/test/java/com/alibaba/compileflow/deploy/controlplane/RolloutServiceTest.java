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
package com.alibaba.compileflow.deploy.controlplane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.api.command.CreateRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.PromoteRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.AbortRolloutCommand;
import com.alibaba.compileflow.deploy.api.command.UpdateCanaryWeightCommand;
import com.alibaba.compileflow.deploy.api.command.RetireAliasCommand;
import com.alibaba.compileflow.deploy.api.rollout.RolloutStrategy;
import java.time.Instant;
import com.alibaba.compileflow.deploy.api.command.RollbackRolloutCommand;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.controlplane.observability.DeploymentOperationMetrics;
import com.alibaba.compileflow.deploy.controlplane.observability.DeploymentOperationMetrics.Operation;
import com.alibaba.compileflow.deploy.controlplane.observability.DeploymentOperationMetrics.Outcome;
import com.alibaba.compileflow.deploy.api.rollout.ProcessRollout;
import com.alibaba.compileflow.deploy.api.rollout.RolloutEvent;
import com.alibaba.compileflow.deploy.api.rollout.RolloutOperationKind;
import com.alibaba.compileflow.deploy.api.rollout.RolloutPhase;
import com.alibaba.compileflow.deploy.controlplane.projection.ArtifactProjectionCoordinator;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionRecord;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionStore;
import com.alibaba.compileflow.deploy.spi.store.RolloutCreateRequest;
import com.alibaba.compileflow.deploy.spi.store.RolloutStore;
import java.util.Optional;
import java.util.List;
import org.junit.jupiter.api.Test;
import java.util.Arrays;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;

class RolloutServiceTest {
    private static RolloutService service(RolloutStore repository, DeploymentOperationMetrics metrics) {
        ProcessVersionStore versionRepository = mock(ProcessVersionStore.class);
        when(versionRepository.find(any(), any(), any())).thenAnswer(invocation -> {
            ProcessVersionRecord version = mock(ProcessVersionRecord.class);
            when(version.getRef())
                .thenReturn(ProcessRef.version(invocation.getArgument(0), invocation.getArgument(1),
                        invocation.getArgument(2)));
            return Optional.of(version);
        });
        return new RolloutService(repository, versionRepository, ArtifactProjectionCoordinator.source(), metrics);
    }

    @Test
    void eventPagesUseOneLookaheadWithoutDiscardingTheirContinuation() {
        RolloutStore repository = mock(RolloutStore.class);
        RolloutService service = service(repository, new DeploymentOperationMetrics());
        List<RolloutEvent> candidates =
                java.util.stream.LongStream.rangeClosed(1, 101).mapToObj(RolloutServiceTest::event).toList();
        when(repository.listEvents("rollout-1", 0L, 101)).thenReturn(candidates);
        when(repository.listEvents("rollout-1", 100L, 101)).thenReturn(List.of(event(101L)));

        var first = service.listEvents("rollout-1", 0L, 100);
        assertThat(first.getEvents()).hasSize(100);
        assertThat(first.getNextAfterSequence()).isEqualTo(100L);
        assertThat(first.hasMore()).isTrue();
        var last = service.listEvents("rollout-1", first.getNextAfterSequence(), 100);
        assertThat(last.getEvents()).extracting(RolloutEvent::getSequence).containsExactly(101L);
        assertThat(last.hasMore()).isFalse();
        assertThat(last.getNextAfterSequence()).isNull();
    }

    @Test
    void eventContinuationRemainsExactAboveJavascriptIntegerPrecision() {
        RolloutStore repository = mock(RolloutStore.class);
        RolloutService service = service(repository, new DeploymentOperationMetrics());
        long sequence = 9_007_199_254_740_993L;
        when(repository.listEvents("rollout-1", sequence - 1, 2)).thenReturn(List.of(event(sequence),
                event(Long.MAX_VALUE)));
        when(repository.listEvents("rollout-1", sequence, 2)).thenReturn(List.of(event(Long.MAX_VALUE)));
        when(repository.listEvents("rollout-1", Long.MAX_VALUE, 2)).thenReturn(List.of());

        var first = service.listEvents("rollout-1", sequence - 1, 1);
        assertThat(first.getNextAfterSequence()).isEqualTo(sequence);
        var last = service.listEvents("rollout-1", first.getNextAfterSequence(), 1);
        assertThat(last.getEvents()).extracting(RolloutEvent::getSequence).containsExactly(Long.MAX_VALUE);
        assertThat(last.hasMore()).isFalse();
        assertThat(service.listEvents("rollout-1", Long.MAX_VALUE, 1).getEvents()).isEmpty();
    }

    @Test
    void invalidEventPagesAreRejectedBeforeStorageAccess() {
        RolloutStore repository = mock(RolloutStore.class);
        RolloutService service = service(repository, new DeploymentOperationMetrics());
        assertThatThrownBy(() -> service.listEvents("rollout-1", -1L, 20)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.listEvents("rollout-1", 0L, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.listEvents("rollout-1", 0L, 101)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(repository);
    }

    @Test
    void rejectsForeignAndOutOfOrderEventResultsIncludingTheLookahead() {
        RolloutStore repository = mock(RolloutStore.class);
        RolloutService service = service(repository, new DeploymentOperationMetrics());
        RolloutEvent foreign = new RolloutEvent(2, "another-rollout", 2, "CANARY_WEIGHT_UPDATED",
                RolloutPhase.IN_PROGRESS, RolloutPhase.IN_PROGRESS, 1000, "operator", null,
                java.time.Instant.ofEpochMilli(1));
        for (List<RolloutEvent> malformed :
                List.of(List.of(event(1), foreign), List.of(event(2), event(1)), List.of(event(1), event(1)),
                        List.of(event(1), event(2), event(3)))) {
            when(repository.listEvents("rollout-1", 0L, 2)).thenReturn(malformed);
            assertThatThrownBy(() -> service.listEvents("rollout-1", 0L, 1))
                .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DeploymentErrorCode.STORAGE_ERROR));
        }
    }

    @Test
    void rejectsForeignRolloutBeforeUsingItAsRollbackAuthority() {
        RolloutStore repository = mock(RolloutStore.class);
        ProcessRollout foreign = mock(ProcessRollout.class);
        when(foreign.getId()).thenReturn("other");
        when(repository.find("rollout-1")).thenReturn(Optional.of(foreign));
        RolloutService service = service(repository, new DeploymentOperationMetrics());
        assertThatThrownBy(() -> service.rollback(new RollbackRolloutCommand("rollout-1", 1L, "request", "alice")))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(DeploymentErrorCode.STORAGE_ERROR);
                assertThat(failure.getCommitOutcome()).isEqualTo(DeploymentException.CommitOutcome.NOT_COMMITTED);
            });
        verify(repository, never()).create(any());
    }

    private static RolloutEvent event(long sequence) {
        return new RolloutEvent(sequence, "rollout-1", sequence,
                sequence == 1 ? "CANARY_STARTED" : "CANARY_WEIGHT_UPDATED",
                sequence == 1 ? null : RolloutPhase.IN_PROGRESS, RolloutPhase.IN_PROGRESS, 1000, "operator", null,
                java.time.Instant.ofEpochMilli(1L));
    }

    @Test
    void recordsSuccessfulMutationWithoutAFalseFailure() {
        RolloutStore repository = mock(RolloutStore.class);
        DeploymentOperationMetrics metrics = new DeploymentOperationMetrics();
        RolloutService service = service(repository, metrics);
        CreateRolloutCommand command = CreateRolloutCommand
            .allAtOnce(ProcessRef.alias("default", "order.flow", "production"),
                    ProcessRef.version("default", "order.flow", "v2"), 0L)
            .idempotencyKey("create")
            .actor("alice")
            .build();
        ProcessRollout expected = receipt(RolloutCreateRequest.deploy(command));
        when(repository.create(any(RolloutCreateRequest.class))).thenReturn(expected);

        assertThat(service.create(command)).isSameAs(expected);
        assertThat(metrics.count(Operation.CREATE_ROLLOUT, Outcome.SUCCESS)).isEqualTo(1L);
        assertThat(metrics.count(Operation.CREATE_ROLLOUT, Outcome.FAILURE)).isZero();
    }

    private static ProcessRollout receipt(RolloutCreateRequest request) {
        var alias = ProcessRef.alias(request.getNamespace(), request.getCode(), request.getAlias());
        boolean retiring = request.getOperationKind() == RolloutOperationKind.RETIRE;
        boolean canary = request.getStrategy() == RolloutStrategy.CANARY;
        Instant now = Instant.ofEpochMilli(1);
        return ProcessRollout
            .builder()
            .id("rollout-receipt")
            .alias(alias)
            .baselineVersion(
                    request.getExpectedAliasRevision() == 0 ? null : ProcessRef.version(alias.namespace(), alias.code(),
                            "baseline"))
            .targetVersion(
                    retiring ? null : ProcessRef.version(alias.namespace(), alias.code(), request.getTargetVersion()))
            .baseAliasRevision(request.getExpectedAliasRevision())
            .aliasRevision(request.getExpectedAliasRevision() + 1)
            .strategy(request.getStrategy())
            .phase(canary ? RolloutPhase.IN_PROGRESS : RolloutPhase.COMPLETED)
            .targetWeightBps(retiring ? 0 : canary ? request.getCanaryWeightBps() : 10_000)
            .targeting(request.getTargeting())
            .rolloutRevision(1)
            .idempotencyKey(request.getIdempotencyKey())
            .operationKind(request.getOperationKind())
            .requestFingerprint("a".repeat(64))
            .createdBy(request.getActor())
            .notes(request.getNotes())
            .createdAt(now)
            .updatedAt(now)
            .completedAt(canary ? null : now)
            .build();
    }

    @Test
    void rejectsForeignCreationAndRetirementReceiptsWithoutClaimingRollback() {
        RolloutStore repository = mock(RolloutStore.class);
        RolloutService service = service(repository, new DeploymentOperationMetrics());
        var alias = ProcessRef.alias("default", "order.flow", "production");
        var command = CreateRolloutCommand
            .allAtOnce(alias, ProcessRef.version("default", "order.flow", "v2"), 0)
            .idempotencyKey("key")
            .actor("alice")
            .build();
        var foreign = CreateRolloutCommand
            .allAtOnce(ProcessRef.alias("other", "order.flow", "production"),
                    ProcessRef.version("other", "order.flow", "v2"), 0)
            .idempotencyKey("key")
            .actor("alice")
            .build();
        when(repository.create(any())).thenReturn(receipt(RolloutCreateRequest.deploy(foreign)));
        assertUnknownReceipt(() -> service.create(command));
        assertUnknownReceipt(() -> service.retire(new RetireAliasCommand(alias, 1, "retire", "alice", null)));
        when(repository.create(any())).thenReturn(null);
        assertUnknownReceipt(() -> service.create(command));
    }

    @Test
    void rejectsMutationReceiptWithWrongIdentityRevisionPhaseOrWeight() {
        RolloutStore repository = mock(RolloutStore.class);
        RolloutService service = service(repository, new DeploymentOperationMetrics());
        var update = new UpdateCanaryWeightCommand("rollout-1", 2000, 2, "alice");
        var promote = new PromoteRolloutCommand("rollout-1", 2, "alice");
        var abort = new AbortRolloutCommand("rollout-1", 2, "alice", null);
        var wrong = mock(ProcessRollout.class);
        when(wrong.getId()).thenReturn("other");
        when(repository.updateCanary(update)).thenReturn(wrong);
        when(repository.promote(promote)).thenReturn(wrong);
        when(repository.abort(abort)).thenReturn(wrong);
        assertUnknownReceipt(() -> service.updateCanary(update));
        assertUnknownReceipt(() -> service.promote(promote));
        assertUnknownReceipt(() -> service.abort(abort));
        when(wrong.getId()).thenReturn("rollout-1");
        when(wrong.getStrategy()).thenReturn(RolloutStrategy.CANARY);
        when(wrong.getRolloutRevision()).thenReturn(2L);
        assertUnknownReceipt(() -> service.updateCanary(update));
        when(wrong.getRolloutRevision()).thenReturn(3L);
        when(wrong.getPhase()).thenReturn(RolloutPhase.IN_PROGRESS);
        when(wrong.getTargetWeightBps()).thenReturn(1000);
        assertUnknownReceipt(() -> service.updateCanary(update));
        when(wrong.getTargetWeightBps()).thenReturn(2000);
        assertThat(service.updateCanary(update)).isSameAs(wrong);
    }

    private static void assertUnknownReceipt(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(DeploymentException.class, failure -> {
            assertThat(failure.getErrorCode()).isEqualTo(DeploymentErrorCode.STORAGE_ERROR);
            assertThat(failure.getCommitOutcome()).isEqualTo(DeploymentException.CommitOutcome.UNKNOWN);
        });
    }

    @ParameterizedTest
    @MethodSource("mutationOperations")
    void unexpectedMutationFailuresRetainUnknownCommitOutcome(Operation operation) {
        RolloutStore repository = mock(RolloutStore.class);
        DeploymentOperationMetrics metrics = new DeploymentOperationMetrics();
        RolloutService service = service(repository, metrics);
        IllegalStateException failure = new IllegalStateException("Response lost after provider mutation");
        failMutations(repository, failure);
        Runnable mutation = mutation(service, repository, operation);

        assertThatThrownBy(mutation::run).isInstanceOfSatisfying(DeploymentException.class, error -> {
            assertThat(error.getErrorCode()).isEqualTo(DeploymentErrorCode.INTERNAL_ERROR);
            assertThat(error.getCommitOutcome()).isEqualTo(DeploymentException.CommitOutcome.UNKNOWN);
            assertThat(error.getCause()).isSameAs(failure);
        });
        assertThat(metrics.count(operation, Outcome.SUCCESS)).isZero();
        assertThat(metrics.count(operation, Outcome.FAILURE)).isEqualTo(1L);
    }

    @ParameterizedTest
    @MethodSource("knownMutationFailures")
    void domainMutationFailuresPreserveTheirCommitKnowledge(Operation operation,
            DeploymentException.CommitOutcome outcome) {
        RolloutStore repository = mock(RolloutStore.class);
        DeploymentOperationMetrics metrics = new DeploymentOperationMetrics();
        RolloutService service = service(repository, metrics);
        IllegalStateException cause = new IllegalStateException("Provider failure");
        DeploymentException failure = DeploymentException
            .builder(DeploymentErrorCode.STORAGE_ERROR, "Authoritative provider failure", cause)
            .namespace("default")
            .code("order.flow")
            .alias("production")
            .build()
            .withCommitOutcome(outcome);
        failMutations(repository, failure);
        Runnable mutation = mutation(service, repository, operation);

        assertThatThrownBy(mutation::run).isSameAs(failure);
        assertThat(failure.getErrorCode()).isEqualTo(DeploymentErrorCode.STORAGE_ERROR);
        assertThat(failure.getCommitOutcome()).isEqualTo(outcome);
        assertThat(failure.getCause()).isSameAs(cause);
        assertThat(metrics.count(operation, Outcome.SUCCESS)).isZero();
        assertThat(metrics.count(operation, Outcome.FAILURE)).isEqualTo(1L);
    }

    private static Stream<Operation> mutationOperations() {
        return Stream.of(Operation.CREATE_ROLLOUT, Operation.RETIRE, Operation.UPDATE_CANARY, Operation.PROMOTE,
                Operation.ABORT, Operation.ROLLBACK);
    }

    private static Stream<Arguments> knownMutationFailures() {
        return mutationOperations()
            .flatMap(operation -> Arrays
                .stream(DeploymentException.CommitOutcome.values())
                .map(outcome -> Arguments.of(operation, outcome)));
    }

    private static void failMutations(RolloutStore repository, RuntimeException failure) {
        when(repository.create(any())).thenThrow(failure);
        when(repository.updateCanary(any())).thenThrow(failure);
        when(repository.promote(any())).thenThrow(failure);
        when(repository.abort(any())).thenThrow(failure);
    }

    private static Runnable mutation(RolloutService service, RolloutStore repository, Operation operation) {
        var alias = ProcessRef.alias("default", "order.flow", "production");
        var target = ProcessRef.version("default", "order.flow", "v2");
        return switch (operation) {
            case CREATE_ROLLOUT -> () -> service.create(CreateRolloutCommand
                .allAtOnce(alias, target, 7L)
                .idempotencyKey("create")
                .actor("alice")
                .build());
            case RETIRE -> () -> service.retire(new RetireAliasCommand(alias, 7L, "retire", "alice", null));
            case UPDATE_CANARY -> () -> service.updateCanary(
                    new UpdateCanaryWeightCommand("rollout-1", 2000, 2L, "alice"));
            case PROMOTE -> () -> service.promote(new PromoteRolloutCommand("rollout-1", 2L, "alice"));
            case ABORT -> () -> service.abort(new AbortRolloutCommand("rollout-1", 2L, "alice", null));
            case ROLLBACK -> {
                var source = receipt(RolloutCreateRequest.deploy(CreateRolloutCommand
                    .allAtOnce(alias, target, 7L)
                    .idempotencyKey("source")
                    .actor("alice")
                    .build()));
                when(repository.find(source.getId())).thenReturn(Optional.of(source));
                yield () -> service.rollback(new RollbackRolloutCommand(source.getId(), 8L, "rollback", "alice"));
            }
            default -> throw new IllegalArgumentException("Not a rollout mutation: " + operation);
        };
    }

    @Test
    void rollbackCreatesANewScopedRolloutFromTheCapturedBaseline() {
        RolloutStore repository = mock(RolloutStore.class);
        DeploymentOperationMetrics metrics = new DeploymentOperationMetrics();
        RolloutService service = service(repository, metrics);
        ProcessRollout source = mock(ProcessRollout.class);
        ProcessRollout created = receipt(RolloutCreateRequest.rollback("rollback-key",
                ProcessRef.alias("default", "order.flow", "production"),
                ProcessRef.version("default", "order.flow", "v1"), 7L, "alice", "Rollback of rollout-1"));
        when(source.getId()).thenReturn("rollout-1");
        when(source.getAlias()).thenReturn(ProcessRef.alias("default", "order.flow", "production"));
        when(source.getBaselineVersion()).thenReturn(ProcessRef.version("default", "order.flow", "v1"));
        when(source.getPhase()).thenReturn(RolloutPhase.COMPLETED);
        when(source.getAliasRevision()).thenReturn(7L);
        when(repository.find("rollout-1")).thenReturn(Optional.of(source));
        when(repository.create(any(RolloutCreateRequest.class))).thenReturn(created);

        ProcessRollout result = service.rollback(new RollbackRolloutCommand("rollout-1", 7L, "rollback-key", "alice"));

        assertThat(result).isSameAs(created);
        ArgumentCaptor<RolloutCreateRequest> request = ArgumentCaptor.forClass(RolloutCreateRequest.class);
        verify(repository).create(request.capture());
        assertThat(request.getValue().getOperationKind()).isEqualTo(RolloutOperationKind.ROLLBACK);
        assertThat(request.getValue().getTargetVersion()).isEqualTo("v1");
        assertThat(request.getValue().getExpectedAliasRevision()).isEqualTo(7L);
        assertThat(request.getValue().getActor()).isEqualTo("alice");
        assertThat(metrics.count(Operation.ROLLBACK, Outcome.SUCCESS)).isEqualTo(1L);
    }

    @Test
    void rollbackRejectsANonCompletedSourceWithoutImplicitMutation() {
        RolloutStore repository = mock(RolloutStore.class);
        DeploymentOperationMetrics metrics = new DeploymentOperationMetrics();
        RolloutService service = service(repository, metrics);
        ProcessRollout source = mock(ProcessRollout.class);
        when(source.getId()).thenReturn("rollout-1");
        when(source.getPhase()).thenReturn(RolloutPhase.IN_PROGRESS);
        when(repository.find("rollout-1")).thenReturn(Optional.of(source));

        assertThatThrownBy(() -> service.rollback(new RollbackRolloutCommand("rollout-1", 7L, "rollback-key", "alice")))
            .hasMessageContaining("Only a completed rollout");
        verify(repository, never()).create(any());
        assertThat(metrics.count(Operation.ROLLBACK, Outcome.FAILURE)).isEqualTo(1L);
    }

    @Test
    void rollbackUsesTheCallersCurrentAliasRevisionInsteadOfTheHistoricalSourceRevision() {
        RolloutStore repository = mock(RolloutStore.class);
        DeploymentOperationMetrics metrics = new DeploymentOperationMetrics();
        RolloutService service = service(repository, metrics);
        ProcessRollout source = mock(ProcessRollout.class);
        ProcessRollout created = receipt(RolloutCreateRequest.rollback("rollback-key",
                ProcessRef.alias("default", "order.flow", "production"),
                ProcessRef.version("default", "order.flow", "v1"), 7L, "alice", "Rollback of rollout-1"));
        when(source.getId()).thenReturn("rollout-1");
        when(source.getAlias()).thenReturn(ProcessRef.alias("default", "order.flow", "production"));
        when(source.getPhase()).thenReturn(RolloutPhase.COMPLETED);
        when(source.getBaselineVersion()).thenReturn(ProcessRef.version("default", "order.flow", "v1"));
        when(source.getAliasRevision()).thenReturn(6L);
        when(repository.find("rollout-1")).thenReturn(Optional.of(source));
        when(repository.create(any(RolloutCreateRequest.class))).thenReturn(created);

        ProcessRollout result = service.rollback(new RollbackRolloutCommand("rollout-1", 7L, "rollback-key", "alice"));

        assertThat(result).isSameAs(created);
        ArgumentCaptor<RolloutCreateRequest> request = ArgumentCaptor.forClass(RolloutCreateRequest.class);
        verify(repository).create(request.capture());
        assertThat(request.getValue().getExpectedAliasRevision()).isEqualTo(7L);
        assertThat(metrics.count(Operation.ROLLBACK, Outcome.SUCCESS)).isEqualTo(1L);
    }

    @Test
    void retirementCommitsATombstoneWithoutReadingOrProjectingAnArtifact() {
        RolloutStore repository = mock(RolloutStore.class);
        ProcessVersionStore versions = mock(ProcessVersionStore.class);
        ArtifactProjectionCoordinator artifacts = mock(ArtifactProjectionCoordinator.class);
        DeploymentOperationMetrics metrics = new DeploymentOperationMetrics();
        var alias = ProcessRef.alias("default", "order.flow", "production");
        var command = new RetireAliasCommand(alias, 7L, "retire-key", "alice", "retire obsolete entry");
        var expected = receipt(RolloutCreateRequest.retire(command));
        when(repository.create(any(RolloutCreateRequest.class))).thenReturn(expected);
        RolloutService service = new RolloutService(repository, versions, artifacts, metrics);

        assertThat(service.retire(command)).isSameAs(expected);
        assertThat(service.retire(command)).isSameAs(expected);
        assertThat(expected.getOperationKind()).isEqualTo(RolloutOperationKind.RETIRE);
        assertThat(expected.getTargetVersion()).isNull();
        assertThat(expected.getAliasRevision()).isEqualTo(8L);
        assertThat(expected.getPhase()).isEqualTo(RolloutPhase.COMPLETED);
        assertThat(expected.getTargetWeightBps()).isZero();
        verifyNoInteractions(versions, artifacts);
        assertThat(metrics.count(Operation.RETIRE, Outcome.SUCCESS)).isEqualTo(2L);
    }

    @Test
    void committedCreationReplaysWithoutReadingOrDeliveringAnArtifact() {
        RolloutStore repository = mock(RolloutStore.class);
        ProcessVersionStore versions = mock(ProcessVersionStore.class);
        ArtifactProjectionCoordinator artifacts = mock(ArtifactProjectionCoordinator.class);
        ProcessRef.Alias alias = ProcessRef.alias("default", "order.flow", "production");
        ProcessRef.Version target = ProcessRef.version("default", "order.flow", "v2");
        CreateRolloutCommand command =
                CreateRolloutCommand
            .allAtOnce(alias, target, 7L)
            .idempotencyKey("create-key")
            .actor("alice")
            .build();
        ProcessRollout committed = receipt(RolloutCreateRequest.deploy(command));
        when(repository.findReplay(any())).thenReturn(Optional.of(committed));
        RolloutService service = new RolloutService(repository, versions, artifacts, new DeploymentOperationMetrics());

        assertThat(service.create(command)).isSameAs(committed);
        verifyNoInteractions(versions, artifacts);
        verify(repository, never()).create(any());
    }

    @Test
    void committedCanaryReplayCanHaveAdvancedAndStillMustMatchTheOriginalIntent() {
        RolloutStore repository = mock(RolloutStore.class);
        ProcessVersionStore versions = mock(ProcessVersionStore.class);
        ArtifactProjectionCoordinator artifacts = mock(ArtifactProjectionCoordinator.class);
        var alias = ProcessRef.alias("default", "order.flow", "production");
        var target = ProcessRef.version("default", "order.flow", "v2");
        var command =
                CreateRolloutCommand.canary(alias, target, 1000, 7L).idempotencyKey("canary").actor("alice").build();
        Instant now = Instant.ofEpochMilli(1);
        var advanced = ProcessRollout
            .builder()
            .id("rollout-advanced")
            .alias(alias)
            .baselineVersion(ProcessRef.version("default", "order.flow", "v1"))
            .targetVersion(target)
            .baseAliasRevision(7)
            .aliasRevision(9)
            .strategy(RolloutStrategy.CANARY)
            .phase(RolloutPhase.COMPLETED)
            .targetWeightBps(10_000)
            .rolloutRevision(2)
            .idempotencyKey("canary")
            .operationKind(RolloutOperationKind.DEPLOY)
            .requestFingerprint("a".repeat(64))
            .createdBy("alice")
            .createdAt(now)
            .updatedAt(now)
            .completedAt(now)
            .build();
        when(repository.findReplay(any())).thenReturn(Optional.of(advanced));
        RolloutService service = new RolloutService(repository, versions, artifacts, new DeploymentOperationMetrics());
        assertThat(service.create(command)).isSameAs(advanced);
        var differentActor =
                CreateRolloutCommand.canary(alias, target, 1000, 7L).idempotencyKey("canary").actor("bob").build();
        assertThatThrownBy(() -> service.create(differentActor))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(DeploymentErrorCode.STORAGE_ERROR);
                assertThat(failure.getCommitOutcome()).isEqualTo(DeploymentException.CommitOutcome.NOT_COMMITTED);
            });
        verifyNoInteractions(versions, artifacts);
        verify(repository, never()).create(any());
    }

    @Test
    void committedRollbackReplaysWithoutRedeliveringTheCapturedBaseline() {
        RolloutStore repository = mock(RolloutStore.class);
        ProcessVersionStore versions = mock(ProcessVersionStore.class);
        ArtifactProjectionCoordinator artifacts = mock(ArtifactProjectionCoordinator.class);
        ProcessRef.Alias alias = ProcessRef.alias("default", "order.flow", "production");
        ProcessRef.Version baseline = ProcessRef.version("default", "order.flow", "v1");
        ProcessRollout source = mock(ProcessRollout.class);
        ProcessRollout committed =
                receipt(RolloutCreateRequest.rollback("rollback-key", alias, baseline, 8L, "alice", "Rollback of source"));
        when(source.getId()).thenReturn("source");
        when(source.getAlias()).thenReturn(alias);
        when(source.getPhase()).thenReturn(RolloutPhase.COMPLETED);
        when(source.getBaselineVersion()).thenReturn(baseline);
        when(repository.find("source")).thenReturn(Optional.of(source));
        when(repository.findReplay(any())).thenReturn(Optional.of(committed));
        RolloutService service = new RolloutService(repository, versions, artifacts, new DeploymentOperationMetrics());

        assertThat(service.rollback(new RollbackRolloutCommand("source", 8L, "rollback-key", "alice"))).isSameAs(
                committed);
        verifyNoInteractions(versions, artifacts);
        verify(repository, never()).create(any());
    }

    @Test
    void failedArtifactProjectionDoesNotCreateARoute() {
        RolloutStore repository = mock(RolloutStore.class);
        ProcessVersionStore versionRepository = mock(ProcessVersionStore.class);
        ArtifactProjectionCoordinator artifactCoordinator = mock(ArtifactProjectionCoordinator.class);
        DeploymentOperationMetrics metrics = new DeploymentOperationMetrics();
        ProcessVersionRecord version = mock(ProcessVersionRecord.class);
        CreateRolloutCommand command = mock(CreateRolloutCommand.class);
        DeploymentException failure =
                DeploymentException.of(DeploymentErrorCode.ARTIFACT_PROJECTION_FAILED, "artifact transport unavailable");
        when(command.getAlias()).thenReturn(ProcessRef.alias("default", "order.flow", "production"));
        when(command.getTargetVersion()).thenReturn(ProcessRef.version("default", "order.flow", "v2"));
        when(version.getRef()).thenReturn(ProcessRef.version("default", "order.flow", "v2"));
        when(versionRepository.find("default", "order.flow", "v2")).thenReturn(Optional.of(version));
        doThrow(failure).when(artifactCoordinator).ensureProjected(version);
        RolloutService service = new RolloutService(repository, versionRepository, artifactCoordinator, metrics);

        assertThatThrownBy(() -> service.create(command)).isInstanceOfSatisfying(DeploymentException.class, error -> {
            assertThat(error.getErrorCode()).isEqualTo(failure.getErrorCode());
            assertThat(error.getCommitOutcome()).isEqualTo(DeploymentException.CommitOutcome.NOT_COMMITTED);
        });
        verify(repository, never()).create(any());
        assertThat(metrics.count(Operation.CREATE_ROLLOUT, Outcome.FAILURE)).isEqualTo(1L);
    }
}
