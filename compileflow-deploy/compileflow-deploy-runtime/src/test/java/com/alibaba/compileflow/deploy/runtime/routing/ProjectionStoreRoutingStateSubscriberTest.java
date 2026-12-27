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
import static org.assertj.core.api.Assertions.tuple;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.protocol.RoutingStateKeys;
import com.alibaba.compileflow.deploy.protocol.RoutingStateCodec;
import com.alibaba.compileflow.deploy.spi.projection.DeploymentProjectionStore;
import com.alibaba.compileflow.deploy.testkit.InMemoryDeploymentProjectionStore;
import com.alibaba.compileflow.engine.spi.routing.AliasTargeting;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;

class ProjectionStoreRoutingStateSubscriberTest {
    private static final Duration OPERATION_TIMEOUT = Duration.ofSeconds(1);

    private static String key() {
        return key("demo.flow");
    }

    private static String key(String code) {
        return RoutingStateKeys.aliasState("compileflow.deployment.", "default", code, "prod");
    }

    private static String payload(String stableVersion, long updatedAt, long revision) {
        return payload("demo.flow", stableVersion, updatedAt, revision);
    }

    private static String payload(String code, String stableVersion, long updatedAt, long revision) {
        if (stableVersion == null) {
            return RoutingStateCodec.aliasTombstoneJson("default", code, "prod", revision, "test", updatedAt);
        }
        return RoutingStateCodec.aliasStateJson("default", code, "prod", stableVersion, null, null, revision, "test",
                updatedAt);
    }

    private static String targetedPayload(Map<String, String> parameters) {
        return RoutingStateCodec.aliasStateJson("default", "demo.flow", "prod", "v1", "v2", 2_000,
                new AliasTargeting("tenant", parameters), 7L, "test", 1_700_000_000_000L);
    }

    @Test
    void startupAcceptsEquivalentTargetingWithDifferentParameterOrder() {
        Map<String, String> firstOrder = new LinkedHashMap<>();
        firstOrder.put("region", "east");
        firstOrder.put("tier", "premium");
        Map<String, String> secondOrder = new LinkedHashMap<>();
        secondOrder.put("tier", "premium");
        secondOrder.put("region", "east");
        String initial = targetedPayload(firstOrder);
        assertThat(targetedPayload(secondOrder)).isEqualTo(initial);
        // A pre-upgrade writer could serialize the parameter map in insertion order.
        String buffered =
                initial.replace("\"region\":\"east\",\"tier\":\"premium\"", "\"tier\":\"premium\",\"region\":\"east\"");
        assertThat(buffered).isNotEqualTo(initial);

        assertThat(startWithInitialAndBufferedPayload(initial, buffered))
            .extracting(DesiredRoutingState::getTargeting, DesiredRoutingState::getRevision)
            .containsExactly(tuple(new AliasTargeting("tenant", firstOrder), 7L),
                    tuple(new AliasTargeting("tenant", firstOrder), 7L));
    }

    @ParameterizedTest
    @ValueSource(strings = {"route", "targeting", "actor", "updatedAt", "deleted"})
    void startupStillRejectsConflictingContentAtTheSameRevision(String changedField) {
        String initial = targetedPayload(Map.of("region", "east"));
        String buffered = switch (changedField) {
            case "route" -> initial.replace("\"v2\"", "\"v3\"");
            case "targeting" -> targetedPayload(Map.of("region", "west"));
            case "actor" -> initial.replace("\"test\"", "\"other\"");
            case "updatedAt" -> initial.replace("1700000000000", "1700000000001");
            case "deleted" -> RoutingStateCodec.aliasTombstoneJson("default", "demo.flow", "prod", 7L, "test",
                    1_700_000_000_000L);
            default -> throw new AssertionError(changedField);
        };

        assertThatThrownBy(() -> startWithInitialAndBufferedPayload(initial, buffered))
            .isInstanceOf(IllegalStateException.class)
            .hasRootCauseMessage("Conflicting routing payloads for the same revision: key=" + key() + " revision=7");
    }

    private static List<DesiredRoutingState> startWithInitialAndBufferedPayload(String initial, String buffered) {
        DeploymentProjectionStore store = new DeploymentProjectionStore() {
            private UpdateCallback callback;

            @Override
            public String read(String key, Duration timeout) {
                callback.onUpdate(key, buffered);
                return initial;
            }

            @Override
            public boolean compareAndSet(String key, String expectedContent, String content, String contentType,
                    Duration timeout) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Subscription subscribe(String key, UpdateCallback updateCallback, Duration timeout) {
                callback = updateCallback;
                return () -> {};
            }
        };
        CopyOnWriteArrayList<DesiredRoutingState> events = new CopyOnWriteArrayList<>();
        try (ProjectionStoreRoutingStateSubscriber subscriber =
                new ProjectionStoreRoutingStateSubscriber(store, List.of(key()), OPERATION_TIMEOUT)) {
            subscriber.start(events::add);
        }
        return events;
    }

