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
package com.alibaba.compileflow.examples.standalone;

import com.alibaba.compileflow.common.extension.ExtensionRealization;
import com.alibaba.compileflow.engine.spi.event.ProcessEvent;
import com.alibaba.compileflow.engine.spi.event.ProcessEventListener;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/** Framework-owned declared listener used to observe draining and extension shutdown. */
@ExtensionRealization
public final class ResourceProbe implements ProcessEventListener, AutoCloseable {
    final CountDownLatch eventEntered = new CountDownLatch(1);
    final CountDownLatch releaseEvent = new CountDownLatch(1);
    final AtomicInteger closeCalls = new AtomicInteger();
    private final AtomicBoolean firstEvent = new AtomicBoolean();

    @Override
    public void onEvent(ProcessEvent event) {
        if (closeCalls.get() != 0) {
            throw new IllegalStateException("The framework closed a listener before draining its events");
        }
        if (firstEvent.compareAndSet(false, true)) {
            eventEntered.countDown();
            await(releaseEvent, "framework listener release");
        }
    }

    @Override
    public void close() {
        closeCalls.incrementAndGet();
    }

    static void await(CountDownLatch latch, String name) {
        try {
            if (!latch.await(20, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for " + name);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted waiting for " + name, interrupted);
        }
    }
}
