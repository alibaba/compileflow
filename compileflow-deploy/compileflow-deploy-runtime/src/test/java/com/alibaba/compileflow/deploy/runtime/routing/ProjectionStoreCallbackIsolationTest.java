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
import static org.assertj.core.api.Assertions.catchThrowable;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import com.alibaba.compileflow.deploy.spi.projection.DeploymentProjectionStore;
import com.alibaba.compileflow.deploy.testkit.InMemoryDeploymentProjectionStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;

class ProjectionStoreCallbackIsolationTest {
    private static final Duration TIMEOUT = Duration.ofSeconds(1);

    @ParameterizedTest
    @EnumSource(Dispatch.class)
    void diagnosticFailureCannotChangeSuccessfulCasOrEscapeCallbackDispatch(Dispatch dispatch) {
        InMemoryDeploymentProjectionStore store = new InMemoryDeploymentProjectionStore();
        AtomicReference<Runnable> queued = new AtomicReference<>();
        AtomicInteger callbackAttempts = new AtomicInteger();
        List<String> observed = new ArrayList<>();
        store.subscribe("routing", new DeploymentProjectionStore.UpdateCallback() {
            @Override
            public void onUpdate(String key, String content) {
                callbackAttempts.incrementAndGet();
                throw new IllegalStateException("callback unavailable");
            }

            @Override
            public Executor executor() {
                return switch (dispatch) {
                    case TRANSPORT_THREAD -> null;
                    case INLINE_EXECUTOR -> Runnable::run;
                    case QUEUED_EXECUTOR -> queued::set;
                };
            }
        }, TIMEOUT);
        store.subscribe("routing", (key, content) -> observed.add(content), TIMEOUT);

        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        AtomicInteger diagnostics = new AtomicInteger();
        TurboFilter filter = new TurboFilter() {
            @Override
            public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] arguments,
                    Throwable failure) {
                if (logger.getName().equals(InMemoryDeploymentProjectionStore.class.getName())) {
                    diagnostics.incrementAndGet();
                    throw new IllegalStateException("logging unavailable");
                }
                return FilterReply.NEUTRAL;
            }
        };
        filter.start();
        context.addTurboFilter(filter);
        try {
            AtomicBoolean successful = new AtomicBoolean();
            Throwable failure = catchThrowable(() -> {
                successful.set(store.compareAndSet("routing", null, "v1", "text/plain", TIMEOUT));
                if (dispatch == Dispatch.QUEUED_EXECUTOR) {
                    queued.get().run();
                }
            });

            assertThat(store.read("routing", TIMEOUT)).isEqualTo("v1");
            assertThat(successful).isTrue();
            assertThat(observed).containsExactly("v1");
            assertThat(failure).isNull();
            assertThat(callbackAttempts).hasValue(1);
            assertThat(diagnostics.get()).isPositive();
        } finally {
            context.getTurboFilterList().remove(filter);
            filter.stop();
        }
    }

    private enum Dispatch {
        TRANSPORT_THREAD,
        INLINE_EXECUTOR,
        QUEUED_EXECUTOR
    }
}