    @ParameterizedTest
    @ValueSource(strings = {"invalid", "callback", "buffer"})
    void logsFailureTypesWithoutPayloadOrCallbackExceptionDetails(String failurePoint) {
        String sensitive = "Bearer secret-token customer-payload";
        IllegalStateException callbackFailure =
                new IllegalStateException(sensitive, new IllegalArgumentException(sensitive));
        callbackFailure.addSuppressed(new IllegalStateException(sensitive));
        AtomicReference<DeploymentProjectionStore.UpdateCallback> callback = new AtomicReference<>();
        String initial = payload("v1", 100L, 1L);
        String next = payload("v2", 200L, 2L);
        DeploymentProjectionStore store = new DeploymentProjectionStore() {
            @Override
            public String read(String key, Duration timeout) {
                if (failurePoint.equals("buffer")) {
                    callback.get().onUpdate(key, next);
                    callback.get().onUpdate(key, payload("v3", 300L, 2L));
                }
                return initial;
            }

            @Override
            public boolean compareAndSet(String key, String expectedContent, String content, String contentType,
                    Duration timeout) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Subscription subscribe(String key, UpdateCallback updateCallback, Duration timeout) {
                callback.set(updateCallback);
                return () -> {};
            }
        };
        Logger logger = (Logger) LoggerFactory.getLogger(ProjectionStoreRoutingStateSubscriber.class);
        Level priorLevel = logger.getLevel();
        boolean priorAdditive = logger.isAdditive();
        ListAppender<ILoggingEvent> logged = new ListAppender<>();
        logged.start();
        logger.addAppender(logged);
        logger.setLevel(Level.WARN);
        logger.setAdditive(false);
        CopyOnWriteArrayList<DesiredRoutingState> accepted = new CopyOnWriteArrayList<>();
        AtomicBoolean reject = new AtomicBoolean(failurePoint.equals("callback"));
        try (ProjectionStoreRoutingStateSubscriber subscriber =
                new ProjectionStoreRoutingStateSubscriber(store, List.of(key()), OPERATION_TIMEOUT)) {
            subscriber.start(state -> {
                if (state.getRevision() == 2L && reject.compareAndSet(true, false)) {
                    throw callbackFailure;
                }
                accepted.add(state);
            });
            if (failurePoint.equals("invalid")) {
                String invalid = initial.replace("aliasState", sensitive);
                assertThatThrownBy(() -> RoutingStateCodec.parse(invalid))
                    .isInstanceOf(DeploymentException.class)
                    .hasMessage("Unsupported routing state kind")
                    .hasMessageNotContaining(sensitive);
                callback.get().onUpdate(key(), invalid);
                callback.get().onUpdate(key(), next);
            } else if (failurePoint.equals("callback")) {
                callback.get().onUpdate(key(), next);
                callback.get().onUpdate(key(), next);
            }

            assertThat(accepted)
                .extracting(DesiredRoutingState::getStableVersion, DesiredRoutingState::getRevision)
                .containsExactly(tuple("v1", 1L), tuple("v2", 2L));
            assertThat(logged.list)
                .hasSize(1)
                .allSatisfy(event -> {
                    assertThat(event.getThrowableProxy()).isNull();
                    assertThat(event.getFormattedMessage())
                        .doesNotContain(sensitive)
                        .contains("failureType=",
                                switch (failurePoint) {
                                    case "callback" -> IllegalStateException.class.getName();
                                    case "invalid" -> DeploymentException.class.getName();
                                    default -> IllegalArgumentException.class.getName();
                                });
                });
            assertThat(callbackFailure.getCause().getMessage()).isEqualTo(sensitive);
            assertThat(callbackFailure.getSuppressed()).hasSize(1);
        } finally {
            logger.detachAppender(logged);
            logged.stop();
            logger.setLevel(priorLevel);
            logger.setAdditive(priorAdditive);
        }
    }

    @Test
    void rejectsANullStateCallbackBeforeStartingSubscriptions() {
        ProjectionStoreRoutingStateSubscriber subscriber = new ProjectionStoreRoutingStateSubscriber(new InMemoryDeploymentProjectionStore(),
                Collections.singletonList(key()), OPERATION_TIMEOUT);

        assertThatThrownBy(() -> subscriber.start(null)).isInstanceOf(NullPointerException.class).hasMessage(
                "onDesiredState");

        subscriber.start(ignored -> {});
        subscriber.close();
    }

    @Test
    void rejectsUnicodeWhitespaceAroundConfiguredStateKey() {
        assertThatThrownBy(() -> new ProjectionStoreRoutingStateSubscriber(new InMemoryDeploymentProjectionStore(),
                Collections.singletonList(("" + (char) 0x00a0) + key()), OPERATION_TIMEOUT))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("state keys must be non-blank and trimmed");
    }

    @Test
    void closePermanentlyTerminatesTheSubscriber() {
        ProjectionStoreRoutingStateSubscriber subscriber = new ProjectionStoreRoutingStateSubscriber(new InMemoryDeploymentProjectionStore(),
                Collections.singletonList(key()), OPERATION_TIMEOUT);

        subscriber.close();

        assertThatThrownBy(() -> subscriber.start(ignored -> {}))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("DesiredRoutingStateSubscriber is closed");
    }

