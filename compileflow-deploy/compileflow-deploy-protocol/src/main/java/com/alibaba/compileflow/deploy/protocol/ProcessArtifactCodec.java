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
package com.alibaba.compileflow.deploy.protocol;

import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifactDigest;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.artifact.ProcessCallBinding;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import tools.jackson.core.JacksonException;
import tools.jackson.core.exc.StreamConstraintsException;

/**
 * Factory for serializing immutable artifact payloads to the JSON wire format.
 *
 * @author yusu
 */
public final class ProcessArtifactCodec {
    private ProcessArtifactCodec() {
    }

    /**
     * Serializes one immutable process artifact after verifying its executable digest.
     *
     * @param artifact immutable process artifact
     * @return compact schema-versioned JSON payload
     */
    public static String artifactJson(ProcessArtifact artifact) {
        ProcessArtifact verified = Objects.requireNonNull(artifact, "artifact");
        Map<String, ProcessRef.Version> targets = verified
            .getCallBindings()
            .values()
            .stream()
            .collect(Collectors.toMap(ProcessCallBinding::callSiteId, ProcessCallBinding::target));
        if (!ProcessArtifactDigest.compute(verified.getDefinition(), targets).equals(verified.getArtifactDigest())) {
            throw new IllegalArgumentException("artifactDigest does not match the executable process artifact");
        }
        List<ProcessCallBindingPayload> payloadBindings = verified
            .getCallBindings()
            .values()
            .stream()
            .sorted(Comparator.comparing(ProcessCallBinding::callSiteId))
            .map(binding -> new ProcessCallBindingPayload(binding.callSiteId(), binding.code(),
                    binding.target().namespace(), binding.target().version()))
            .toList();
        ProcessRef.Version ref = verified.getRef();
        ProcessArtifactPayload payload = new ProcessArtifactPayload(ref.namespace(), ref.code(), ref.version(),
                verified.getDefinition().modelType(), verified.getDefinition().content(), verified.getArtifactDigest(),
                payloadBindings);
        try {
            return DeploymentProtocolJson.write(payload);
        } catch (StreamConstraintsException exception) {
            throw new IllegalArgumentException("Process artifact exceeds deployment protocol resource limits", exception);
        } catch (JacksonException exception) {
            throw new IllegalStateException("Failed to serialize process artifact payload", exception);
        }
    }

    /**
     * Parses and verifies one untrusted artifact payload.
     *
     * @param json non-blank JSON object
     * @return verified immutable artifact
     */
    public static ProcessArtifact parse(String json) {
        return ProcessArtifactParser.parse(json);
    }
}
