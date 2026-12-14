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

import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessIdentifiers;
import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.deploy.api.command.PublishProcessVersionCommand;
import com.alibaba.compileflow.deploy.api.version.ProcessPublicationPreview;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.release.DeploymentAuditConstraints;
import com.alibaba.compileflow.deploy.api.release.ReleaseMetadata;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionRecord;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionStore;
import com.alibaba.compileflow.deploy.protocol.ProcessArtifactCodec;
import com.alibaba.compileflow.deploy.controlplane.validation.ProcessPublicationValidator;
import com.alibaba.compileflow.deploy.controlplane.validation.ProcessPublicationValidation;
import com.alibaba.compileflow.deploy.api.artifact.ProcessCallBinding;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Creates immutable published-version facts without installing a node-local runtime.
 *
 * @author yusu
 */
public final class VersionPublicationService {
    private static final int MAX_VALIDATION_DETAIL_CHARS = 512;
    private final ProcessVersionStore repository;
    private final ProcessPublicationValidator publicationValidator;
    private final int maxDefinitionBytes;
    private final Optional<ReleasePolicy> releasePolicy;

    public VersionPublicationService(ProcessVersionStore repository, ProcessPublicationValidator publicationValidator,
            int maxDefinitionBytes) {
        this(repository, publicationValidator, maxDefinitionBytes, Optional.empty());
    }

    /**
     * Checks new candidates on preview and on publication, before any immutable Version is saved.
     *
     * @param repository authority for immutable Versions and exact call targets
     * @param publicationValidator validator supplying source-derived calls
     * @param maxDefinitionBytes maximum size of the UTF-8 definition
     * @param policy required host decision for every new candidate
     */
    public VersionPublicationService(ProcessVersionStore repository, ProcessPublicationValidator publicationValidator,
            int maxDefinitionBytes, ReleasePolicy policy) {
        this(repository, publicationValidator, maxDefinitionBytes, Optional.of(policy));
    }

    private VersionPublicationService(ProcessVersionStore repository, ProcessPublicationValidator publicationValidator,
            int maxDefinitionBytes, Optional<ReleasePolicy> releasePolicy) {
        this.releasePolicy = releasePolicy;
        this.repository = Objects.requireNonNull(repository, "repository");
        this.publicationValidator = Objects.requireNonNull(publicationValidator, "publicationValidator");
        if (maxDefinitionBytes <= 0) {
            throw new IllegalArgumentException("maxDefinitionBytes must be positive");
        }
        this.maxDefinitionBytes = maxDefinitionBytes;
    }

    private static String validationFailureMessage(ProcessPreflightReport report) {
        String detail = report
            .getItems()
            .stream()
            .filter(item -> item.getStatus() != ProcessPreflightReport.ItemStatus.PASS)
            .map(ProcessPreflightReport.Item::getMessage)
            .filter(message -> message != null && !message.isBlank())
            .findFirst()
            .map(String::trim)
            .orElse(null);
        if (detail == null) {
            return "Process definition failed publication validation";
        }
        if (detail.codePointCount(0, detail.length()) > MAX_VALIDATION_DETAIL_CHARS) {
            detail = UnicodeText.truncateCodePoints(detail, MAX_VALIDATION_DETAIL_CHARS) + "...";
        }
        return "Process definition failed publication validation: " + detail;
    }

    public ProcessVersionRecord publish(ProcessRef.Version ref, ProcessDefinition.Inline definition,
            Map<String, String> metadata, String actor) {
        return publish(ref, definition, null, metadata, actor);
    }

    public ProcessVersionRecord publish(ProcessRef.Version ref, ProcessDefinition.Inline definition,
            String expectedArtifactDigest, Map<String, String> metadata, String actor) {
        Prepared prepared = prepare(ref, definition, expectedArtifactDigest, metadata, actor);
        ProcessVersionRecord candidate = prepared.version();
        if (prepared.alreadyPublished()) {
            return candidate;
        }
        // The Store owns the immutable winner and commit knowledge once a write is attempted.
        ProcessVersionRecord stored = repository.save(candidate);
        DeploymentStoreResults.require(stored != null && ref.equals(stored.getRef())
                && definition.equals(stored.getProcessDefinition())
                && candidate.getArtifactDigest().equals(stored.getArtifactDigest()),
                "Store returned a different immutable published Version");
        return stored;
    }

    ProcessPublicationPreview preview(PublishProcessVersionCommand command) {
        Prepared prepared = prepare(command.getRef(), command.getDefinition(), command.getExpectedArtifactDigest(),
                command.getMetadata(), command.getActor());
        ProcessVersionRecord version = prepared.version();
        return new ProcessPublicationPreview(version.getRef(), version.getArtifactDigest(), version.getCallBindings(),
                prepared.alreadyPublished());
    }

    private record Prepared(ProcessVersionRecord version, boolean alreadyPublished) {}

