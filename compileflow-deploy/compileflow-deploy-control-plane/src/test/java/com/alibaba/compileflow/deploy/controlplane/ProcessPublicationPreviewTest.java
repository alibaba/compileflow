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
import static org.mockito.Mockito.CALLS_REAL_METHODS;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.api.artifact.ProcessCallBinding;
import com.alibaba.compileflow.deploy.api.command.PublishProcessVersionCommand;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.version.ProcessPublicationPreview;
import com.alibaba.compileflow.deploy.controlplane.observability.DeploymentOperationMetrics;
import com.alibaba.compileflow.deploy.controlplane.projection.ArtifactProjectionCoordinator;
import com.alibaba.compileflow.deploy.controlplane.validation.ProcessPublicationValidation;
import com.alibaba.compileflow.deploy.controlplane.validation.ProcessPublicationValidator;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasStore;
import com.alibaba.compileflow.deploy.testkit.InMemoryProcessVersionStore;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class ProcessPublicationPreviewTest {
    private static final ProcessRef.Version ROOT = ProcessRef.version("tenant", "order", "v1");
    private static final ProcessRef.Version CHILD = ProcessRef.version("tenant", "pricing", "v2");
    private static final ProcessDefinition.Inline SOURCE =
            ProcessDefinition.inline(ProcessModelType.TBBPM, ROOT.code(), "<order/>");
    private static final PublishProcessVersionCommand REQUEST =
            new PublishProcessVersionCommand(ROOT, SOURCE, "alice", Map.of("reason", "release"));
    private final InMemoryProcessVersionStore versions = spy(new InMemoryProcessVersionStore());
    private final ArtifactProjectionCoordinator projections = mock(ArtifactProjectionCoordinator.class);
    private final DeploymentOperationMetrics metrics = mock(DeploymentOperationMetrics.class);
    private final RolloutService rollouts = mock(RolloutService.class);
    private final ProcessAliasStore aliases = mock(ProcessAliasStore.class);
    private final RoutingStatePropagator routes = mock(RoutingStatePropagator.class);
    private final ProcessPublicationValidator validator = mock(ProcessPublicationValidator.class);
    private final ProcessDeploymentService service = new DefaultProcessDeploymentService(new VersionPublicationService(versions,
                    validator, 1024), projections, metrics, rollouts, versions, aliases, Optional.of(routes));

    private static ProcessPublicationValidation valid(String code, List<ProcessCallBinding> bindings) {
        var report = ProcessPreflightReport
            .builder()
            .code(code)
            .addItem(ProcessPreflightReport.ItemType.LINT, ProcessPreflightReport.ItemStatus.PASS, 0, "ok")
            .build();
        return new ProcessPublicationValidation(report, bindings);
    }

    private void publishChild() {
        new VersionPublicationService(versions, (ref, definition) -> valid(ref.code(), List.of()), 1024)
            .publish(CHILD, ProcessDefinition.inline(ProcessModelType.BPMN, CHILD.code(), "<child/>"), Map.of(), "alice");
        clearInvocations(versions);
    }

    private void verifyReadOnly() {
        verify(versions, never()).save(any());
        verifyNoInteractions(projections, rollouts, metrics, aliases, routes);
    }

    @Test
    void olderImplementationsExplicitlyRejectPreviewWithoutPublishing() {
        var original = mock(ProcessDeploymentService.class, CALLS_REAL_METHODS);
        assertThatThrownBy(() -> original.previewPublication(REQUEST)).isInstanceOf(UnsupportedOperationException.class);
        verify(original, never()).publish(any());
    }

    @Test
    void newVersionAndIdempotentReplayExposeOnlyTheExactArtifactAndDirectCalls() {
        publishChild();
        var calls = List.of(new ProcessCallBinding("first", CHILD), new ProcessCallBinding("second", CHILD));
        when(validator.validate(ROOT, SOURCE)).thenReturn(valid(ROOT.code(), calls));
        String digest = ProcessArtifactDigest.compute(SOURCE, Map.of("first", CHILD, "second", CHILD));
        var preview = service.previewPublication(REQUEST);
        assertThat(preview).isEqualTo(new ProcessPublicationPreview(ROOT, digest, calls, false));
        assertThatThrownBy(() -> preview.callBindings().clear()).isInstanceOf(UnsupportedOperationException.class);
        verify(versions).find(CHILD.namespace(), CHILD.code(), CHILD.version());
        verifyReadOnly();

        var published = service.publish(REQUEST);
        assertThat(published.getArtifactDigest()).isEqualTo(preview.artifactDigest());
        clearInvocations(versions, projections, metrics, validator);
        var replay = new PublishProcessVersionCommand(ROOT, SOURCE, digest, "bob", Map.of("reason", "retry"));
        assertThat(service.previewPublication(replay)).isEqualTo(
                new ProcessPublicationPreview(ROOT, digest, calls, true));
        assertThat(service.getVersion(ROOT).orElseThrow().getActor()).isEqualTo("alice");
        verifyNoInteractions(validator);
        verifyReadOnly();
    }

    @Test
    void previewDoesNotReserveTheVersionOrBypassSubsequentValidation() {
        when(validator.validate(ROOT, SOURCE))
            .thenReturn(valid(ROOT.code(), List.of()),
                    valid(ROOT.code(), List.of(new ProcessCallBinding("priceOrder", CHILD))));
        assertThat(service.previewPublication(REQUEST).alreadyPublished()).isFalse();
        assertThatThrownBy(() -> service.publish(REQUEST))
            .isInstanceOfSatisfying(DeploymentException.class, ProcessPublicationPreviewTest::assertMissingChild);
        assertThatThrownBy(() -> service.previewPublication(REQUEST))
            .isInstanceOfSatisfying(DeploymentException.class, ProcessPublicationPreviewTest::assertMissingChild);
        verify(versions, never()).save(any());
        verifyNoInteractions(projections, rollouts, aliases, routes);
    }

    private static void assertMissingChild(DeploymentException failure) {
        assertThat(failure.getErrorCode()).isEqualTo(DeploymentErrorCode.DEPENDENCY_NOT_FOUND);
        assertThat(failure.getCommitOutcome()).isEqualTo(DeploymentException.CommitOutcome.NOT_COMMITTED);
        assertThat(failure.getCallSiteId()).isEqualTo("priceOrder");
        assertThat(failure.getDependency()).isEqualTo(CHILD);
        assertThat(failure.getCode()).isEqualTo(ROOT.code());
    }

    @Test
    void checksDigestOnBothPathsAndRejectsConflictingContent() {
        when(validator.validate(ROOT, SOURCE)).thenReturn(valid(ROOT.code(), List.of()));
        var wrong = new PublishProcessVersionCommand(ROOT, SOURCE, "0".repeat(64), "alice", Map.of());
        assertFailure(wrong, DeploymentErrorCode.ARTIFACT_DIGEST_MISMATCH);
        verifyReadOnly();
        service.publish(REQUEST);
        clearInvocations(versions, projections, metrics, validator);
        assertFailure(wrong, DeploymentErrorCode.ARTIFACT_DIGEST_MISMATCH);
        var changed = ProcessDefinition.inline(SOURCE.modelType(), SOURCE.code(), "<changed/>");
        assertFailure(new PublishProcessVersionCommand(ROOT, changed, "alice", Map.of()),
                DeploymentErrorCode.VERSION_CONFLICT);
        verifyNoInteractions(validator);
        verifyReadOnly();
    }

    @Test
    void rejectsOversizedSourcesAndEncodedArtifactsBeforeAnyWrite() {
        var oversized = ProcessDefinition.inline(SOURCE.modelType(), SOURCE.code(), "é".repeat(513));
        assertFailure(new PublishProcessVersionCommand(ROOT, oversized, "alice", Map.of()),
                DeploymentErrorCode.INVALID_ARGUMENT);
        verifyNoInteractions(versions, validator);
        publishChild();
        var calls = IntStream
            .range(0, 20_000)
            .mapToObj(index -> new ProcessCallBinding("call" + index, CHILD))
            .toList();
        when(validator.validate(ROOT, SOURCE)).thenReturn(valid(ROOT.code(), calls));
        assertFailure(REQUEST, DeploymentErrorCode.INVALID_ARGUMENT);
        verifyReadOnly();
    }

    @Test
    void validatorMessagesAndArbitraryDeploymentFailuresCannotSupplyTrustedLocations() {
        var unexpected = DeploymentException
            .fromRef(DeploymentErrorCode.DEPENDENCY_NOT_FOUND, "missing", ROOT)
            .withCallSite("arbitrary", CHILD);
        when(validator.validate(ROOT, SOURCE))
            .thenThrow(
                    new IllegalArgumentException(
                            "Published Process call 'fake' must declare an exact called-Process version"))
            .thenThrow(unexpected);
        assertFailure(REQUEST, DeploymentErrorCode.INVALID_ARGUMENT);
        assertFailure(REQUEST, DeploymentErrorCode.INTERNAL_ERROR);
        verifyReadOnly();
    }

    @Test
    void releasePolicyApprovesTheExactGraphIndependentlyOnPreviewAndPublishAndSkipsCommittedReplays() {
        var leaf = ProcessRef.version("tenant", "tax", "v3");
        var setup = new VersionPublicationService(versions,
                (ref, definition) -> valid(ref.code(),
                        ref.equals(CHILD) ? List.of(new ProcessCallBinding("tax", leaf)) : List.of()), 1024);
        var tax = setup.publish(leaf, ProcessDefinition.inline(ProcessModelType.TBBPM, leaf.code(), "<tax/>"), Map.of(),
                "alice");
        var child = setup.publish(CHILD, ProcessDefinition.inline(ProcessModelType.TBBPM, CHILD.code(), "<price/>"),
                Map.of(), "alice");
        clearInvocations(versions);
        when(validator.validate(ROOT, SOURCE))
            .thenReturn(
                    valid(ROOT.code(),
                            List.of(new ProcessCallBinding("first", CHILD), new ProcessCallBinding("second", CHILD))));
        List<ReleaseGraph> checks = new ArrayList<>();
        var publication = new VersionPublicationService(versions, validator, 1024, graph -> {
            checks.add(graph);
            return checks.size() != 2;
        });
        var preview = publication.preview(REQUEST);
        assertThat(preview.alreadyPublished()).isFalse();
        assertThatThrownBy(() -> publication.publish(ROOT, SOURCE, Map.of(), "alice"))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(DeploymentErrorCode.INVALID_ARGUMENT);
                assertThat(failure.getCommitOutcome()).isEqualTo(DeploymentException.CommitOutcome.NOT_COMMITTED);
            });
        verifyReadOnly();
        var published = publication.publish(ROOT, SOURCE, Map.of(), "alice");
        assertThat(publication.preview(REQUEST).alreadyPublished()).isTrue();
        assertThat(publication.publish(ROOT, SOURCE, Map.of(), "bob").getActor()).isEqualTo("alice");
        assertThat(checks).hasSize(3).allSatisfy(graph -> {
            assertThat(graph.root()).isEqualTo(ROOT);
            assertThat(graph.artifacts()).containsExactly(tax.toArtifact(), child.toArtifact(), published.toArtifact());
            assertThat(graph.digest()).isEqualTo(checks.get(0).digest()).isNotEqualTo(preview.artifactDigest());
        });
        verify(versions, times(3)).find(CHILD.namespace(), CHILD.code(), CHILD.version());
        verify(versions, times(3)).find(leaf.namespace(), leaf.code(), leaf.version());
        verify(versions).save(any());
    }

    @Test
    void rejectsMissingDependenciesBeforePolicyAndKeepsTheSubmittedCallLocation() {
        var policy = mock(ReleasePolicy.class);
        var publication = new VersionPublicationService(versions, validator, 1024, policy);
        when(validator.validate(ROOT, SOURCE))
            .thenReturn(valid(ROOT.code(), List.of(new ProcessCallBinding("priceOrder", CHILD))));
        assertThatThrownBy(() -> publication.preview(REQUEST))
            .isInstanceOfSatisfying(DeploymentException.class, ProcessPublicationPreviewTest::assertMissingChild);
        verifyNoInteractions(policy);
        verifyReadOnly();
    }

    @Test
    void failingHostCannotClaimCommitOrSupplyAnUnverifiedCallSite() {
        when(validator.validate(ROOT, SOURCE)).thenReturn(valid(ROOT.code(), List.of()));
        var unexpected = DeploymentException
            .fromRef(DeploymentErrorCode.DEPENDENCY_NOT_FOUND, "host failure", ROOT)
            .withCallSite("arbitrary", CHILD)
            .withCommitOutcome(DeploymentException.CommitOutcome.COMMITTED);
        var publication = new VersionPublicationService(versions, validator, 1024, graph -> {
            throw unexpected;
        });
        assertThatThrownBy(() -> publication.publish(ROOT, SOURCE, Map.of(), "alice"))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(DeploymentErrorCode.INTERNAL_ERROR);
                assertThat(failure.getCommitOutcome()).isEqualTo(DeploymentException.CommitOutcome.NOT_COMMITTED);
                assertThat(failure.getCallSiteId()).isNull();
                assertThat(failure.getCause()).isSameAs(unexpected);
            });
        verifyReadOnly();
    }

    @Test
    void releaseGraphRejectsAlteredDigestsAndExcessiveCallSitesBeforeResolvingDependencies() {
        var corrupt = new ProcessArtifact(ROOT, SOURCE, "0".repeat(64));
        assertThatThrownBy(() -> ReleaseGraph.resolve(corrupt, target -> null))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("digest mismatch");
        var calls = IntStream
            .range(0, 4097)
            .mapToObj(i -> new ProcessCallBinding("call" + i, CHILD))
            .toList();
        var targets = calls
            .stream()
            .collect(java.util.stream.Collectors.toMap(ProcessCallBinding::callSiteId, ProcessCallBinding::target));
        var large = new ProcessArtifact(ROOT, SOURCE, ProcessArtifactDigest.compute(SOURCE, targets), calls);
        assertThatThrownBy(() -> ReleaseGraph.resolve(large, target -> {
            throw new AssertionError("Resolution should stop before any dependency read");
        }))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("call site limit");
    }

    private void assertFailure(PublishProcessVersionCommand request, DeploymentErrorCode code) {
        assertThatThrownBy(() -> service.previewPublication(request))
            .isInstanceOfSatisfying(DeploymentException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(code);
                assertThat(failure.getCommitOutcome()).isEqualTo(DeploymentException.CommitOutcome.NOT_COMMITTED);
                assertThat(failure.getCallSiteId()).isNull();
                assertThat(failure.getDependency()).isNull();
            });
    }
}
