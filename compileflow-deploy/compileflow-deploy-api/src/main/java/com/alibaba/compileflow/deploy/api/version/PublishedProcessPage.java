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
import java.util.List;
import java.util.Objects;

/**
 * Distinct published process codes in ascending order, independent of authoring drafts.
 * Model type and other version-specific properties are read from the selected version.
 *
 * @param codes immutable process codes
 * @param nextCursor continuation cursor when more codes exist, otherwise {@code null}
 * @author yusu
 */
public record PublishedProcessPage(List<String> codes, PublishedProcessCursor nextCursor) {
    /**
     * Creates an immutable, bounded page.
     */
    public PublishedProcessPage {
        codes = List.copyOf(Objects.requireNonNull(codes, "codes"));
        if (codes.size() > 100 || (codes.isEmpty() && nextCursor != null)) {
            throw new IllegalArgumentException("codes must contain at most 100 entries and a cursor requires an entry");
        }
        String previous = null;
        for (String code : codes) {
            ProcessIdentifiers.requireCode(code);
            if (previous != null && previous.compareTo(code) >= 0) {
                throw new IllegalArgumentException("codes must be distinct and in ascending order");
            }
            previous = code;
        }
    }

    /**
     * Indicates whether this result supplies a continuation cursor.
     *
     * @return whether another page can be requested
     */
    public boolean hasMore() {
        return nextCursor != null;
    }
}
