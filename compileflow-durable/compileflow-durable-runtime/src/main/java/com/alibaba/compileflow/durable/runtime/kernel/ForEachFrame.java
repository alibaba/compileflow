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
package com.alibaba.compileflow.durable.runtime.kernel;

import com.alibaba.compileflow.durable.api.validation.DurableIdentifiers;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * Structural snapshots of typed input, completed output, and position for one sequential foreach loop.
 *
 * @author yusu
 */
public final class ForEachFrame implements ScopeFrame {
    private final String loopId;
    private final int position;
    private final List<Object> snapshot;
    private final List<Object> restoredResults;
    private final Result latest;

    // Each immutable frame shares the restored prefix and all earlier appends. Only the
    // published or persisted List needs to materialize the complete ordered result.
    private record Result(int index, Object value, Result previous) {}

    public ForEachFrame(String loopId, int position, List<?> snapshot) {
        this(loopId, position, snapshot, List.of());
    }

    public ForEachFrame(String loopId, int position, List<?> snapshot, List<?> completedResults) {
        this(position, requireText(loopId),
                DurableValueSnapshots.immutableList(Objects.requireNonNull(snapshot, "snapshot")),
                DurableValueSnapshots.immutableList(Objects.requireNonNull(completedResults, "completedResults")), null);
    }

    private ForEachFrame(int position, String loopId, List<Object> snapshot, List<Object> restoredResults,
            Result latest) {
        if (position < 0) {
            throw new InvalidDurableStateException("foreach position must be non-negative");
        }
        if (position >= snapshot.size()) {
            throw new InvalidDurableStateException("foreach position must address the immutable snapshot");
        }
        if (restoredResults.size() > position + 1) {
            throw new InvalidDurableStateException("foreach results cannot exceed completed iterations");
        }
        this.loopId = loopId;
        this.position = position;
        this.snapshot = snapshot;
        this.restoredResults = restoredResults;
        this.latest = latest;
    }

    private static String requireText(String value) {
        try {
            return DurableIdentifiers.requireIdentity(value, "loopId", 128);
        } catch (IllegalArgumentException invalid) {
            throw new InvalidDurableStateException(invalid.getMessage(), invalid);
        }
    }

    @Override
    public String loopId() {
        return loopId;
    }

    @Override
    public int position() {
        return position;
    }

    public int snapshotSize() {
        return snapshot.size();
    }

    public Object currentValue() {
        return snapshot.get(position);
    }

    public ForEachFrame advance() {
        return new ForEachFrame(position + 1, loopId, snapshot, restoredResults, latest);
    }

    public ForEachFrame recordResult(Object result) {
        int count = latest == null ? restoredResults.size() : latest.index() + 1;
        if (count != position) {
            throw new IllegalStateException("foreach result has already been recorded for the current position");
        }
        return new ForEachFrame(position, loopId, snapshot, restoredResults, new Result(position, result, latest));
    }

    public List<Object> completedResults() {
        if (latest == null) {
            return restoredResults;
        }
        Object[] ordered = restoredResults.toArray(new Object[latest.index() + 1]);
        for (Result result = latest; result != null; result = result.previous()) {
            ordered[result.index()] = result.value();
        }
        return Collections.unmodifiableList(Arrays.asList(ordered));
    }

    /**
     * Returns the immutable snapshot for the runtime-owned persistence codec.
     */
    public List<Object> snapshotForEncoding() {
        return snapshot;
    }

    @Override
    public boolean equals(Object candidate) {
        if (this == candidate) {
            return true;
        }
        if (!(candidate instanceof ForEachFrame other)) {
            return false;
        }
        return position == other.position && loopId.equals(other.loopId) && snapshot.equals(other.snapshot)
                && completedResults().equals(other.completedResults());
    }

    @Override
    public int hashCode() {
        return Objects.hash(loopId, position, snapshot, completedResults());
    }

    @Override
    public String toString() {
        return "ForEachFrame[loopId=" + loopId + ", position=" + position + ", snapshot=<redacted>]";
    }
}
