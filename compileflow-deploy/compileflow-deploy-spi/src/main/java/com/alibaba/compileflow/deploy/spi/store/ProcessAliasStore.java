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
import java.util.List;
import java.util.Optional;

/**
 * Read authority for committed published-alias state.
 *
 * @author yusu
 */
public interface ProcessAliasStore {
    int MAX_LOOKUP_BATCH_SIZE = 200;

    /**
     * Counts distinct process codes with at least one live Alias in this namespace.
     */
    long countProcessesWithLiveAliases(String namespace);

    /**
     * Reads committed Alias state, including retirement. Empty means no record exists.
     * Use a consistent authority read rather than a potentially stale replica; callers use
     * this revision for admission and mutation decisions.
     */
    Optional<ProcessAliasRecord> findAlias(String namespace, String code, String alias);

    /**
     * Reads the current committed routes for a batch of distinct exact identities.
     * Retired records are included; identities that have never existed are omitted. Result order
     * is unspecified. No unrelated or duplicate routes may be returned. Each call reads committed
     * authority state independently, not as part of a cross-batch snapshot.
     *
     * @param aliases from 1 through MAX_LOOKUP_BATCH_SIZE distinct identities
     */
    List<ProcessAliasRecord> findAliases(List<ProcessRef.Alias> aliases);

    /**
     * Reads at most {@code limit} Aliases, including retired records, in the provider's ascending
     * {@code (namespace, code, alias)} order, strictly after {@code after}.
     *
     * <p>A null cursor starts a scan. The cursor need not still exist. Ordering and cursor
     * comparisons use the same database collation. Each page is a fresh read, not a snapshot:
     * inserts behind the cursor are observed on the next scan.
     *
     * @param after last processed Alias, or null for the first page
     * @param limit page size, from 1 through 1000
     * @return bounded page; an empty page ends the scan
     */
    List<ProcessAliasRecord> scanAfter(ProcessRef.Alias after, int limit);

    List<ProcessAliasRecord> list(String namespace, String code, String sortBy, boolean ascending, int limit,
            int offset);
}
