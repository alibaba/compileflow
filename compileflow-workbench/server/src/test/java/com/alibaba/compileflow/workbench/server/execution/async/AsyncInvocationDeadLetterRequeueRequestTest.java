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
package com.alibaba.compileflow.workbench.server.execution.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.workbench.server.api.RequestValidationException;
import java.util.AbstractList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class AsyncInvocationDeadLetterRequeueRequestTest {
    @Test
    void requiresBoundedUniqueExplicitMembersAndGenerations() {
        var member = new AsyncInvocationDeadLetterRequeueRequest.Invocation("inv-1", 0);
        assertThatThrownBy(() -> new AsyncInvocationDeadLetterRequeueRequest(null))
            .isInstanceOf(RequestValidationException.class);
        assertThatThrownBy(() -> new AsyncInvocationDeadLetterRequeueRequest(List.of()))
            .isInstanceOf(RequestValidationException.class);
        assertThatThrownBy(() -> new AsyncInvocationDeadLetterRequeueRequest(List.of(member, member)))
            .isInstanceOf(RequestValidationException.class);
        assertThatThrownBy(() -> new AsyncInvocationDeadLetterRequeueRequest(Arrays.asList(member, null)))
            .isInstanceOf(RequestValidationException.class);
        assertThatThrownBy(() -> new AsyncInvocationDeadLetterRequeueRequest(IntStream
            .range(0, 501)
            .mapToObj(index -> new AsyncInvocationDeadLetterRequeueRequest.Invocation("inv-" + index, 0))
            .toList()))
            .isInstanceOf(RequestValidationException.class);
        for (Integer generation : new Integer[] {null, -1, Integer.MAX_VALUE}) {
            assertThatThrownBy(() -> new AsyncInvocationDeadLetterRequeueRequest.Invocation("inv-1", generation))
                .isInstanceOf(RequestValidationException.class);
            assertThatThrownBy(() -> new AsyncInvocationRequeueRequest(generation)).isInstanceOf(
                    RequestValidationException.class);
        }
    }

    @Test
    void keepsTheValidatedSnapshotWhenConcurrentSourceAddsADuplicate() throws Exception {
        assertSnapshotUnaffectedByMutation(source -> source.add(
                new AsyncInvocationDeadLetterRequeueRequest.Invocation("inv-0", 1)));
    }

    @Test
    void keepsTheValidatedSnapshotWhenConcurrentSourceExceedsTheLimit() throws Exception {
        assertSnapshotUnaffectedByMutation(source -> source.addAll(IntStream
            .rangeClosed(1, 500)
            .mapToObj(index -> new AsyncInvocationDeadLetterRequeueRequest.Invocation("inv-" + index, 0))
            .toList()));
    }

    @Test
    void keepsTheValidatedSnapshotWhenConcurrentSourceIsCleared() throws Exception {
        assertSnapshotUnaffectedByMutation(List::clear);
    }

    @Test
    void acceptsTheMaximumAndRetainsAnImmutableSnapshot() {
        var source = new CopyOnWriteArrayList<>(IntStream
            .range(0, 500)
            .mapToObj(index -> new AsyncInvocationDeadLetterRequeueRequest.Invocation("inv-" + index, 0))
            .toList());
        var request = new AsyncInvocationDeadLetterRequeueRequest(source);
        source.clear();

        assertThat(request.invocations()).hasSize(500);
        assertThat(request.invocations().get(499).invocationId()).isEqualTo("inv-499");
        assertThatThrownBy(() -> request.invocations().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    private static void assertSnapshotUnaffectedByMutation(
            Consumer<CopyOnWriteArrayList<AsyncInvocationDeadLetterRequeueRequest.Invocation>> mutation)
            throws Exception {
        var original = new AsyncInvocationDeadLetterRequeueRequest.Invocation("inv-0", 0);
        var backing = new CopyOnWriteArrayList<>(List.of(original));
        var source = new SnapshotGateList(backing);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var constructed = executor.submit(() -> new AsyncInvocationDeadLetterRequeueRequest(source));
            assertThat(source.snapshotCaptured.await(5, TimeUnit.SECONDS)).isTrue();
            mutation.accept(backing);
            source.resumeIterator.countDown();

            var request = constructed.get(5, TimeUnit.SECONDS);
            assertThat(request.invocations()).containsExactly(original);
        } finally {
            source.resumeIterator.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    // Delays returning the backing list's real snapshot iterator without changing the source's mutation semantics.
    private static final class SnapshotGateList
            extends AbstractList<AsyncInvocationDeadLetterRequeueRequest.Invocation> {
        private final CopyOnWriteArrayList<AsyncInvocationDeadLetterRequeueRequest.Invocation> backing;
        private final CountDownLatch snapshotCaptured = new CountDownLatch(1);
        private final CountDownLatch resumeIterator = new CountDownLatch(1);

        private SnapshotGateList(CopyOnWriteArrayList<AsyncInvocationDeadLetterRequeueRequest.Invocation> backing) {
            this.backing = backing;
        }

        @Override
        public AsyncInvocationDeadLetterRequeueRequest.Invocation get(int index) {
            return backing.get(index);
        }

        @Override
        public int size() {
            return backing.size();
        }

        @Override
        public Iterator<AsyncInvocationDeadLetterRequeueRequest.Invocation> iterator() {
            var snapshot = backing.iterator();
            snapshotCaptured.countDown();
            try {
                if (!resumeIterator.await(5, TimeUnit.SECONDS)) {
                    throw new AssertionError("Concurrent source mutation did not finish");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError("Interrupted while waiting for source mutation", interrupted);
            }
            return snapshot;
        }
    }
}
