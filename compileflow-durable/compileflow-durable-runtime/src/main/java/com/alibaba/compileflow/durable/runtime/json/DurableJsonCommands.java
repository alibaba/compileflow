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
package com.alibaba.compileflow.durable.runtime.json;

import com.alibaba.compileflow.durable.api.command.ResolveEffectCommand;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngine;
import com.alibaba.compileflow.durable.runtime.service.DefaultDurableOperatorService;
import com.alibaba.compileflow.engine.AliasRoutingOptions;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessRef;
import java.util.Objects;

/**
 * Fixed, same-version framework integration for JSON command envelopes.
 *
 * <p>The host validates the request envelope, authorization and its configured body limit before
 * calling this facade. Method arguments are the authoritative command metadata; request bytes are
 * used only for the original {@code params} or {@code result} value. Routing is never read a second
 * time from the JSON. Network streams, application callbacks and reusable admission tickets are
 * deliberately absent from this boundary.
 *
 * <p>Obtain this facade from {@code DurableProcessEngineFactory.createJsonCommands}. It is a
 * first-party integration surface, not an application codec or Store extension point.
 *
 * @author yusu
 */
public final class DurableJsonCommands {
    private static final int MAX_REQUEST_BYTES = 100 * 1024 * 1024;
    private final DefaultDurableProcessEngine engine;
    private final DefaultDurableOperatorService operator;

    /**
     * Internal factory composition; always uses the engine-owned operator authority.
     */
    public DurableJsonCommands(DefaultDurableProcessEngine engine) {
        this.engine = Objects.requireNonNull(engine, "engine");
        this.operator = (DefaultDurableOperatorService) engine.operator();
    }

    /**
     * Starts an inline/local definition using its declared inputs from {@code params}.
     */
    public ProcessRun start(ProcessRunId runId, ProcessDefinition definition, byte[] requestJson) {
        return engine.startJson(runId, definition, snapshot(requestJson));
    }

    /**
     * Starts an exact Version using its declared inputs from {@code params}.
     */
    public ProcessRun start(ProcessRunId runId, ProcessRef.Version version, byte[] requestJson) {
        return engine.startJson(runId, version, snapshot(requestJson));
    }

    /**
     * Selects an Alias once, then binds {@code params} against that same selection.
     */
    public ProcessRun start(ProcessRunId runId, ProcessRef.Alias alias, AliasRoutingOptions routing, byte[] requestJson) {
        return engine.startJson(runId, alias, routing, snapshot(requestJson));
    }

    /**
     * Resolves an occurrence using its own output contract and the original {@code result}.
     */
    public ProcessRun resolveEffect(ResolveEffectCommand metadata, byte[] requestJson) {
        return operator.resolveEffectJson(metadata, snapshot(requestJson));
    }

    private static byte[] snapshot(byte[] requestJson) {
        Objects.requireNonNull(requestJson, "requestJson");
        if (requestJson.length == 0 || requestJson.length > MAX_REQUEST_BYTES) {
            throw new IllegalArgumentException("JSON command envelope exceeds the request size boundary");
        }
        return requestJson.clone();
    }
}