    private Prepared prepare(ProcessRef.Version ref, ProcessDefinition.Inline definition, String expectedArtifactDigest,
            Map<String, String> metadata, String actor) {
        ProcessRef.Version versionRef = Objects.requireNonNull(ref, "ref");
        ProcessDefinition.Inline source = Objects.requireNonNull(definition, "definition");
        try {
            if (!versionRef.code().equals(source.code())) {
                throw DeploymentException.fromRef(DeploymentErrorCode.INVALID_ARGUMENT,
                        "Version reference and definition code must match", versionRef);
            }
            byte[] contentBytes = source.content().getBytes(StandardCharsets.UTF_8);
            if (contentBytes.length > maxDefinitionBytes) {
                throw DeploymentException.fromRef(DeploymentErrorCode.INVALID_ARGUMENT,
                        "Process definition exceeds the publication size limit of " + maxDefinitionBytes + " bytes",
                        versionRef);
            }

            String normalizedActor;
            String normalizedExpectedDigest;
            Map<String, String> immutableMetadata;
            try {
                normalizedActor = DeploymentAuditConstraints.requireActor(actor);
                normalizedExpectedDigest = ProcessIdentifiers.optionalSha256(expectedArtifactDigest,
                        "expectedArtifactDigest");
                immutableMetadata = new LinkedHashMap<>(ReleaseMetadata.immutableCopy(metadata));
            } catch (IllegalArgumentException failure) {
                throw DeploymentException.fromRef(DeploymentErrorCode.INVALID_ARGUMENT, failure.getMessage(), versionRef);
            }

            ProcessVersionRecord existing = DeploymentStoreResults.version(repository, versionRef).orElse(null);
            if (existing != null) {
                if (!existing.getProcessDefinition().equals(source)) {
                    throw DeploymentException.fromRef(DeploymentErrorCode.VERSION_CONFLICT,
                            "Process Version is already published with a different definition", versionRef);
                }
                requireExpectedDigest(versionRef, normalizedExpectedDigest, existing.getArtifactDigest());
                return new Prepared(existing, true);
            }

            List<ProcessCallBinding> callBindings = validateDefinition(versionRef, source);
            Map<String, ProcessRef.Version> targets =
                    callBindings
                .stream()
                .collect(Collectors.toMap(ProcessCallBinding::callSiteId, ProcessCallBinding::target));
            String digest = ProcessArtifactDigest.compute(source, targets);
            requireExpectedDigest(versionRef, normalizedExpectedDigest, digest);

            long createdAt = repository.currentTimeMillis();
            ProcessVersionRecord candidate = ProcessVersionRecord
                .builder()
                .namespace(versionRef.namespace())
                .code(versionRef.code())
                .version(versionRef.version())
                .processDefinition(source)
                .artifactDigest(digest)
                .callBindings(callBindings)
                .metadata(immutableMetadata)
                .actor(normalizedActor)
                .createdAt(createdAt)
                .build();
            try {
                // Publication is immutable even when no artifact projection is currently configured.
                ProcessArtifactCodec.artifactJson(candidate.toArtifact());
            } catch (IllegalArgumentException failure) {
                throw DeploymentException.fromRef(DeploymentErrorCode.INVALID_ARGUMENT, failure.getMessage(), versionRef,
                        failure);
            }
            releasePolicy.ifPresent(policy -> ReleaseAdmission.check(repository, candidate, policy));
            return new Prepared(candidate, false);
        } catch (DeploymentException failure) {
            throw failure.withCommitOutcome(DeploymentException.CommitOutcome.NOT_COMMITTED);
        } catch (RuntimeException failure) {
            throw DeploymentException
                .fromRef(DeploymentErrorCode.INTERNAL_ERROR, "Could not prepare Process Version publication", versionRef,
                        failure)
                .withCommitOutcome(DeploymentException.CommitOutcome.NOT_COMMITTED);
        }
    }

    private static void requireExpectedDigest(ProcessRef.Version ref, String expected, String actual) {
        if (expected != null && !Objects.equals(expected, actual)) {
            throw DeploymentException.fromRef(DeploymentErrorCode.ARTIFACT_DIGEST_MISMATCH,
                    "Provided artifact digest does not match the executable process artifact", ref);
        }
    }

    private List<ProcessCallBinding> validateDefinition(ProcessRef.Version ref, ProcessDefinition.Inline definition) {
        ProcessPublicationValidation validation;
        try {
            validation = Objects.requireNonNull(publicationValidator.validate(ref, definition),
                    "ProcessPublicationValidator must return a validation result");
        } catch (ProcessPublicationValidator.NonVersionedCallException failure) {
            throw DeploymentException
                .fromRef(DeploymentErrorCode.INVALID_ARGUMENT, failure.getMessage(), ref, failure)
                .withCallSite(failure.callSiteId(), null);
        } catch (IllegalArgumentException failure) {
            throw DeploymentException.fromRef(DeploymentErrorCode.INVALID_ARGUMENT, failure.getMessage(), ref, failure);
        } catch (RuntimeException failure) {
            throw DeploymentException.fromRef(DeploymentErrorCode.INTERNAL_ERROR,
                    "Process definition publication validation could not be completed", ref, failure);
        }
        ProcessPreflightReport report = validation.report();
        if (!definition.code().equals(report.getCode())) {
            throw DeploymentException.fromRef(DeploymentErrorCode.INTERNAL_ERROR,
                    "Process definition publication validation returned a report for a different process code", ref);
        }
        if (report.getOverallStatus() != ProcessPreflightReport.OverallStatus.PASS) {
            throw DeploymentException.fromRef(DeploymentErrorCode.INVALID_ARGUMENT, validationFailureMessage(report),
                    ref);
        }
        Set<ProcessRef.Version> verifiedTargets = new HashSet<>();
        for (ProcessCallBinding binding : validation.callBindings()) {
            ProcessRef.Version target = binding.target();
            if (!ref.namespace().equals(target.namespace())) {
                throw DeploymentException.fromRef(DeploymentErrorCode.INVALID_ARGUMENT,
                        "Published Process call must inherit the caller namespace", ref);
            }
            // With a host policy, resolve direct and transitive targets together, once per exact Version.
            if (releasePolicy.isEmpty() && verifiedTargets.add(target)) {
                DeploymentStoreResults
                    .version(repository, target)
                    .orElseThrow(() -> DeploymentException
                        .fromRef(DeploymentErrorCode.DEPENDENCY_NOT_FOUND,
                                "Published called-Process version does not exist: " + target, ref)
                        .withCallSite(binding.callSiteId(), target));
            }
        }
        return validation.callBindings();
    }
}
