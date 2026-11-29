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
package com.alibaba.compileflow.workbench.server.durable;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunPage;
import com.alibaba.compileflow.workbench.server.config.WorkbenchPreviewProperties;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;

class DurablePreviewReaperTest {
    @Test
    void expiryRequestsCancellationWithoutDeletingOrResolvingExternalWork() {
        var engine = mock(DurableProcessEngine.class);
        var old = mock(ProcessRun.class);
        var fresh = mock(ProcessRun.class);
        ProcessRunId id = ProcessRunId.random();
        Instant now = Instant.parse("2026-10-14T00:00:00Z");
        when(old.createdAt()).thenReturn(now.minusSeconds(3601));
        when(old.runId()).thenReturn(id);
        when(fresh.createdAt()).thenReturn(now.minusSeconds(2));
        when(engine.listRuns(any())).thenReturn(new ProcessRunPage(List.of(old, fresh), null));
        new DurablePreviewReaper(engine,
                new WorkbenchPreviewProperties(Duration.ofHours(1), Duration.ofSeconds(30), 100),
                Clock.fixed(now, ZoneOffset.UTC))
            .sweep();
        verify(engine).listRuns(any());
        verify(engine).cancel(id);
        verifyNoMoreInteractions(engine);
    }
}
