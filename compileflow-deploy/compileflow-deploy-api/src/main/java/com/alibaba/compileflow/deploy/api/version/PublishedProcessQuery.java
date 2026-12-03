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

import com.alibaba.compileflow.engine.ProcessIdentifiers;

/**
 * Bounded keyset traversal of process codes with at least one immutable published version.
 * Publication, not the existence of a draft or Alias, determines membership.
 * This is a live keyset query, not a snapshot. Keep the namespace and prefix unchanged when
 * continuing a traversal; the page size may change.
 *
 * @param namespace process namespace
 * @param codePrefix optional literal, case-sensitive code prefix; blank means no filter,
 *                   otherwise trimmed and validated
 * @param cursor continuation cursor for the same namespace and prefix, or {@code null}
 * @param limit requested result limit in {@code 1..100}
 * @author yusu
 */
public record PublishedProcessQuery(String namespace, String codePrefix, PublishedProcessCursor cursor, int limit) {
    /**
     * Creates a normalized query.
     */
    public PublishedProcessQuery {
        namespace = ProcessIdentifiers.requireNamespace(namespace);
        codePrefix = codePrefix == null || codePrefix.isBlank()
                ? null
                : ProcessIdentifiers.requireCode(codePrefix.trim());
        if (limit < 1 || limit > 100) {
            throw new IllegalArgumentException("limit must be between 1 and 100");
        }
    }
}
