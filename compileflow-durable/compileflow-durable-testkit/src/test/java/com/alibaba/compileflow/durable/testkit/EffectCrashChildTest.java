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
package com.alibaba.compileflow.durable.testkit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.testkit.EffectCrashChild.Stage;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EffectCrashChildTest {
    @TempDir
    Path directory;
    private final Worker worker = new Worker();

    @Test
    void confirmedReceiptStillRequiresPhysicalDeath() throws Exception {
        Stage.RESPONSE_CONFIRMED.mark(directory);
        try (EffectCrashChild child = child(System.nanoTime())) {
            child.awaitResponse();
            assertThat(worker.isAlive()).isTrue();
            child.kill();
            assertThat(worker.isAlive()).isFalse();
        }
        assertThat(worker.kills).isOne();
    }

    @Test
    void earlyExitCannotPassEvenWithAReceipt() throws Exception {
        Stage.RESPONSE_CONFIRMED.mark(directory);
        worker.exited = true;
        try (EffectCrashChild child = child(System.nanoTime())) {
            assertThatThrownBy(child::awaitResponse)
                .isInstanceOf(AssertionError.class)
                .hasMessageContainingAll("exited before SIGKILL", "stage=RESPONSE_CONFIRMED", "exit=1");
        }
        assertThat(worker.kills).isZero();
    }

    @Test
    void timeoutReportsOnlyControlledMetadataAndCleansUp() throws Exception {
        Stage.LOADING_RUNTIME.mark(directory);
        Files.writeString(directory.resolve("child.log"), "untrusted output");
        try (EffectCrashChild child = child(System.nanoTime() - TimeUnit.SECONDS.toNanos(21))) {
            assertThatThrownBy(child::awaitResponse)
                .isInstanceOf(AssertionError.class)
                .hasMessageContainingAll("Timed out", "stage=LOADING_RUNTIME", "mode=COMPILED", "elapsedMs=",
                        "exit=running")
                .hasMessageNotContaining("untrusted output");
        }
        assertThat(worker.isAlive()).isFalse();
        assertThat(worker.kills).isOne();
    }

    @Test
    void interruptionIsRestoredAfterPhysicalCleanup() {
        try {
            Thread.currentThread().interrupt();
            assertThatThrownBy(() -> {
                try (EffectCrashChild child = child(System.nanoTime())) {
                    child.awaitResponse();
                }
            }).isInstanceOf(InterruptedException.class);
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
            assertThat(worker.isAlive()).isFalse();
        } finally {
            Thread.interrupted();
        }
    }

    private EffectCrashChild child(long started) {
        return new EffectCrashChild(worker, ProcessRuntimeMode.COMPILED, directory, started);
    }

    // Separate the kill request from physical exit without starting another JVM.
    private static final class Worker extends Process {
        private int kills;
        private boolean exited;

        @Override
        public Process destroyForcibly() {
            kills++;
            return this;
        }

        @Override
        public boolean waitFor(long timeout, TimeUnit unit) throws InterruptedException {
            if (Thread.interrupted()) {
                throw new InterruptedException();
            }
            assertThat(kills).isOne();
            exited = true;
            return true;
        }

        @Override
        public int exitValue() {
            if (!exited) {
                throw new IllegalThreadStateException();
            }
            return 1;
        }

        @Override
        public int waitFor() {
            throw new AssertionError("Unbounded wait");
        }

        @Override
        public void destroy() {
            throw new AssertionError("Expected forced termination");
        }

        @Override
        public InputStream getInputStream() {
            return InputStream.nullInputStream();
        }

        @Override
        public InputStream getErrorStream() {
            return InputStream.nullInputStream();
        }

        @Override
        public OutputStream getOutputStream() {
            return OutputStream.nullOutputStream();
        }
    }
}
