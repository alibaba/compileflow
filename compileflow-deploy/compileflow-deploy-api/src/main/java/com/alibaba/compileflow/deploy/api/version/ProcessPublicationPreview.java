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
package com.alibaba.compileflow.deploy.api.version;

import com.alibaba.compileflow.deploy.api.artifact.ProcessCallBinding;
import com.alibaba.compileflow.engine.ProcessIdentifiers;
import com.alibaba.compileflow.engine.ProcessRef;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Read-only publication check for an exact Version. The result carries no source or release metadata.
 *
 * @param ref requested immutable Version
 * @param artifactDigest lowercase SHA-256 of the definition identity and exact direct call bindings
 * @param callBindings one entry for each direct call site, including repeated targets
 * @param alreadyPublished true when the same Version and source were already present in the authoritative Store
 * @author yusu
 */
public record ProcessPublicationPreview(ProcessRef.Version ref, String artifactDigest,
        List<ProcessCallBinding> callBindings, boolean alreadyPublished) {
    /**
     * Copies the direct bindings and validates the digest format, target namespaces and call site IDs.
     *
     * @param ref exact Version being checked
     * @param artifactDigest digest of the definition and its direct bindings
     * @param callBindings direct bindings in the Version's namespace, one per call site
     * @param alreadyPublished whether the Store already contains this Version and source
     * @throws IllegalArgumentException if the digest is malformed, a target has a different namespace
     *         or a call site occurs more than once
     */
    public ProcessPublicationPreview(ProcessRef.Version ref, String artifactDigest,
            List<ProcessCallBinding> callBindings, boolean alreadyPublished) {
        this.ref = Objects.requireNonNull(ref, "ref");
        this.artifactDigest = ProcessIdentifiers.requireSha256(artifactDigest, "artifactDigest");
        this.callBindings = List.copyOf(callBindings);
        this.alreadyPublished = alreadyPublished;
        Set<String> sites = new HashSet<>();
        for (ProcessCallBinding binding : this.callBindings) {
            if (!ref.namespace().equals(binding.target().namespace())) {
                throw new IllegalArgumentException("Call target must inherit the artifact namespace");
            }
            if (!sites.add(binding.callSiteId())) {
                throw new IllegalArgumentException("Call bindings must have unique callSiteId values");
            }
        }
    }
}
