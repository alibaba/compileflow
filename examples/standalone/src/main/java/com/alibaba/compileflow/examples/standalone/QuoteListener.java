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
import java.util.concurrent.atomic.AtomicInteger;

/** A no-argument application extension discovered from its standard service declaration. */
@ExtensionRealization
public final class QuoteListener implements ProcessEventListener {
    private static final AtomicInteger OBSERVED = new AtomicInteger();

    @Override
    public boolean support(ProcessEvent event) {
        return event instanceof ProcessEvent.ExecutionStarted started
                && started.processCode().startsWith("standalone.quote.");
    }

    @Override
    public void onEvent(ProcessEvent event) {
        OBSERVED.incrementAndGet();
    }

    static int observed() {
        return OBSERVED.get();
    }
}
