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
package com.alibaba.compileflow.engine.spring.boot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.spring.boot.autoconfigure.properties.ProcessEngineProperties;
import java.util.Map;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MapPropertySource;

class ProcessEngineEnabledConditionTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(CompileFlowEnginePropertiesAutoConfiguration.class,
                CompileFlowEngineAutoConfiguration.class));

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"true", "TRUE", " true ", "on", "yes", "1"})
    void boundEnabledFlagCreatesAnEngine(String raw) {
        withFlag(raw).run(context -> {
            assertThat(context).hasNotFailed().hasSingleBean(ProcessEngine.class);
            assertThat(context.getBean(ProcessEngineProperties.class).isEnabled()).isTrue();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"false", "FALSE", " false ", "off", "no", "0"})
    void boundDisabledFlagDoesNotCreateAnEngine(String raw) {
        withFlag(raw).run(context -> {
            assertThat(context).hasNotFailed().doesNotHaveBean(ProcessEngine.class);
            assertThat(context.getBean(ProcessEngineProperties.class).isEnabled()).isFalse();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   ", "UNKNOWN"})
    void explicitInvalidFlagsFailInsteadOfUsingTheMissingDefault(String raw) {
        withFlag(raw).run(context -> assertThat(context).hasFailed());
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowEnginePropertiesAutoConfiguration.class))
            .withInitializer(context -> context
                .getEnvironment()
                .getPropertySources()
                .addFirst(new MapPropertySource("invalidEngineFlag", Map.of("compileflow.engine.enabled", raw))))
            .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void diagnosticFailureDoesNotAbortEngineStartup() {
        LoggerContext loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory();
        AtomicInteger diagnosticAttempts = new AtomicInteger();
        TurboFilter filter = new TurboFilter() {
            @Override
            public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] params,
                    Throwable failure) {
                if (logger.getName().equals(CompileFlowEngineAutoConfiguration.class.getName())) {
                    diagnosticAttempts.incrementAndGet();
                    throw new IllegalStateException("diagnostic unavailable");
                }
                return FilterReply.NEUTRAL;
            }
        };
        loggerContext.addTurboFilter(filter);
        try {
            runner.run(context -> {
                assertThat(context).hasNotFailed().hasSingleBean(ProcessEngine.class);
                assertThat(context.getBean(ProcessEngine.class)).isNotNull();
            });
            assertThat(diagnosticAttempts.get()).isGreaterThanOrEqualTo(2);
        } finally {
            loggerContext.getTurboFilterList().remove(filter);
        }
    }

    private ApplicationContextRunner withFlag(String raw) {
        return runner.withInitializer(context -> {
            if (raw != null) {
                context
                    .getEnvironment()
                    .getPropertySources()
                    .addFirst(new MapPropertySource("exactEngineFlag", Map.of("compileflow.engine.enabled", raw)));
            }
        });
    }
}
