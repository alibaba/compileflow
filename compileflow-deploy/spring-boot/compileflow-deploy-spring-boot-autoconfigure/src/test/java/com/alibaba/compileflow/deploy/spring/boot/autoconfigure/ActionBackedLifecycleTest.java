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
package com.alibaba.compileflow.deploy.spring.boot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.turbo.TurboFilter;
import ch.qos.logback.core.spi.FilterReply;
import org.slf4j.LoggerFactory;
import org.slf4j.Marker;
import com.alibaba.compileflow.deploy.runtime.DeploymentRuntime;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.CompileFlowDeploymentProperties;
import com.alibaba.compileflow.deploy.spring.boot.autoconfigure.properties.DeploymentRuntimeProperties;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

class ActionBackedLifecycleTest {
    @Test
    void startsAndStopsExactlyOnce() {
        AtomicInteger starts = new AtomicInteger();
        AtomicInteger stops = new AtomicInteger();
        AtomicInteger callbacks = new AtomicInteger();
        ActionBackedLifecycle lifecycle =
                new ActionBackedLifecycle(starts::incrementAndGet, stops::incrementAndGet, 123);

        lifecycle.start();
        lifecycle.start();
        lifecycle.stop(callbacks::incrementAndGet);
        lifecycle.stop(callbacks::incrementAndGet);

        assertThat(starts).hasValue(1);
        assertThat(stops).hasValue(1);
        assertThat(callbacks).hasValue(2);
        assertThat(lifecycle.isRunning()).isFalse();
        assertThat(lifecycle.getPhase()).isEqualTo(123);
    }

    @Test
    void runtimeLifecycleOutcomeDoesNotDependOnLogging() {
        DeploymentRuntime runtime = mock(DeploymentRuntime.class);
        var lifecycle = new CompileFlowDeployRuntimeAutoConfiguration().deploymentRuntimeLifecycle(runtime);
        LoggerContext loggerContext = (LoggerContext) LoggerFactory.getILoggerFactory();
        AtomicInteger diagnosticAttempts = new AtomicInteger();
        TurboFilter filter = new TurboFilter() {
            @Override
            public FilterReply decide(Marker marker, Logger logger, Level level, String format, Object[] params,
                    Throwable failure) {
                if (logger.getName().equals(CompileFlowDeployRuntimeAutoConfiguration.class.getName())) {
                    diagnosticAttempts.incrementAndGet();
                    throw new IllegalStateException("diagnostic unavailable");
                }
                return FilterReply.NEUTRAL;
            }
        };
        loggerContext.addTurboFilter(filter);
        try {
            lifecycle.start();
            assertThat(lifecycle.isRunning()).isTrue();
            lifecycle.stop();
            assertThat(lifecycle.isRunning()).isFalse();
            verify(runtime).start();
            verify(runtime).stop();
            assertThat(diagnosticAttempts.get()).isEqualTo(2);
        } finally {
            loggerContext.getTurboFilterList().remove(filter);
        }
    }

    @Test
    void ownedRuntimeThreadsDoNotInheritCallerContext() throws Exception {
        InheritableThreadLocal<String> callerContext = new InheritableThreadLocal<>();
        callerContext.set("request-scope");
        CompileFlowDeploymentProperties properties = mock(CompileFlowDeploymentProperties.class);
        DeploymentRuntimeProperties runtimeProperties = mock(DeploymentRuntimeProperties.class);
        when(properties.getRuntime()).thenReturn(runtimeProperties);
        when(runtimeProperties.getInstallationConcurrency()).thenReturn(1);
        var configuration = new CompileFlowDeployRuntimeAutoConfiguration();
        var executor = configuration.deployRuntimeExecutor(properties);
        var scheduler = configuration.deployRuntimeRetryScheduler();
        try {
            assertThat(executor.submit(callerContext::get).get(5, TimeUnit.SECONDS)).isNull();
            assertThat(scheduler.submit(callerContext::get).get(5, TimeUnit.SECONDS)).isNull();
            assertThat(callerContext.get()).isEqualTo("request-scope");
        } finally {
            executor.shutdownNow();
            scheduler.shutdownNow();
            callerContext.remove();
        }
    }

    @Test
    void reportsStoppedAndInvokesCallbackWhenStopActionFails() {
        ActionBackedLifecycle lifecycle = new ActionBackedLifecycle(() -> {}, () -> {
            throw new IllegalStateException("stop failed");
        }, 0);
        AtomicInteger callbacks = new AtomicInteger();
        lifecycle.start();

        Assertions
            .assertThatThrownBy(() -> lifecycle.stop(callbacks::incrementAndGet))
            .isInstanceOf(IllegalStateException.class)
            .hasMessage("stop failed");

        assertThat(callbacks).hasValue(1);
        assertThat(lifecycle.isRunning()).isFalse();
    }
}
