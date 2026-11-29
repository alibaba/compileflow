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
package com.alibaba.compileflow.deploy.controlplane;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.Spliterator;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

class DeploymentStoreResultsTest {
    @Test
    void distinguishesMissingRecordFromInvalidStoreResponse() {
        assertThat(DeploymentStoreResults.lookup(Optional.empty(), value -> true, "Version")).isEmpty();
        assertThat(DeploymentStoreResults.lookup(Optional.of("v1"), "v1"::equals, "Version")).contains("v1");
        assertStorageError(() -> DeploymentStoreResults.lookup(null, value -> true, "Version"),
                "Store returned a null Version lookup");
        assertStorageError(() -> DeploymentStoreResults.lookup(Optional.of("v2"), "v1"::equals, "Version"),
                "Store returned a different Version identity");
    }

    @Test
    void rejectsInvalidPagesBeforeExposingProviderData() {
        assertStorageError(() -> DeploymentStoreResults.page(null, 1, "Version"),
                "Store returned an invalid Version page size");
        assertStorageError(() -> DeploymentStoreResults.page(List.of("v1", "v2"), 1, "Version"),
                "Store returned an invalid Version page size");
        assertStorageError(() -> DeploymentStoreResults.page(Arrays.asList("v1", null), 2, "Version"),
                "Store returned a null Version record");
    }

    @Test
    void validPagesAreIndependentImmutableSnapshots() {
        List<String> records = new ArrayList<>(List.of("v2", "v1"));
        List<String> result = DeploymentStoreResults.page(records, 2, "Version");
        records.clear();
        assertThat(result).containsExactly("v2", "v1");
        assertThat(DeploymentStoreResults.page(List.of(), 0, "Version")).isEmpty();
        assertThatThrownBy(() -> result.add("v2")).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void keepsTheValidatedSnapshotWhenProviderAddsAnotherRecord() throws Exception {
        assertThat(snapshotWhileProviderChanges(records -> records.add("v2"))).containsExactly("v1");
    }

    @Test
    void keepsTheValidatedSnapshotWhenProviderAddsNull() throws Exception {
        assertThat(snapshotWhileProviderChanges(records -> records.add(null))).containsExactly("v1");
    }

    private static List<String> snapshotWhileProviderChanges(Consumer<List<String>> change) throws Exception {
        var records = new PausingCopyOnWriteList(List.of("v1"));
        var executor = Executors.newSingleThreadExecutor();
        try {
            var result = executor.submit(() -> DeploymentStoreResults.page(records, 1, "Version"));
            assertThat(records.snapshotCaptured.await(5, TimeUnit.SECONDS)).isTrue();
            change.accept(records);
            records.resumeRead.countDown();
            return result.get(5, TimeUnit.SECONDS);
        } finally {
            records.resumeRead.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    private static final class PausingCopyOnWriteList extends CopyOnWriteArrayList<String> {
        private static final long serialVersionUID = 1L;
        private final transient CountDownLatch snapshotCaptured = new CountDownLatch(1);
        private final transient CountDownLatch resumeRead = new CountDownLatch(1);

        private PausingCopyOnWriteList(List<String> values) {
            super(values);
        }

        @Override
        public Iterator<String> iterator() {
            Iterator<String> snapshot = super.iterator();
            awaitProviderChange();
            return snapshot;
        }

        @Override
        public Spliterator<String> spliterator() {
            Spliterator<String> snapshot = super.spliterator();
            awaitProviderChange();
            return snapshot;
        }

        private void awaitProviderChange() {
            snapshotCaptured.countDown();
            try {
                if (!resumeRead.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("Provider change did not finish");
                }
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while awaiting provider change", failure);
            }
        }
    }

    @Test
    void rejectsInvalidTimestampsWithoutLosingTheStorageErrorContract() {
        assertStorageError(() -> DeploymentStoreResults.createdAt(null), "Store returned an invalid creation timestamp");
        assertStorageError(() -> DeploymentStoreResults.createdAt(Instant.EPOCH),
                "Store returned an invalid creation timestamp");
        assertStorageError(() -> DeploymentStoreResults.createdAt(Instant.ofEpochSecond(1, 1)),
                "Store creation timestamp exceeds keyset precision");
        assertStorageError(() -> DeploymentStoreResults.createdAt(Instant.MAX),
                "Store creation timestamp exceeds keyset range");
        assertThat(DeploymentStoreResults.createdAt(Instant.ofEpochMilli(1234))).isEqualTo(1234);
    }

    private static void assertStorageError(Runnable operation, String message) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(DeploymentException.class, failure -> {
            assertThat(failure.getErrorCode()).isEqualTo(DeploymentErrorCode.STORAGE_ERROR);
            assertThat(failure).hasMessageContaining(message);
        });
    }
}
