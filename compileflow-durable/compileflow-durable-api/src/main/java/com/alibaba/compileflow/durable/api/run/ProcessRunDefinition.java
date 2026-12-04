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
package com.alibaba.compileflow.durable.api.run;

import com.alibaba.compileflow.durable.api.validation.DurableIdentifiers;
import com.alibaba.compileflow.durable.api.validation.DurableNumbers;
import com.alibaba.compileflow.engine.ProcessAliasTarget;
import com.alibaba.compileflow.engine.ProcessIdentifiers;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.common.text.UnicodeText;
import com.alibaba.compileflow.engine.spi.routing.ProcessAliasTargetingPolicy;
import java.util.Objects;

/**
 * Exact persisted root definition and frozen admission attribution of one Run.
 *
 * <p>Source access must be authorized by the host separately from payload-blind status queries.
 * The original source is preserved without parsing or normalization. Construction validates
 * the source and digest format, not the correspondence between the digest and source.</p>
 *
 * @param runId owning Run identifier
 * @param namespace owning namespace
 * @param processCode root process code
 * @param processVersion original exact version, or null for definition admission (inline or classpath)
 * @param modelType persisted source format
 * @param definitionDigest canonical persisted definition digest
 * @param content original persisted source
 * @param aliasOrigin original Alias attribution, or null for non-Alias admission
 * @author yusu
 */
public record ProcessRunDefinition(ProcessRunId runId, String namespace, String processCode,
        ProcessRef.Version processVersion, ProcessModelType modelType, String definitionDigest, String content,
        AliasOrigin aliasOrigin) {
    public ProcessRunDefinition {
        runId = Objects.requireNonNull(runId, "runId");
        namespace = ProcessIdentifiers.requireNamespace(namespace);
        processCode = ProcessIdentifiers.requireCode(processCode);
        if (processVersion != null
                && (!namespace.equals(processVersion.namespace()) || !processCode.equals(processVersion.code()))) {
            throw new IllegalArgumentException("Version reference must identify the same process");
        }
        modelType = Objects.requireNonNull(modelType, "modelType");
        definitionDigest = DurableIdentifiers.requireSha256(definitionDigest, "definitionDigest");
        content = UnicodeText.requireNonBlank(content, "content");
        if (aliasOrigin != null && processVersion == null) {
            throw new IllegalArgumentException("Alias admission requires an exact version");
        }
    }

    @Override
    public String toString() {
        return "ProcessRunDefinition[runId=" + runId + ", namespace=" + namespace + ", processCode=" + processCode
                + ", processVersion=" + processVersion + ", modelType=" + modelType + ", definitionDigest="
                + definitionDigest + ", content=<redacted>, aliasOrigin=" + aliasOrigin + "]";
    }

    /**
     * Frozen admission attribution; never recomputed from the current Alias.
     *
     * @param alias original Alias identity
     * @param revision original routing revision
     * @param target selected stable or candidate target
     * @param selectionReason original selection reason
     * @param targetingPolicy applied named targeting policy, or null
     */
    public record AliasOrigin(String alias, long revision, ProcessAliasTarget target, String selectionReason,
            String targetingPolicy) {
        public AliasOrigin {
            alias = ProcessIdentifiers.requireAlias(alias);
            revision = DurableNumbers.requirePositive(revision, "revision");
            target = Objects.requireNonNull(target, "target");
            selectionReason = DurableIdentifiers.requireIdentity(selectionReason, "selectionReason", 64);
            targetingPolicy = targetingPolicy == null
                    ? null
                    : ProcessAliasTargetingPolicy.requireCanonicalName(targetingPolicy);
        }
    }
}
