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
package com.alibaba.compileflow.workbench.server.process;

import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.api.command.PublishProcessVersionCommand;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.release.ReleaseMetadataKeys;
import com.alibaba.compileflow.deploy.api.rollout.RolloutConstraints;
import com.alibaba.compileflow.deploy.api.version.ProcessPublicationPreview;
import com.alibaba.compileflow.deploy.api.version.PublishedProcessVersion;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightDiagnostic;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.workbench.server.api.ApiProblemException;
import com.alibaba.compileflow.workbench.server.security.ServerIdentity;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.apache.commons.lang3.StringUtils;
import org.springframework.http.HttpStatus;

/**
 * Shares request identity, draft checks and command construction between review and publication.
 * Only a publication retry can repair projection of a previously committed Version.
 */
final class DraftPublication {
    private final ProcessDefinitionPreflightService preflightService;
    private final ProcessDraftService processDraftService;
    private final ProcessDeploymentService deploymentService;
    private final ServerIdentity identity;

    DraftPublication(ProcessDefinitionPreflightService preflightService, ProcessDraftService processDraftService,
            ProcessDeploymentService deploymentService, ServerIdentity identity) {
        this.preflightService = preflightService;
        this.processDraftService = processDraftService;
        this.deploymentService = deploymentService;
        this.identity = identity;
    }

    private record Request(ProcessRef.Version ref, String revision, String changelog, String fingerprint) {}

    PublishedProcessVersion publish(String code, String idempotencyKey, PublishProcessRequest body) {
        Request request = request(code, idempotencyKey, body);
        Optional<PublishedProcessVersion> replay = deploymentService.getVersion(request.ref());
        if (replay.isPresent()) {
            PublishedProcessVersion published = replay.get();
            requireMatchingPublicationRequest(published, request.fingerprint());
            deploymentService.ensureArtifactProjected(published.getRef());
            return published;
        }
        PublishedProcessVersion published = deploymentService.publish(prepare(request));
        requireMatchingPublicationRequest(published, request.fingerprint());
        return published;
    }

    ProcessPublicationPreviewResponse preview(String code, String idempotencyKey, PublishProcessRequest body) {
        Request request = request(code, idempotencyKey, body);
        // A preview always concerns the current draft, even if this key was used previously.
        PublishProcessVersionCommand command = prepare(request);
        ProcessPublicationPreview preview;
        try {
            preview = deploymentService.previewPublication(command);
        } catch (UnsupportedOperationException unsupported) {
            throw ApiProblemException.of(HttpStatus.NOT_IMPLEMENTED, "PUBLICATION_PREVIEW_UNAVAILABLE",
                    "Publication preview unavailable", "This deployment service does not support publication preview");
        } catch (DeploymentException failure) {
            throw previewProblem(request, failure);
        }
        if (!request.ref().equals(preview.ref())) {
            throw ApiProblemException.internalError("Publication preview identity mismatch");
        }
        if (preview.alreadyPublished()) {
            // Identical XML alone does not establish that this key belongs to the same request.
            var published = deploymentService
                .getVersion(request.ref())
                .orElseThrow(() -> ApiProblemException.internalError("Published version unavailable"));
            requireMatchingPublicationRequest(published, request.fingerprint());
            if (!preview.artifactDigest().equals(published.getArtifactDigest())) {
                throw ApiProblemException.internalError("Publication preview digest mismatch");
            }
        }
        return ProcessPublicationPreviewResponse.from(preview, request.revision());
    }

    private static RuntimeException previewProblem(Request request, DeploymentException failure) {
        String site = failure.getCallSiteId();
        if (site == null || !request.ref().code().equals(failure.getCode())
                || !request.ref().namespace().equals(failure.getNamespace())
                || !request.ref().version().equals(failure.getVersion())) {
            return failure;
        }
        ApiProblemException problem;
        if (failure.getErrorCode() == DeploymentErrorCode.INVALID_ARGUMENT) {
            problem = ApiProblemException.of(HttpStatus.UNPROCESSABLE_CONTENT, "PUBLICATION_EXACT_VERSION_REQUIRED",
                    "Exact version required", "Bind the called process to an exact published version");
        } else if (failure.getErrorCode() == DeploymentErrorCode.DEPENDENCY_NOT_FOUND) {
            problem = ApiProblemException.of(HttpStatus.UNPROCESSABLE_CONTENT, "PUBLICATION_DEPENDENCY_NOT_FOUND",
                    "Missing dependency", "Publish the referenced child version before publishing this draft");
            var dependency = failure.getDependency();
            if (dependency != null && request.ref().namespace().equals(dependency.namespace())) {
                problem.getBody().setProperty("dependencyCode", dependency.code());
                problem.getBody().setProperty("dependencyVersion", dependency.version());
            }
        } else {
            return failure;
        }
        problem.getBody().setProperty("processCode", request.ref().code());
        problem.getBody().setProperty("revision", request.revision());
        if (ProcessPreflightDiagnostic.safeNodeId(site) != null) {
            problem.getBody().setProperty("nodeId", site);
        }
        return problem;
    }

