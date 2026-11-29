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
package com.alibaba.compileflow.durable.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import com.alibaba.compileflow.engine.spi.script.ScriptExecutor;
import com.alibaba.compileflow.engine.spi.script.ScriptProgram;
import com.alibaba.compileflow.engine.spi.script.ScriptProgramSpec;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class DurableExtensionCleanupFailureTest {
    private static AssertionError failure;
    private static final AtomicInteger CLOSES = new AtomicInteger();
    @TempDir
    Path directory;

    @Test
    void failedSelectionAndClosePreserveTheSameOriginalError() throws Exception {
        failure = new AssertionError("script selection failed");
        CLOSES.set(0);
        try (URLClassLoader loader = DurableExtensionTestLoader.create(directory, FailingScriptExecutor.class)) {
            DurableProcessEngineConfig config =
                    DurableProcessEngineConfig.builder(mock(DurableStore.class)).classLoader(loader).build();
            assertThatThrownBy(() -> DurableProcessEngineFactory.create(config)).isSameAs(failure);
            assertThat(CLOSES).hasValue(1);
            assertThat(failure.getSuppressed()).isEmpty();
        }
    }

    @ExtensionRealization
    public static final class FailingScriptExecutor implements ScriptExecutor, AutoCloseable {
        @Override
        public String language() {
            throw failure;
        }

        @Override
        public void validate(ScriptProgramSpec spec) {
            throw new UnsupportedOperationException();
        }

        @Override
        public ScriptProgram compile(ScriptProgramSpec spec) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Object evaluate(ScriptProgram script, Map<String, ?> context) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void close() {
            CLOSES.incrementAndGet();
            throw failure;
        }
    }
}
