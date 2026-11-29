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
package com.alibaba.compileflow.engine.core.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessObservabilityConfig;
import com.alibaba.compileflow.engine.core.DefaultProcessEngine;
import com.alibaba.compileflow.engine.core.assembly.EngineAssembly;
import com.alibaba.compileflow.engine.core.assembly.EngineDependencies;
import com.alibaba.compileflow.engine.core.event.ProcessEventPublisher;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;

class FailureLoggingBoundaryTest {
    private static final String SECRET = "credential=private-token <source>business-input</source>";

    @ParameterizedTest
    @EnumSource(FailurePoint.class)
    void diagnosticsExcludeApplicationMessagesAtEveryLogLevel(FailurePoint point) {
        IllegalStateException failure = new IllegalStateException(SECRET, new IllegalArgumentException(SECRET));
        failure.addSuppressed(new IllegalStateException(SECRET));
        Logger logger = (Logger) LoggerFactory.getLogger(point.loggerType);
        Level previous = logger.getLevel();
        boolean additive = logger.isAdditive();
        ListAppender<ILoggingEvent> events = new ListAppender<>();
        events.start();
        logger.addAppender(events);
        logger.setLevel(Level.DEBUG);
        logger.setAdditive(false);
        try {
            switch (point) {
                case CODE_GENERATION -> failCodeGeneration(failure);
                case LISTENER, ASYNC_DELIVERY -> failEventDelivery(point, failure);
            }
            assertThat(events.list)
                .anySatisfy(event -> assertThat(event.getFormattedMessage())
                    .contains(IllegalStateException.class.getName()));
            assertThat(events.list).allSatisfy(event -> {
                assertThat(event.getThrowableProxy()).isNull();
                assertThat(event.getFormattedMessage()).doesNotContain(SECRET);
            });
            assertThat(failure.getCause().getMessage()).isEqualTo(SECRET);
            assertThat(failure.getSuppressed()).hasSize(1);
        } finally {
            logger.detachAppender(events);
            events.stop();
            logger.setLevel(previous);
            logger.setAdditive(additive);
        }
    }

    private static void failCodeGeneration(IllegalStateException failure) {
        ProcessEngineConfig config = ProcessEngineConfig.builder().build();
        EngineDependencies base = EngineAssembly.assemble(config);
        EngineDependencies dependencies = new EngineDependencies((definition, binding, loader) -> {
                    throw failure;
                }, base.scriptExecutors(), base.javaCompiler(), base.localRoutingState(), base.aliasAdmission(),
                base.componentResolver(), base.extensions());
        try (DefaultProcessEngine engine = new DefaultProcessEngine(config, dependencies)) {
            assertThatThrownBy(() -> engine
                .tooling()
                .generateJavaCode(ProcessDefinition.inline(ProcessModelType.TBBPM, "logging.boundary", "<flow/>")))
                .cause()
                .isSameAs(failure);
        }
    }

    private static void failEventDelivery(FailurePoint point, IllegalStateException failure) {
        AtomicInteger delivered = new AtomicInteger();
        boolean async = point == FailurePoint.ASYNC_DELIVERY;
        ProcessEventPublisher publisher = new ProcessEventPublisher(ProcessObservabilityConfig
            .builder()
            .eventsAsync(async)
            .build(), List.of(event -> {
            throw failure;
        }, event -> delivered.incrementAndGet()), command -> {
            throw failure;
        });
        publisher.publishExecutionStarted("default", "logging.boundary", "invocation-1", "trace-1");
        assertThat(delivered).hasValue(async ? 0 : 1);
    }

    private enum FailurePoint {
        CODE_GENERATION(DefaultProcessEngine.class),
        LISTENER(ProcessEventPublisher.class),
        ASYNC_DELIVERY(ProcessEventPublisher.class);
        private final Class<?> loggerType;

        FailurePoint(Class<?> loggerType) {
            this.loggerType = loggerType;
        }
    }
}
