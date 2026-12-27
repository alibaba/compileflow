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

import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/**
 * Owns one disposable Effect worker. Only empty, fixed-name markers cross the diagnostic
 * boundary. JVM startup output and JDBC exceptions may contain connection settings.
 */
record EffectCrashChild(Process process, ProcessRuntimeMode mode, Path directory, long started)
        implements AutoCloseable {
    enum Stage {
        OPENING_STORE,
        LOADING_DEFINITION,
        LOADING_RUNTIME,
        PREPARING_HTTP,
        CLAIMING_EFFECT,
        SENDING_REQUEST,
        RESPONSE_CONFIRMED;
        void mark(Path directory) throws IOException {
            Files.createFile(directory.resolve(name()));
        }

        boolean reached(Path directory) {
            return Files.isRegularFile(directory.resolve(name()));
        }
    }

    static EffectCrashChild start(ProcessBuilder builder, ProcessRuntimeMode mode, Path directory) throws IOException {
        Process child = builder
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .start();
        return new EffectCrashChild(child, mode, directory, System.nanoTime());
    }

    void awaitResponse() throws InterruptedException {
        try {
            while (process.isAlive()) {
                if (System.nanoTime() - started >= TimeUnit.SECONDS.toNanos(20)) {
                    throw failure("Timed out waiting for the post-response cut point");
                }
                if (Stage.RESPONSE_CONFIRMED.reached(directory)) {
                    return;
                }
                process.waitFor(20, TimeUnit.MILLISECONDS);
            }
            throw failure("Crash child exited before SIGKILL");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        }
    }

    void kill() throws InterruptedException {
        if (!process.isAlive()) {
            throw failure("Crash child exited before SIGKILL");
        }
        process.destroyForcibly();
        try {
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                throw failure("Crash child did not exit after SIGKILL");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        }
    }

    @Override
    public void close() {
        boolean interrupted = Thread.interrupted();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        try {
            if (process.isAlive()) {
                process.destroyForcibly();
            }
            while (process.isAlive()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    throw failure("Crash child must physically exit before fixture cleanup");
                }
                try {
                    process.waitFor(remaining, TimeUnit.NANOSECONDS);
                } catch (InterruptedException interruption) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private AssertionError failure(String reason) {
        String stage = "STARTING_JVM";
        for (Stage candidate : Stage.values()) {
            if (candidate.reached(directory)) {
                stage = candidate.name();
            }
        }
        return new AssertionError(
                reason + ", mode=" + mode + ", stage=" + stage + ", elapsedMs="
                + TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) + ", exit="
                + (process.isAlive() ? "running" : process.exitValue()));
    }
}
