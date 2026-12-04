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
package com.alibaba.compileflow.deploy.spi.store;

import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.deploy.api.artifact.ProcessArtifact;
import com.alibaba.compileflow.deploy.api.spi.ProcessArtifactSource;
import com.alibaba.compileflow.deploy.api.version.PublishedProcessVersion;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Persistence authority for exact immutable process versions.
 *
 * @author yusu
 */
public interface ProcessVersionStore extends ProcessArtifactSource {
    long currentTimeMillis();

    /**
     * Persists an immutable version and returns the committed record. Repeating publication of
     * the same artifact at the same coordinate returns the original record, including its original
     * audit fields. A different artifact at that coordinate is a version conflict.
     */
    ProcessVersionRecord save(ProcessVersionRecord record);

    /**
     * Returns the exact requested version, or an empty Optional when absent.
     */
    Optional<ProcessVersionRecord> find(String namespace, String code, String version);

    /**
     * Lists published version metadata in descending creation-time and unsigned UTF-8 byte order of version.
     * The exclusive cursor is optional; {@code limit} is in {@code 1..101}.
     * Return only distinct matching versions, at most limit rows, strictly after the exclusive key.
     * Creation times must be positive epoch milliseconds with no sub-millisecond precision.
     * The query must not load executable definition bodies or Process call bindings.
     */
    List<PublishedProcessVersion> list(String namespace, String code, String versionPrefix,
            PublishedVersionPageKey cursor, int limit);

    /**
     * Lists distinct published process codes, with literal case-sensitive prefix matching and ascending
     * ASCII order. The exclusive {@code afterCode} key is optional; {@code limit} is in {@code 1..101}.
     * The query must not load definition bodies or depend on authoring drafts or Alias membership.
     */
    List<String> listProcessCodes(String namespace, String codePrefix, String afterCode, int limit);

    @Override
    default Optional<ProcessArtifact> find(ProcessRef.Version ref) {
        ProcessRef.Version versionRef = Objects.requireNonNull(ref, "ref");
        return find(versionRef.namespace(), versionRef.code(), versionRef.version())
            .map(ProcessVersionRecord::toArtifact);
    }
}
