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
package com.alibaba.compileflow.deploy.api.artifact;

import com.alibaba.compileflow.common.codec.CanonicalEncoding;
import com.alibaba.compileflow.common.codec.Sha256;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessDefinitionDigest;
import com.alibaba.compileflow.engine.ProcessIdentifiers;
import com.alibaba.compileflow.engine.ProcessRef;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Computes the integrity identity of one immutable published process artifact.
 *
 * <p>The digest covers the exact definition identity and every source-derived direct call-site
 * binding. Publication coordinates and release metadata are deliberately excluded.</p>
 *
 * @author yusu
 */
public final class ProcessArtifactDigest {
    private static final byte[] DOMAIN = "compileflow-process-artifact-v1".getBytes(StandardCharsets.UTF_8);

    private ProcessArtifactDigest() {
    }

    /**
     * Computes the digest of one published artifact and its direct exact call edges.
     *
     * <p>Bindings are sorted by call-site ID, so map iteration order does not affect the digest.
     * The method does not parse the definition or verify that the supplied bindings match its calls.
     * A digest is not proof of the artifact source's identity.
     *
     * @param definition   exact inline definition
     * @param callBindings exact target Version selected for every direct call site
     * @return lowercase SHA-256 digest
     */
    public static String compute(ProcessDefinition.Inline definition, Map<String, ProcessRef.Version> callBindings) {
        ProcessDefinition.Inline source = Objects.requireNonNull(definition, "definition");
        MessageDigest digest = Sha256.newDigest();
        CanonicalEncoding.updateLengthPrefixedBytes(digest, DOMAIN);
        update(digest, ProcessDefinitionDigest.compute(source));
        Map<String, ProcessRef.Version> bindings = new LinkedHashMap<>();
        for (Map.Entry<String, ProcessRef.Version> entry : Objects
            .requireNonNull(callBindings, "callBindings")
            .entrySet()) {
            String callSiteId = ProcessIdentifiers.requireNodeId(entry.getKey());
            ProcessRef.Version target = Objects.requireNonNull(entry.getValue(), "callBindings contains null");
            if (bindings.putIfAbsent(callSiteId, target) != null) {
                throw new IllegalArgumentException("Call bindings must have unique callSiteId values");
            }
        }
        bindings
            .entrySet()
            .stream()
            .sorted(Map.Entry.comparingByKey())
            .forEach(entry -> {
                update(digest, entry.getKey());
                ProcessRef.Version target = entry.getValue();
                update(digest, target.namespace());
                update(digest, target.code());
                update(digest, target.version());
            });
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void update(MessageDigest digest, String value) {
        CanonicalEncoding.updateLengthPrefixedBytes(digest, value.getBytes(StandardCharsets.UTF_8));
    }
}