    @Test
    void failsStartupWhenConfiguredInitialRouteIsCorrupt() {
        InMemoryDeploymentProjectionStore projectionStore = new InMemoryDeploymentProjectionStore();
        assertThat(projectionStore.compareAndSet(key(), null,
                payload("v1", System.currentTimeMillis(), 1L).replace("aliasState", "unknown"), "json",
                OPERATION_TIMEOUT))
            .isTrue();
        ProjectionStoreRoutingStateSubscriber subscriber = new ProjectionStoreRoutingStateSubscriber(projectionStore,
                Collections.singletonList(key()), OPERATION_TIMEOUT);

        assertThatThrownBy(() -> subscriber.start(ignored -> {}))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Failed to initialize routing state subscriptions")
            .hasRootCauseMessage("Unsupported routing state kind");
        subscriber.close();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " \t\r\n"})
    void failsStartupWhenConfiguredInitialRouteIsBlank(String content) {
        InMemoryDeploymentProjectionStore projectionStore = new InMemoryDeploymentProjectionStore();
        assertThat(projectionStore.compareAndSet(key(), null, content, "json", OPERATION_TIMEOUT)).isTrue();
        try (ProjectionStoreRoutingStateSubscriber subscriber = new ProjectionStoreRoutingStateSubscriber(projectionStore,
                Collections.singletonList(key()), OPERATION_TIMEOUT)) {
            assertThatThrownBy(() -> subscriber.start(ignored -> {}))
                .isInstanceOf(IllegalStateException.class)
                .hasRootCauseInstanceOf(DeploymentException.class);
        }
    }

    @Test
    void failsStartupWhenInitialPayloadIdentityDoesNotMatchTheSubscribedKey() {
        InMemoryDeploymentProjectionStore projectionStore = new InMemoryDeploymentProjectionStore();
        assertThat(projectionStore.compareAndSet(key(), null,
                RoutingStateCodec.aliasStateJson("default", "other.flow", "prod", "v1", null, null, 1L, "test",
                        System.currentTimeMillis()), "json", OPERATION_TIMEOUT))
            .isTrue();
        ProjectionStoreRoutingStateSubscriber subscriber = new ProjectionStoreRoutingStateSubscriber(projectionStore,
                Collections.singletonList(key()), OPERATION_TIMEOUT);

        assertThatThrownBy(() -> subscriber.start(ignored -> {}))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Failed to initialize routing state subscriptions")
            .hasRootCauseMessage("Routing key and payload identity do not match");
        subscriber.close();
    }

    @Test
    void invalidLaterInitialRouteDoesNotPartiallyEmitEarlierRoutes() {
        InMemoryDeploymentProjectionStore projectionStore = new InMemoryDeploymentProjectionStore();
        String corruptKey = RoutingStateKeys.aliasState("compileflow.deployment.", "default", "corrupt.flow", "prod");
        assertThat(projectionStore.compareAndSet(key(), null, payload("v1", System.currentTimeMillis(), 1L), "json",
                OPERATION_TIMEOUT))
            .isTrue();
        assertThat(projectionStore.compareAndSet(corruptKey, null, "{\"kind\":\"unknown\"}", "json", OPERATION_TIMEOUT))
            .isTrue();
        ProjectionStoreRoutingStateSubscriber subscriber =
                new ProjectionStoreRoutingStateSubscriber(projectionStore, List.of(key(), corruptKey), OPERATION_TIMEOUT);
        CopyOnWriteArrayList<DesiredRoutingState> events = new CopyOnWriteArrayList<>();

        assertThatThrownBy(() -> subscriber.start(events::add))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Failed to initialize routing state subscriptions");
        assertThat(events).isEmpty();
        subscriber.close();
    }

    @Test
    void failsStartupWhenInitialStateCannotBeApplied() {
        InMemoryDeploymentProjectionStore projectionStore = new InMemoryDeploymentProjectionStore();
        assertThat(projectionStore.compareAndSet(key(), null, payload("v1", System.currentTimeMillis(), 1L), "json",
                OPERATION_TIMEOUT))
            .isTrue();
        ProjectionStoreRoutingStateSubscriber subscriber = new ProjectionStoreRoutingStateSubscriber(projectionStore,
                Collections.singletonList(key()), OPERATION_TIMEOUT);

        assertThatThrownBy(() -> subscriber.start(ignored -> {
            throw new IllegalStateException("runtime admission rejected");
        }))
            .isInstanceOf(IllegalStateException.class)
            .hasMessageContaining("Failed to initialize routing state subscriptions")
            .hasRootCauseMessage("runtime admission rejected");
        subscriber.close();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void failedStartupReleasesSubscriptionsAndCanRetryAfterLinkageError(boolean failDuringRead) {
        LinkageError failure = new LinkageError("application dependency unavailable");
        AtomicBoolean reject = new AtomicBoolean(true);
        AtomicInteger activeSubscriptions = new AtomicInteger();
        DeploymentProjectionStore store = new DeploymentProjectionStore() {
            @Override
            public String read(String key, Duration timeout) {
                if (failDuringRead && reject.compareAndSet(true, false)) {
                    throw failure;
                }
                return payload("v1", 100L, 1L);
            }

            @Override
            public boolean compareAndSet(String key, String expectedContent, String content, String contentType,
                    Duration timeout) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Subscription subscribe(String key, UpdateCallback callback, Duration timeout) {
                activeSubscriptions.incrementAndGet();
                return activeSubscriptions::decrementAndGet;
            }
        };
        try (ProjectionStoreRoutingStateSubscriber subscriber =
                new ProjectionStoreRoutingStateSubscriber(store, List.of(key()), OPERATION_TIMEOUT)) {
            assertThatThrownBy(() -> subscriber.start(ignored -> {
                if (!failDuringRead && reject.compareAndSet(true, false)) {
                    throw failure;
                }
            })).isSameAs(failure);
            assertThat(activeSubscriptions).hasValue(0);

            CopyOnWriteArrayList<DesiredRoutingState> accepted = new CopyOnWriteArrayList<>();
            subscriber.start(accepted::add);
            assertThat(accepted).extracting(DesiredRoutingState::getRevision).containsExactly(1L);
            assertThat(activeSubscriptions).hasValue(1);
        }
        assertThat(activeSubscriptions).hasValue(0);
    }

    @Test
    void emitsHigherDesiredRevisionDespiteOlderTimestamp() {
        Fixture fixture = new Fixture();
        try {
            long now = System.currentTimeMillis();
            fixture.write("v1", now, 100);
            fixture.write("v2", now - 1_000, 101);

            assertThat(fixture.events)
                .extracting(DesiredRoutingState::getStableVersion, DesiredRoutingState::getRevision)
                .containsExactly(tuple("v1", 100L), tuple("v2", 101L));
        } finally {
            fixture.close();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void reentrantNewerAdmissionCannotBeOverwrittenByTheReturningCallback(boolean initialSnapshot) {
        InMemoryDeploymentProjectionStore projectionStore = new InMemoryDeploymentProjectionStore();
        String initial = payload("v1", 100L, 1L);
        String tombstone = payload(null, 300L, 3L);
        if (initialSnapshot) {
            assertThat(projectionStore.compareAndSet(key(), null, initial, "json", OPERATION_TIMEOUT)).isTrue();
        }
        CopyOnWriteArrayList<DesiredRoutingState> events = new CopyOnWriteArrayList<>();
        try (ProjectionStoreRoutingStateSubscriber subscriber =
                new ProjectionStoreRoutingStateSubscriber(projectionStore, List.of(key()), OPERATION_TIMEOUT)) {
            subscriber.start(state -> {
                events.add(state);
                if (state.getRevision() == 1L) {
                    assertThat(projectionStore.compareAndSet(key(), initial, tombstone, "json", OPERATION_TIMEOUT)).isTrue();
                }
            });
            if (!initialSnapshot) {
                assertThat(projectionStore.compareAndSet(key(), null, initial, "json", OPERATION_TIMEOUT)).isTrue();
            }
            String delayed = payload("v2", 200L, 2L);
            String conflicting = payload("v3", 300L, 3L);
            assertThat(projectionStore.compareAndSet(key(), tombstone, delayed, "json", OPERATION_TIMEOUT)).isTrue();
            assertThat(projectionStore.compareAndSet(key(), delayed, conflicting, "json", OPERATION_TIMEOUT)).isTrue();
            assertThat(projectionStore.compareAndSet(key(), conflicting, tombstone, "json", OPERATION_TIMEOUT)).isTrue();

            assertThat(events)
                .extracting(DesiredRoutingState::isDeleted, DesiredRoutingState::getRevision)
                .containsExactly(tuple(false, 1L), tuple(true, 3L), tuple(true, 3L));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectsConflictingReentryBeforeTheFirstAdmissionCompletes(boolean initialSnapshot) {
        InMemoryDeploymentProjectionStore projectionStore = new InMemoryDeploymentProjectionStore();
        String first = payload("v1", 100L, 1L);
        String conflicting = payload("v2", 100L, 1L);
        if (initialSnapshot) {
            assertThat(projectionStore.compareAndSet(key(), null, first, "json", OPERATION_TIMEOUT)).isTrue();
        }
        AtomicBoolean publishConflict = new AtomicBoolean(true);
        CopyOnWriteArrayList<DesiredRoutingState> events = new CopyOnWriteArrayList<>();
        try (ProjectionStoreRoutingStateSubscriber subscriber =
                new ProjectionStoreRoutingStateSubscriber(projectionStore, List.of(key()), OPERATION_TIMEOUT)) {
            subscriber.start(state -> {
                events.add(state);
                if (publishConflict.compareAndSet(true, false)) {
                    assertThat(projectionStore.compareAndSet(key(), first, conflicting, "json", OPERATION_TIMEOUT)).isTrue();
                }
            });
            if (!initialSnapshot) {
                assertThat(projectionStore.compareAndSet(key(), null, first, "json", OPERATION_TIMEOUT)).isTrue();
            }
            assertThat(projectionStore.compareAndSet(key(), conflicting, first, "json", OPERATION_TIMEOUT)).isTrue();

            assertThat(events)
                .extracting(DesiredRoutingState::getStableVersion, DesiredRoutingState::getRevision)
                .containsExactly(tuple("v1", 1L), tuple("v1", 1L));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void coalescesOlderAndIdenticalReentryOnlyWhileAdmissionIsActive(boolean identical) {
        InMemoryDeploymentProjectionStore projectionStore = new InMemoryDeploymentProjectionStore();
        String first = payload("v3", 300L, 3L);
        String nested = identical ? first : payload("v2", 200L, 2L);
        AtomicBoolean publishNested = new AtomicBoolean(true);
        CopyOnWriteArrayList<Long> revisions = new CopyOnWriteArrayList<>();
        try (ProjectionStoreRoutingStateSubscriber subscriber =
                new ProjectionStoreRoutingStateSubscriber(projectionStore, List.of(key()), OPERATION_TIMEOUT)) {
            subscriber.start(state -> {
                revisions.add(state.getRevision());
                if (publishNested.compareAndSet(true, false)) {
                    assertThat(projectionStore.compareAndSet(key(), first, nested, "json", OPERATION_TIMEOUT)).isTrue();
                }
            });
            assertThat(projectionStore.compareAndSet(key(), null, first, "json", OPERATION_TIMEOUT)).isTrue();
            assertThat(projectionStore.compareAndSet(key(), nested, first, "json", OPERATION_TIMEOUT)).isTrue();

            assertThat(revisions).containsExactly(3L, 3L);
        }
    }

    @Test
    void failedAdmissionDoesNotRetainItsInFlightRevisionOrPreventRetry() {
        InMemoryDeploymentProjectionStore projectionStore = new InMemoryDeploymentProjectionStore();
        String first = payload("v3", 300L, 3L);
        String older = payload("v2", 200L, 2L);
        AtomicBoolean rejectFirst = new AtomicBoolean(true);
        CopyOnWriteArrayList<Long> accepted = new CopyOnWriteArrayList<>();
        try (ProjectionStoreRoutingStateSubscriber subscriber =
                new ProjectionStoreRoutingStateSubscriber(projectionStore, List.of(key()), OPERATION_TIMEOUT)) {
            subscriber.start(state -> {
                if (rejectFirst.compareAndSet(true, false)) {
                    assertThat(projectionStore.compareAndSet(key(), first, older, "json", OPERATION_TIMEOUT)).isTrue();
                    throw new IllegalStateException("temporary admission failure");
                }
                accepted.add(state.getRevision());
            });
            assertThat(projectionStore.compareAndSet(key(), null, first, "json", OPERATION_TIMEOUT)).isTrue();
            assertThat(accepted).isEmpty();

            assertThat(projectionStore.compareAndSet(key(), older, older, "json", OPERATION_TIMEOUT)).isTrue();
            assertThat(projectionStore.compareAndSet(key(), older, first, "json", OPERATION_TIMEOUT)).isTrue();
            assertThat(accepted).containsExactly(2L, 3L);
        }
    }

    @Test
    void successfulNestedAdmissionSurvivesTheOuterCallbacksFailure() {
        InMemoryDeploymentProjectionStore projectionStore = new InMemoryDeploymentProjectionStore();
        String first = payload("v1", 100L, 1L);
        String tombstone = payload(null, 300L, 3L);
        String delayed = payload("v2", 200L, 2L);
        CopyOnWriteArrayList<Long> accepted = new CopyOnWriteArrayList<>();
        try (ProjectionStoreRoutingStateSubscriber subscriber =
                new ProjectionStoreRoutingStateSubscriber(projectionStore, List.of(key()), OPERATION_TIMEOUT)) {
            subscriber.start(state -> {
                if (state.getRevision() == 1L) {
                    assertThat(projectionStore.compareAndSet(key(), first, tombstone, "json", OPERATION_TIMEOUT)).isTrue();
                    throw new IllegalStateException("outer admission failed");
                }
                accepted.add(state.getRevision());
            });
            assertThat(projectionStore.compareAndSet(key(), null, first, "json", OPERATION_TIMEOUT)).isTrue();
            assertThat(projectionStore.compareAndSet(key(), tombstone, delayed, "json", OPERATION_TIMEOUT)).isTrue();
            assertThat(projectionStore.compareAndSet(key(), delayed, tombstone, "json", OPERATION_TIMEOUT)).isTrue();

            assertThat(accepted).containsExactly(3L, 3L);
        }
    }

    @Test
    void replaysIdenticalRevisionAndIgnoresOlderOrConflictingState() {
        Fixture fixture = new Fixture();
        try {
            long now = System.currentTimeMillis();
            fixture.write("v2", now, 100);
            fixture.write("v2", now, 100);
            fixture.write("v3", now + 1_000, 99);
            fixture.write("v4", now + 2_000, 100);

            assertThat(fixture.events)
                .extracting(DesiredRoutingState::getStableVersion, DesiredRoutingState::getRevision)
                .containsExactly(tuple("v2", 100L), tuple("v2", 100L));
        } finally {
            fixture.close();
        }
    }

    @Test
    void oldInitialSnapshotRemainsAuthoritative() {
        InMemoryDeploymentProjectionStore projectionStore = new InMemoryDeploymentProjectionStore();
        String key = key();
        long oldTimestamp = System.currentTimeMillis() - Duration.ofDays(1).toMillis();
        assertThat(projectionStore.compareAndSet(key, null, payload("v1", oldTimestamp, 7), "json", OPERATION_TIMEOUT))
            .isTrue();
        ProjectionStoreRoutingStateSubscriber subscriber = new ProjectionStoreRoutingStateSubscriber(projectionStore,
                Collections.singletonList(key), OPERATION_TIMEOUT);
        CopyOnWriteArrayList<DesiredRoutingState> events = new CopyOnWriteArrayList<>();
        try {
            subscriber.start(events::add);

            assertThat(events).extracting(DesiredRoutingState::getRevision).containsExactly(7L);
        } finally {
            subscriber.close();
        }
    }

    @Test
    void replaysTombstoneAndBlocksConflictingOrDelayedResurrection() {
        Fixture fixture = new Fixture();
        try {
            long now = System.currentTimeMillis();
            fixture.write("v1", now, 100);
            fixture.write(null, now + 1, 101);
            fixture.write(null, now + 1, 101);
            fixture.write("v2", now + 1, 101);
            fixture.write("v1", now + 2, 100);

            assertThat(fixture.events)
                .extracting(DesiredRoutingState::isDeleted, DesiredRoutingState::getRevision)
                .containsExactly(tuple(false, 100L), tuple(true, 101L), tuple(true, 101L));
        } finally {
            fixture.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " \t\r\n", "{\"kind\":\"unknown\"}"})
    void ignoresCorruptLiveUpdateAndRetainsLastAcceptedRevision(String content) {
        Fixture fixture = new Fixture();
        try {
            long now = System.currentTimeMillis();
            fixture.write("v1", now, 100);
            fixture.writeRaw(content);
            assertThat(fixture.events).extracting(DesiredRoutingState::getRevision).containsExactly(100L);

            fixture.write("v2", now + 1, 101);
            assertThat(fixture.events)
                .extracting(DesiredRoutingState::getStableVersion, DesiredRoutingState::getRevision)
                .containsExactly(tuple("v1", 100L), tuple("v2", 101L));
        } finally {
            fixture.close();
        }
    }

    @Test
    void ignoresLiveUpdateWithMismatchedIdentityWithoutAdvancingRevision() {
        Fixture fixture = new Fixture();
        try {
            long now = System.currentTimeMillis();
            fixture.write("v1", now, 100);
            fixture.writeRaw(RoutingStateCodec.aliasStateJson("default", "other.flow", "prod", "v2", null, null, 200L,
                    "test", now + 1));
            fixture.write("v3", now + 2, 101);

            assertThat(fixture.events)
                .extracting(DesiredRoutingState::getStableVersion, DesiredRoutingState::getRevision)
                .containsExactly(tuple("v1", 100L), tuple("v3", 101L));
        } finally {
            fixture.close();
        }
    }

    @Test
    void rejectedLiveStateDoesNotAdvanceTheAcceptedRevision() {
        InMemoryDeploymentProjectionStore projectionStore = new InMemoryDeploymentProjectionStore();
        ProjectionStoreRoutingStateSubscriber subscriber = new ProjectionStoreRoutingStateSubscriber(projectionStore,
                Collections.singletonList(key()), OPERATION_TIMEOUT);
        AtomicBoolean rejectFirstUpdate = new AtomicBoolean(true);
        CopyOnWriteArrayList<DesiredRoutingState> events = new CopyOnWriteArrayList<>();
        subscriber.start(change -> {
            if (rejectFirstUpdate.compareAndSet(true, false)) {
                throw new IllegalStateException("temporary admission failure");
            }
            events.add(change);
        });
        try {
            long now = System.currentTimeMillis();
            assertThat(projectionStore.compareAndSet(key(), null, payload("v1", now, 100L), "json", OPERATION_TIMEOUT)).isTrue();
            assertThat(projectionStore.compareAndSet(key(), payload("v1", now, 100L), payload("v2", now + 1L, 101L),
                    "json", OPERATION_TIMEOUT))
                .isTrue();

            assertThat(events)
                .extracting(DesiredRoutingState::getStableVersion, DesiredRoutingState::getRevision)
                .containsExactly(tuple("v2", 101L));
        } finally {
            subscriber.close();
        }
    }

    @Test
    void stopDuringStartupClosesTheSubscriptionCreatedByThatStartup() throws Exception {
        BlockingSubscribeProjectionStore projectionStore = new BlockingSubscribeProjectionStore();
        ProjectionStoreRoutingStateSubscriber subscriber = new ProjectionStoreRoutingStateSubscriber(projectionStore,
                Collections.singletonList(key()), OPERATION_TIMEOUT);
        AtomicReference<Throwable> startupFailure = new AtomicReference<>();
        Thread starter = new Thread(() -> {
            try {
                subscriber.start(ignored -> {});
            } catch (Throwable failure) {
                startupFailure.set(failure);
            }
        }, "routing-subscriber-start");
        Thread stopper = new Thread(subscriber::stop, "routing-subscriber-stop");

        starter.start();
        assertThat(projectionStore.subscribeEntered.await(5, TimeUnit.SECONDS)).isTrue();
        stopper.start();
        projectionStore.allowSubscribeReturn.countDown();
        starter.join(TimeUnit.SECONDS.toMillis(5));
        stopper.join(TimeUnit.SECONDS.toMillis(5));

        assertThat(starter.isAlive()).isFalse();
        assertThat(stopper.isAlive()).isFalse();
        assertThat(startupFailure.get()).isNull();
        assertThat(projectionStore.activeSubscriptions.get()).isZero();
        assertThat(projectionStore.closedSubscriptions.get()).isOne();
    }

    @Test
    void updateBetweenSubscriptionAndInitialReadIsNotLost() throws Exception {
        ReadDuringStartupProjectionStore projectionStore = new ReadDuringStartupProjectionStore();
        ProjectionStoreRoutingStateSubscriber subscriber = new ProjectionStoreRoutingStateSubscriber(projectionStore,
                Collections.singletonList(key()), OPERATION_TIMEOUT);
        CopyOnWriteArrayList<DesiredRoutingState> events = new CopyOnWriteArrayList<>();
        AtomicReference<Throwable> startupFailure = new AtomicReference<>();
        Thread starter = new Thread(() -> {
            try {
                subscriber.start(events::add);
            } catch (Throwable failure) {
                startupFailure.set(failure);
            }
        }, "routing-subscriber-start");
        try {
            starter.start();
            assertThat(projectionStore.readEntered.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(projectionStore.subscribed.get()).isTrue();
            assertThat(projectionStore.compareAndSet(key(), null, payload("v1", System.currentTimeMillis(), 1L), "json",
                    OPERATION_TIMEOUT))
                .isTrue();
            projectionStore.allowReadReturn.countDown();
            starter.join(TimeUnit.SECONDS.toMillis(5));

            assertThat(starter.isAlive()).isFalse();
            assertThat(startupFailure.get()).isNull();
            assertThat(events).extracting(DesiredRoutingState::getRevision).containsExactly(1L);
        } finally {
            projectionStore.allowReadReturn.countDown();
            subscriber.close();
        }
    }

    @Test
    void startupRetainsHighestValidRevisionDespiteDelayedInvalidAndConflictingCallbacks() throws Exception {
        ReadDuringStartupProjectionStore projectionStore = new ReadDuringStartupProjectionStore();
        ProjectionStoreRoutingStateSubscriber subscriber = new ProjectionStoreRoutingStateSubscriber(projectionStore,
                Collections.singletonList(key()), OPERATION_TIMEOUT);
        CopyOnWriteArrayList<DesiredRoutingState> events = new CopyOnWriteArrayList<>();
        AtomicReference<Throwable> startupFailure = new AtomicReference<>();
        Thread starter = new Thread(() -> {
            try {
                subscriber.start(events::add);
            } catch (Throwable failure) {
                startupFailure.set(failure);
            }
        }, "routing-subscriber-start");
        try {
            starter.start();
            assertThat(projectionStore.readEntered.await(5, TimeUnit.SECONDS)).isTrue();
            String first = payload("v1", System.currentTimeMillis(), 1L);
            String second = payload("v2", System.currentTimeMillis() + 1L, 2L);
            assertThat(projectionStore.compareAndSet(key(), null, first, "json", OPERATION_TIMEOUT)).isTrue();
            assertThat(projectionStore.compareAndSet(key(), first, second, "json", OPERATION_TIMEOUT)).isTrue();
            String older = payload("v1", System.currentTimeMillis(), 1L);
            assertThat(projectionStore.compareAndSet(key(), second, older, "json", OPERATION_TIMEOUT)).isTrue();
            assertThat(projectionStore.compareAndSet(key(), older, "not-json", "json", OPERATION_TIMEOUT)).isTrue();
            String conflict = payload("v3", System.currentTimeMillis() + 2L, 2L);
            assertThat(projectionStore.compareAndSet(key(), "not-json", conflict, "json", OPERATION_TIMEOUT)).isTrue();
            projectionStore.allowReadReturn.countDown();
            starter.join(TimeUnit.SECONDS.toMillis(5));

            assertThat(starter.isAlive()).isFalse();
            assertThat(startupFailure.get()).isNull();
            assertThat(events)
                .extracting(DesiredRoutingState::getStableVersion, DesiredRoutingState::getRevision)
                .containsExactly(tuple("v2", 2L));
        } finally {
            projectionStore.allowReadReturn.countDown();
            subscriber.close();
        }
    }

    @Test
    void startupBufferCoalescesIntermediateValuesPerKey() throws Exception {
        ReadDuringStartupProjectionStore projectionStore = new ReadDuringStartupProjectionStore();
        ProjectionStoreRoutingStateSubscriber subscriber = new ProjectionStoreRoutingStateSubscriber(projectionStore,
                Collections.singletonList(key()), OPERATION_TIMEOUT);
        CopyOnWriteArrayList<DesiredRoutingState> events = new CopyOnWriteArrayList<>();
        AtomicReference<Throwable> startupFailure = new AtomicReference<>();
        Thread starter = new Thread(() -> {
            try {
                subscriber.start(events::add);
            } catch (Throwable failure) {
                startupFailure.set(failure);
            }
        }, "routing-subscriber-start");
        try {
            starter.start();
            assertThat(projectionStore.readEntered.await(5, TimeUnit.SECONDS)).isTrue();
            String first = payload("v1", System.currentTimeMillis(), 1L);
            String second = payload("v2", System.currentTimeMillis() + 1L, 2L);
            assertThat(projectionStore.compareAndSet(key(), null, first, "json", OPERATION_TIMEOUT)).isTrue();
            assertThat(projectionStore.compareAndSet(key(), first, second, "json", OPERATION_TIMEOUT)).isTrue();
            projectionStore.allowReadReturn.countDown();
            starter.join(TimeUnit.SECONDS.toMillis(5));

            assertThat(starter.isAlive()).isFalse();
            assertThat(startupFailure.get()).isNull();
            assertThat(events)
                .extracting(DesiredRoutingState::getStableVersion, DesiredRoutingState::getRevision)
                .containsExactly(tuple("v2", 2L));
        } finally {
            projectionStore.allowReadReturn.countDown();
            subscriber.close();
        }
    }

    @Test
    void stopWaitsForAnInFlightCallbackAndRejectsLaterUpdates() throws Exception {
        InMemoryDeploymentProjectionStore projectionStore = new InMemoryDeploymentProjectionStore();
        ProjectionStoreRoutingStateSubscriber subscriber = new ProjectionStoreRoutingStateSubscriber(projectionStore,
                Collections.singletonList(key()), OPERATION_TIMEOUT);
        CountDownLatch callbackEntered = new CountDownLatch(1);
        CountDownLatch allowCallbackReturn = new CountDownLatch(1);
        CountDownLatch stopAttempted = new CountDownLatch(1);
        CountDownLatch stopReturned = new CountDownLatch(1);
        AtomicInteger applied = new AtomicInteger();
        subscriber.start(ignored -> {
            callbackEntered.countDown();
            try {
                if (!allowCallbackReturn.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Timed out waiting to finish callback");
                }
                applied.incrementAndGet();
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(failure);
            }
        });
        Thread writer = new Thread(() -> projectionStore.compareAndSet(key(), null,
                        payload("v1", System.currentTimeMillis(), 1L), "json", OPERATION_TIMEOUT),
                "routing-projection-store-writer");
        Thread stopper = new Thread(() -> {
            stopAttempted.countDown();
            subscriber.stop();
            stopReturned.countDown();
        }, "routing-subscriber-stop");
        try {
            writer.start();
            assertThat(callbackEntered.await(5, TimeUnit.SECONDS)).isTrue();
            stopper.start();
            assertThat(stopAttempted.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(stopReturned.await(100, TimeUnit.MILLISECONDS)).isFalse();

            allowCallbackReturn.countDown();
            writer.join(TimeUnit.SECONDS.toMillis(5));
            stopper.join(TimeUnit.SECONDS.toMillis(5));
            assertThat(writer.isAlive()).isFalse();
            assertThat(stopper.isAlive()).isFalse();
            assertThat(applied).hasValue(1);

            String current = projectionStore.read(key(), OPERATION_TIMEOUT);
            assertThat(projectionStore.compareAndSet(key(), current, payload("v2", System.currentTimeMillis(), 2L),
                    "json", OPERATION_TIMEOUT))
                .isTrue();
            assertThat(applied).hasValue(1);
        } finally {
            allowCallbackReturn.countDown();
            subscriber.close();
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void restartWaitsForPriorCallbacksAfterIncompleteDrain(boolean interruptStop) throws Exception {
        CapturedSubscriptionProjectionStore projectionStore = new CapturedSubscriptionProjectionStore();
        ProjectionStoreRoutingStateSubscriber subscriber =
                new ProjectionStoreRoutingStateSubscriber(projectionStore, List.of(key()), Duration.ofMillis(25));
        CountDownLatch callbackEntered = new CountDownLatch(1);
        CountDownLatch allowCallbackReturn = new CountDownLatch(1);
        AtomicReference<Throwable> callbackFailure = new AtomicReference<>();
        CopyOnWriteArrayList<Long> revisions = new CopyOnWriteArrayList<>();
        subscriber.start(ignored -> {
            callbackEntered.countDown();
            try {
                assertThat(allowCallbackReturn.await(5, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(failure);
            }
        });
        projectionStore.content = payload("v1", 100L, 1L);
        DeploymentProjectionStore.UpdateCallback firstCallback = projectionStore.callback.get();
        Thread writer = new Thread(() -> {
            try {
                firstCallback.onUpdate(key(), projectionStore.content);
            } catch (Throwable failure) {
                callbackFailure.set(failure);
            }
        }, "routing-subscriber-prior-callback");
        try {
            writer.start();
            assertThat(callbackEntered.await(5, TimeUnit.SECONDS)).isTrue();
            if (interruptStop) {
                Thread.currentThread().interrupt();
            }
            try {
                subscriber.stop();
                assertThat(Thread.currentThread().isInterrupted()).isEqualTo(interruptStop);
            } finally {
                Thread.interrupted();
            }
            assertThatThrownBy(() -> subscriber.start(change -> revisions.add(change.getRevision())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Previous routing state callbacks are still draining");

            allowCallbackReturn.countDown();
            writer.join(TimeUnit.SECONDS.toMillis(5));
            assertThat(writer.isAlive()).isFalse();
            assertThat(callbackFailure.get()).isNull();
            subscriber.start(change -> revisions.add(change.getRevision()));
            assertThat(revisions).containsExactly(1L);
            projectionStore.callback.get().onUpdate(key(), payload("v3", 300L, 3L));
            projectionStore.callback.get().onUpdate(key(), payload("v2", 200L, 2L));
            assertThat(revisions).containsExactly(1L, 3L);
        } finally {
            allowCallbackReturn.countDown();
            writer.join(TimeUnit.SECONDS.toMillis(5));
            subscriber.close();
        }
    }

    @Test
    void callbacksFromAStoppedSubscriptionCannotEnterTheRestartedSubscriber() {
        CapturedSubscriptionProjectionStore projectionStore = new CapturedSubscriptionProjectionStore();
        ProjectionStoreRoutingStateSubscriber subscriber =
                new ProjectionStoreRoutingStateSubscriber(projectionStore, List.of(key()), OPERATION_TIMEOUT);
        CopyOnWriteArrayList<Long> priorRevisions = new CopyOnWriteArrayList<>();
        CopyOnWriteArrayList<Long> currentRevisions = new CopyOnWriteArrayList<>();
        try {
            subscriber.start(change -> priorRevisions.add(change.getRevision()));
            DeploymentProjectionStore.UpdateCallback priorCallback = projectionStore.callback.get();
            subscriber.stop();
            subscriber.start(change -> currentRevisions.add(change.getRevision()));
            // Delivery queued by a retired listener must not borrow the new subscription's gate.
            priorCallback.onUpdate(key(), payload("v1", 100L, 1L));
            projectionStore.callback.get().onUpdate(key(), payload("v2", 200L, 2L));

            assertThat(priorRevisions).isEmpty();
            assertThat(currentRevisions).containsExactly(2L);
        } finally {
            subscriber.close();
        }
    }

    @Test
    void stopFromCallbackFailsFastWithoutCorruptingSubscriberState() {
        InMemoryDeploymentProjectionStore projectionStore = new InMemoryDeploymentProjectionStore();
        ProjectionStoreRoutingStateSubscriber subscriber = new ProjectionStoreRoutingStateSubscriber(projectionStore,
                Collections.singletonList(key()), OPERATION_TIMEOUT);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicInteger applied = new AtomicInteger();
        subscriber.start(ignored -> {
            applied.incrementAndGet();
            try {
                subscriber.stop();
            } catch (Throwable callbackFailure) {
                failure.set(callbackFailure);
            }
        });
        try {
            assertThat(projectionStore.compareAndSet(key(), null, payload("v1", System.currentTimeMillis(), 1L), "json",
                    OPERATION_TIMEOUT))
                .isTrue();

            assertThat(applied).hasValue(1);
            assertThat(failure.get())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("DesiredRoutingStateSubscriber cannot be stopped from its callback");
        } finally {
            subscriber.close();
        }
    }

    @Test
    void callbackLifecycleCallCannotDeadlockConcurrentStop() throws Exception {
        InMemoryDeploymentProjectionStore projectionStore = new InMemoryDeploymentProjectionStore();
        ProjectionStoreRoutingStateSubscriber subscriber = new ProjectionStoreRoutingStateSubscriber(projectionStore,
                Collections.singletonList(key()), OPERATION_TIMEOUT);
        CountDownLatch callbackEntered = new CountDownLatch(1);
        CountDownLatch invokeCallbackStop = new CountDownLatch(1);
        AtomicReference<Throwable> callbackFailure = new AtomicReference<>();
        subscriber.start(ignored -> {
            callbackEntered.countDown();
            try {
                assertThat(invokeCallbackStop.await(5, TimeUnit.SECONDS)).isTrue();
                subscriber.stop();
            } catch (Throwable failure) {
                callbackFailure.set(failure);
            }
        });
        Thread writer = new Thread(() -> projectionStore.compareAndSet(key(), null,
                        payload("v1", System.currentTimeMillis(), 1L), "json", OPERATION_TIMEOUT),
                "routing-projection-store-writer");
        Thread stopper = new Thread(subscriber::stop, "routing-subscriber-stop");
        try {
            writer.start();
            assertThat(callbackEntered.await(5, TimeUnit.SECONDS)).isTrue();
            stopper.start();
            invokeCallbackStop.countDown();

            writer.join(TimeUnit.SECONDS.toMillis(5));
            stopper.join(TimeUnit.SECONDS.toMillis(5));
            assertThat(writer.isAlive()).isFalse();
            assertThat(stopper.isAlive()).isFalse();
            assertThat(callbackFailure.get())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("DesiredRoutingStateSubscriber cannot be stopped from its callback");
        } finally {
            invokeCallbackStop.countDown();
            subscriber.close();
        }
    }

    @Test
    void differentAliasKeysDoNotBlockEachOthersCallbacks() throws Exception {
        InMemoryDeploymentProjectionStore projectionStore = new InMemoryDeploymentProjectionStore();
        String secondKey = key("second.flow");
        ProjectionStoreRoutingStateSubscriber subscriber =
                new ProjectionStoreRoutingStateSubscriber(projectionStore, List.of(key(), secondKey), OPERATION_TIMEOUT);
        CountDownLatch firstCallbackEntered = new CountDownLatch(1);
        CountDownLatch finishFirstCallback = new CountDownLatch(1);
        CountDownLatch secondCallbackCompleted = new CountDownLatch(1);
        subscriber.start(change -> {
            if ("demo.flow".equals(change.getCode())) {
                firstCallbackEntered.countDown();
                try {
                    assertThat(finishFirstCallback.await(5, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(failure);
                }
            } else {
                secondCallbackCompleted.countDown();
            }
        });
        Thread firstWriter = new Thread(() -> projectionStore.compareAndSet(key(), null,
                        payload("demo.flow", "v1", System.currentTimeMillis(), 1L), "json", OPERATION_TIMEOUT),
                "first-routing-projection-store-writer");
        Thread secondWriter = new Thread(() -> projectionStore.compareAndSet(secondKey, null,
                        payload("second.flow", "v1", System.currentTimeMillis(), 1L), "json", OPERATION_TIMEOUT),
                "second-routing-projection-store-writer");
        try {
            firstWriter.start();
            assertThat(firstCallbackEntered.await(5, TimeUnit.SECONDS)).isTrue();
            secondWriter.start();

            assertThat(secondCallbackCompleted.await(2, TimeUnit.SECONDS)).isTrue();
        } finally {
            finishFirstCallback.countDown();
            firstWriter.join(TimeUnit.SECONDS.toMillis(5));
            secondWriter.join(TimeUnit.SECONDS.toMillis(5));
            subscriber.close();
        }
    }

    private static final class Fixture implements AutoCloseable {
        private final InMemoryDeploymentProjectionStore projectionStore = new InMemoryDeploymentProjectionStore();
        private final CopyOnWriteArrayList<DesiredRoutingState> events = new CopyOnWriteArrayList<>();
        private final ProjectionStoreRoutingStateSubscriber subscriber;

        private Fixture() {
            subscriber = new ProjectionStoreRoutingStateSubscriber(projectionStore, Collections.singletonList(key()),
                    OPERATION_TIMEOUT);
            subscriber.start(events::add);
        }

        private void write(String stableVersion, long updatedAt, long revision) {
            writeRaw(payload(stableVersion, updatedAt, revision));
        }

        private void writeRaw(String payload) {
            String key = key();
            String current = projectionStore.read(key, OPERATION_TIMEOUT);
            assertThat(projectionStore.compareAndSet(key, current, payload, "json", OPERATION_TIMEOUT)).isTrue();
        }

        @Override
        public void close() {
            subscriber.close();
        }
    }

    private static final class CapturedSubscriptionProjectionStore implements DeploymentProjectionStore {
        private final AtomicReference<UpdateCallback> callback = new AtomicReference<>();
        private volatile String content;

        @Override
        public String read(String key, Duration timeout) {
            return content;
        }

        @Override
        public boolean compareAndSet(String key, String expectedContent, String content, String contentType,
                Duration timeout) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Subscription subscribe(String key, UpdateCallback listener, Duration timeout) {
            callback.set(listener);
            return () -> callback.compareAndSet(listener, null);
        }
    }

    private static final class BlockingSubscribeProjectionStore implements DeploymentProjectionStore {
        private final CountDownLatch subscribeEntered = new CountDownLatch(1);
        private final CountDownLatch allowSubscribeReturn = new CountDownLatch(1);
        private final AtomicInteger activeSubscriptions = new AtomicInteger();
        private final AtomicInteger closedSubscriptions = new AtomicInteger();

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
        public Subscription subscribe(String key, UpdateCallback callback, Duration timeout) throws Exception {
            subscribeEntered.countDown();
            if (!allowSubscribeReturn.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting to finish subscription");
            }
            activeSubscriptions.incrementAndGet();
            AtomicBoolean open = new AtomicBoolean(true);
            return () -> {
                if (open.compareAndSet(true, false)) {
                    activeSubscriptions.decrementAndGet();
                    closedSubscriptions.incrementAndGet();
                }
            };
        }
    }

    private static final class ReadDuringStartupProjectionStore implements DeploymentProjectionStore {
        private final InMemoryDeploymentProjectionStore delegate = new InMemoryDeploymentProjectionStore();
        private final CountDownLatch readEntered = new CountDownLatch(1);
        private final CountDownLatch allowReadReturn = new CountDownLatch(1);
        private final AtomicBoolean subscribed = new AtomicBoolean();

        @Override
        public String read(String key, Duration timeout) throws Exception {
            String valueBeforeWait = delegate.read(key, timeout);
            readEntered.countDown();
            if (!allowReadReturn.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting to finish initial read");
            }
            return valueBeforeWait;
        }

        @Override
        public boolean compareAndSet(String key, String expectedContent, String content, String contentType,
                Duration timeout) throws Exception {
            return delegate.compareAndSet(key, expectedContent, content, contentType, timeout);
        }

        @Override
        public Subscription subscribe(String key, UpdateCallback callback, Duration timeout) throws Exception {
            Subscription subscription = delegate.subscribe(key, callback, timeout);
            subscribed.set(true);
            return subscription;
        }
    }
}
