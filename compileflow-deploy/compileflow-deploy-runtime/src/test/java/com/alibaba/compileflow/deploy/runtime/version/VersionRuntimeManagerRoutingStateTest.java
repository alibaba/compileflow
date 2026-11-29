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
package com.alibaba.compileflow.deploy.runtime.version;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.core.routing.LocalRoutingState;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class VersionRuntimeManagerRoutingStateTest {
    @Test
    void rejectsMismatchedInstallationStateBeforeCreatingAnOwnedScheduler() {
        try (ProcessEngine engine = ProcessEngineFactory.create()) {
            ProcessArtifactRuntimeLoader loader = new ProcessArtifactRuntimeLoader(engine);
            assertThatThrownBy(() -> VersionRuntimeManager.withOwnedRetryScheduler(ref -> {
                        throw new AssertionError("Construction must not resolve artifacts");
                    }, loader, Runnable::run, new LocalRoutingState(), Duration.ofSeconds(1), 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Runtime installation and execution must share the same installed-version state");
        }
    }

    @Test
    void rejectsMismatchedInstallationStateWithoutClosingABorrowedScheduler() throws Exception {
        ScheduledExecutorService retryScheduler = Executors.newSingleThreadScheduledExecutor();
        try (ProcessEngine engine = ProcessEngineFactory.create()) {
            ProcessArtifactRuntimeLoader loader = new ProcessArtifactRuntimeLoader(engine);
            assertThatThrownBy(() -> new VersionRuntimeManager(ref -> {
                        throw new AssertionError("Construction must not resolve artifacts");
                    }, loader, Runnable::run, retryScheduler, new LocalRoutingState(), Duration.ofSeconds(1), 1))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Runtime installation and execution must share the same installed-version state");
            assertThat(retryScheduler.isShutdown()).isFalse();
        } finally {
            retryScheduler.shutdownNow();
            assertThat(retryScheduler.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }
}
