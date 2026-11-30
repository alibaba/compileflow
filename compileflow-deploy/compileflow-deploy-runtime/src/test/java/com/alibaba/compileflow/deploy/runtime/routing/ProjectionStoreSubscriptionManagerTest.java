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
package com.alibaba.compileflow.deploy.runtime.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import com.alibaba.compileflow.deploy.spi.projection.DeploymentProjectionStore;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ProjectionStoreSubscriptionManagerTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(1);

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void closeAttemptsEveryOwnedSubscriptionAndPreservesFailures(boolean error) {
        Throwable first = failure(error);
        RuntimeException later = new IllegalStateException("later close failed");
        AtomicInteger closed = new AtomicInteger();
        ProjectionStoreSubscriptionManager manager = manager(closed, order -> {
            if (order == 1) {
                throwFailure(first);
            }
            if (order == 2) {
                throw later;
            }
        });
        subscribeThree(manager);

        Throwable observed = catchThrowable(manager::close);

        assertThat(closed).hasValue(3);
        assertThat(observed).isSameAs(first);
        assertThat(observed.getSuppressed()).containsExactly(later);
        manager.close();
        assertThat(closed).hasValue(3);
        assertThatThrownBy(() -> manager.ensureSubscribed("after-close", (key, content) -> {}))
            .isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void repeatedFailureInstanceDoesNotInterruptCleanup(boolean error) {
        Throwable shared = failure(error);
        AtomicInteger closed = new AtomicInteger();
        ProjectionStoreSubscriptionManager manager = manager(closed, order -> throwFailure(shared));
        subscribeThree(manager);

        Throwable observed = catchThrowable(manager::close);

        assertThat(closed).hasValue(3);
        assertThat(observed).isSameAs(shared);
        assertThat(observed.getSuppressed()).isEmpty();
        manager.close();
        assertThat(closed).hasValue(3);
    }

    @Test
    void closeAllReleasesCurrentOwnershipAndAllowsNewSubscriptionsAfterFailure() {
        RuntimeException failure = new IllegalStateException("close failed");
        AtomicInteger closed = new AtomicInteger();
        ProjectionStoreSubscriptionManager manager = manager(closed, order -> {
            if (order == 1) {
                throw failure;
            }
        });
        subscribeThree(manager);

        assertThat(catchThrowable(manager::closeAll)).isSameAs(failure);
        assertThat(closed).hasValue(3);
        assertThat(manager.ensureSubscribed("one", (key, content) -> {})).isTrue();
        manager.close();
        assertThat(closed).hasValue(4);
    }

    @Test
    void concurrentCloseDoesNotTakeOwnershipOfTheSameSubscriptionsTwice() throws Exception {
        AtomicInteger closed = new AtomicInteger();
        CountDownLatch closeEntered = new CountDownLatch(1);
        CountDownLatch allowClose = new CountDownLatch(1);
        ProjectionStoreSubscriptionManager manager = manager(closed, order -> {
            if (order == 1) {
                closeEntered.countDown();
                try {
                    if (!allowClose.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Timed out waiting to close");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(interrupted);
                }
            }
        });
        subscribeThree(manager);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread closer = new Thread(() -> failure.set(catchThrowable(manager::close)));
        try {
            closer.start();
            assertThat(closeEntered.await(5, TimeUnit.SECONDS)).isTrue();
            manager.close();
            assertThat(closed).hasValue(1);
            assertThatThrownBy(() -> manager.ensureSubscribed("after-close", (key, content) -> {}))
                .isInstanceOf(IllegalStateException.class);
        } finally {
            allowClose.countDown();
            closer.join(TimeUnit.SECONDS.toMillis(5));
        }
        assertThat(closer.isAlive()).isFalse();
        assertThat(failure.get()).isNull();
        assertThat(closed).hasValue(3);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void startupPreservesItsOriginalFailureWhenSubscriptionCleanupFails(boolean error) {
        Throwable original = failure(error);
        Throwable cleanup = failure(!error);
        assertStartupFailureAndRetry(original, cleanup);
        assertThat(original.getSuppressed()).containsExactly(cleanup);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void startupCleanupCanRepeatTheOriginalFailureInstance(boolean error) {
        Throwable original = failure(error);
        assertStartupFailureAndRetry(original, original);
        assertThat(original.getSuppressed()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failedStartupPreservesInterruptionAndReleasesPartialSubscriptions(boolean interruptRead) {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger closed = new AtomicInteger();
        AtomicBoolean interruptOnce = new AtomicBoolean(true);
        DeploymentProjectionStore store = new DeploymentProjectionStore() {
            @Override
            public String read(String key, Duration timeout) throws InterruptedException {
                if (interruptRead && key.equals("two") && interruptOnce.compareAndSet(true, false)) {
                    interruptBlockingOperation();
                }
                return null;
            }

            @Override
            public boolean compareAndSet(String key, String expectedContent, String content, String contentType,
                    Duration timeout) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Subscription subscribe(String key, UpdateCallback callback, Duration timeout)
                    throws InterruptedException {
                if (!interruptRead && key.equals("two") && interruptOnce.compareAndSet(true, false)) {
                    interruptBlockingOperation();
                }
                active.incrementAndGet();
                return () -> {
                    active.decrementAndGet();
                    closed.incrementAndGet();
                };
            }
        };
        try (ProjectionStoreRoutingStateSubscriber subscriber =
                new ProjectionStoreRoutingStateSubscriber(store, List.of("one", "two"), TIMEOUT)) {
            try {
                Throwable observed = catchThrowable(() -> subscriber.start(ignored -> {}));
                assertThat(observed).isInstanceOf(IllegalStateException.class).hasRootCauseInstanceOf(
                        InterruptedException.class);
                assertThat(Thread.currentThread().isInterrupted()).isTrue();
                assertThat(active).hasValue(0);
                assertThat(closed).hasValue(interruptRead ? 2 : 1);
            } finally {
                Thread.interrupted();
            }
            subscriber.start(ignored -> {});
            assertThat(active).hasValue(2);
        }
        assertThat(active).hasValue(0);
    }

    private static void interruptBlockingOperation() throws InterruptedException {
        Thread.currentThread().interrupt();
        new CountDownLatch(1).await();
        throw new AssertionError("Interrupted blocking operation returned normally");
    }

    private static void assertStartupFailureAndRetry(Throwable original, Throwable cleanup) {
        AtomicInteger reads = new AtomicInteger();
        AtomicInteger closed = new AtomicInteger();
        DeploymentProjectionStore store = new TestProjectionStore(closed, order -> {
            if (order <= 2) {
                throwFailure(cleanup);
            }
        }) {
            @Override
            public String read(String key, Duration timeout) {
                if (reads.incrementAndGet() == 2) {
                    throwFailure(original);
                }
                return null;
            }
        };
        ProjectionStoreRoutingStateSubscriber subscriber =
                new ProjectionStoreRoutingStateSubscriber(store, List.of("one", "two"), TIMEOUT);

        Throwable observed = catchThrowable(() -> subscriber.start(ignored -> {}));

        assertThat(closed).hasValue(2);
        if (original instanceof Error) {
            assertThat(observed).isSameAs(original);
        } else {
            assertThat(observed).isInstanceOf(IllegalStateException.class).hasCause(original);
        }
        subscriber.start(ignored -> {});
        subscriber.close();
        subscriber.close();
        assertThat(closed).hasValue(4);
    }

    private static ProjectionStoreSubscriptionManager manager(AtomicInteger closed, IntConsumer onClose) {
        return new ProjectionStoreSubscriptionManager(new TestProjectionStore(closed, onClose), TIMEOUT);
    }

    private static void subscribeThree(ProjectionStoreSubscriptionManager manager) {
        for (String key : List.of("one", "two", "three")) {
            assertThat(manager.ensureSubscribed(key, (updatedKey, content) -> {})).isTrue();
            assertThat(manager.ensureSubscribed(key, (updatedKey, content) -> {})).isFalse();
        }
    }

    private static Throwable failure(boolean error) {
        return error
                ? new LinkageError("subscription close failed")
                : new IllegalStateException("subscription close failed");
    }

    private static void throwFailure(Throwable failure) {
        if (failure instanceof RuntimeException runtimeFailure) {
            throw runtimeFailure;
        }
        throw (Error) failure;
    }

    private static class TestProjectionStore implements DeploymentProjectionStore {
        private final AtomicInteger closed;
        private final IntConsumer onClose;

        private TestProjectionStore(AtomicInteger closed, IntConsumer onClose) {
            this.closed = closed;
            this.onClose = onClose;
        }

        @Override
        public String read(String key, Duration timeout) {
            return null;
        }

        @Override
        public boolean compareAndSet(String key, String expectedContent, String content, String contentType,
                Duration timeout) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Subscription subscribe(String key, UpdateCallback callback, Duration timeout) {
            return () -> onClose.accept(closed.incrementAndGet());
        }
    }
}