    private Request request(String code, String idempotencyKey, PublishProcessRequest body) {
        if (body == null) {
            throw ApiProblemException.invalidRequest("request body is required");
        }
        String expectedRevision;
        try {
            expectedRevision = body.requireExpectedRevision();
        } catch (IllegalArgumentException failure) {
            throw ApiProblemException.invalidRequest(failure.getMessage());
        }
        String changelog = body.changelog();
        if (StringUtils.isBlank(idempotencyKey)) {
            throw ApiProblemException.invalidRequest("Idempotency-Key is required");
        }
        ProcessRef.Version ref;
        try {
            String publicationKey = RolloutConstraints.requireIdempotencyKey(idempotencyKey);
            ref = ProcessRef.version(ProcessRef.DEFAULT_NAMESPACE, code, publishVersion(code, publicationKey));
        } catch (IllegalArgumentException failure) {
            throw ApiProblemException.invalidRequest(failure.getMessage());
        }
        String requestFingerprint = publicationRequestFingerprint(code, expectedRevision, changelog);
        if (preflightService.isDurable()) {
            requestFingerprint = PublicationDigests.request(requestFingerprint, "DURABLE", "host-validation-v1");
        }
        return new Request(ref, expectedRevision, changelog, requestFingerprint);
    }

    private PublishProcessVersionCommand prepare(Request request) {
        String code = request.ref().code();
        String expectedRevision = request.revision();
        ProcessDraftService.ProcessRecord process = processDraftService
            .getProcess(code)
            .orElseThrow(() -> ApiProblemException.notFound("Process '" + code + "' was not found"));
        if (!process.revision().equals(expectedRevision)) {
            throw ApiProblemException.of(HttpStatus.CONFLICT, "PROCESS_REVISION_CONFLICT", "Process revision conflict",
                    "Process revision mismatch: code=" + code + ", expected=" + expectedRevision + ", current=" + process.revision());
        }
        PreflightReportResponse preflight;
        try {
            preflight = preflightService.preflight(code, process.type(), process.xml());
        } catch (ProcessDefinitionPreflightService.InvalidProcessDefinitionException invalidDefinition) {
            // Draft storage permits unfinished source, including blank XML. Only a rejected
            // inline definition is a preflight failure; unexpected tooling failures remain 500.
            preflight = new PreflightReportResponse(code, PreflightReportResponse.OverallStatus.FAIL, 0L,
                    List.of(
                            new PreflightItemResponse(PreflightItemResponse.ItemType.LINT,
                                    PreflightItemResponse.ItemStatus.FAIL, 0L, "Process definition is invalid.", null)));
        }
        if (preflight.overallStatus() != PreflightReportResponse.OverallStatus.PASS) {
            ApiProblemException failure = ApiProblemException.of(HttpStatus.UNPROCESSABLE_CONTENT,
                    "PROCESS_PREFLIGHT_FAILED", "Process preflight failed",
                    "Process preflight failed; no version was published");
            failure.getBody().setProperty("preflight", preflight);
            throw failure;
        }
        ProcessDefinition.Inline definition = ProcessDefinition.inline(process.type(), code, process.xml());
        Map<String, String> metadata = new LinkedHashMap<>();
        metadata.put(PublicationMetadataKeys.REQUEST_FINGERPRINT, request.fingerprint());
        metadata.put(PublicationMetadataKeys.SOURCE_REVISION, expectedRevision);
        if (StringUtils.isNotBlank(request.changelog())) {
            metadata.put(ReleaseMetadataKeys.CHANGELOG, request.changelog());
        }
        return new PublishProcessVersionCommand(request.ref(), definition, identity.principal(), metadata);
    }

    private static String publishVersion(String code, String idempotencyKey) {
        return PublicationDigests.version(ProcessRef.DEFAULT_NAMESPACE, code, idempotencyKey);
    }

    private static String publicationRequestFingerprint(String code, String expectedRevision, String changelog) {
        return PublicationDigests.request(code, expectedRevision, StringUtils.defaultString(changelog));
    }

    private static void requireMatchingPublicationRequest(PublishedProcessVersion published, String requestFingerprint) {
        if (requestFingerprint.equals(published.getMetadata().get(PublicationMetadataKeys.REQUEST_FINGERPRINT))) {
            return;
        }
        throw DeploymentException.fromRef(DeploymentErrorCode.IDEMPOTENCY_CONFLICT,
                "Idempotency-Key was reused for a different publication request", published.getRef());
    }
}
