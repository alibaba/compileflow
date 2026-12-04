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
package com.alibaba.compileflow.engine.test.quality.boundary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.SoftAssertions.assertSoftly;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessError;
import com.alibaba.compileflow.engine.ProcessExecution;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.ProcessTrigger;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.spi.ProcessComponentResolver;
import com.alibaba.compileflow.engine.spi.event.ProcessEvent;
import com.alibaba.compileflow.engine.test.support.helpers.ProcessEngineTestFactory;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

public class ProcessFailureMessageBoundaryIntegrationTest {
    @ParameterizedTest
    @MethodSource("businessFailures")
    void businessTypedFailuresExposeOnlyControlledErrors(ProcessRuntimeMode mode, boolean trigger, boolean timedAction,
            String businessCode) throws Exception {
        BlockingQueue<ProcessEvent> failedEvents = new ArrayBlockingQueue<>(1);
        FailingComponent component = new FailingComponent(businessCode);
        ProcessComponentResolver resolver = new ProcessComponentResolver() {
            @Override
            public <T> T resolve(String name, Class<T> requiredType) {
                assertThat(name).isEqualTo("business");
                return requiredType.cast(component);
            }
        };
        ProcessEngineConfig config = ProcessEngineTestFactory.withFixtures(ProcessEngineConfig
                    .builder()
                    .runtimeMode(mode)
                    .classLoader(getClass().getClassLoader())
                    .build(), ProcessEngineTestFactory.eventListener(event -> {
                    if (event instanceof ProcessEvent.ExecutionFailed || event instanceof ProcessEvent.TriggerFailed) {
                        // The assertion consumes the first terminal failure event only.
                        if (!failedEvents.offer(event)) {
                            return;
                        }
                    }
                }));
        ProcessDefinition definition = failingFlow(trigger, timedAction);
        Thread caller = Thread.currentThread();

        try (ProcessEngine engine = ProcessEngineFactory.create(config, resolver)) {
            ProcessResult<Map<String, Object>> result = trigger
                    ? engine.trigger(definition, ProcessTrigger.on("wait", "continue"), Map.of())
                    : engine.execute(definition, Map.of());

            assertThat(component.calls).isEqualTo(1);
            if (timedAction) {
                assertThat(component.invokingThread).isNotSameAs(caller);
            } else {
                assertThat(component.invokingThread).isSameAs(caller);
            }
            assertThat(result.isFailure()).isTrue();
            ProcessEvent event = failedEvents.poll(10, TimeUnit.SECONDS);
            assertThat(event).isInstanceOf(
                    trigger ? ProcessEvent.TriggerFailed.class : ProcessEvent.ExecutionFailed.class);
            ProcessError eventError = event instanceof ProcessEvent.ExecutionFailed executionFailed
                    ? executionFailed.error()
                    : ((ProcessEvent.TriggerFailed) event).error();
            ErrorCode expectedCode =
                    businessCode.equals("BUSINESS_PRIVATE_TOKEN")
                    ? ErrorCode.CF_EXEC_001
                    : ErrorCode.fromCode(businessCode);
            assertSoftly(softly -> {
                softly.assertThat(result.getError().getCode()).isEqualTo(expectedCode.getCode());
                softly.assertThat(result.getError().getMessage()).isEqualTo(expectedCode.getMessage());
                softly.assertThat(eventError.getCode()).isEqualTo(expectedCode.getCode());
                softly.assertThat(eventError.getMessage()).isEqualTo(expectedCode.getMessage());
            });
        }
    }

    private static Stream<Arguments> businessFailures() {
        return Arrays
            .stream(ProcessRuntimeMode.values())
            .flatMap(mode -> Stream
                .of(false, true)
                .flatMap(trigger -> Stream
                    .of(false, true)
                    .flatMap(timed -> Stream
                        .of("CF_EXEC_008", "CF_EXEC_013", "BUSINESS_PRIVATE_TOKEN")
                        .map(code -> Arguments.of(mode, trigger, timed, code)))));
    }

    private static ProcessDefinition failingFlow(boolean trigger, boolean timedAction) {
        String wait = trigger ? "<waitTask id=\"wait\" event=\"continue\"><transition to=\"call\"/></waitTask>" : "";
        String policy = timedAction ? "<invocationPolicy attemptTimeout=\"PT10S\"/>" : "";
        return ProcessDefinition.inline(ProcessModelType.TBBPM, "boundary.typed.failure",
                """
            <bpm code="boundary.typed.failure">
              <start id="start"><transition to="%s"/></start>
              %s
              <autoTask id="call">
                <action type="bean" bean="business" class="%s" method="fail">%s</action>
                <transition to="end"/>
              </autoTask>
              <end id="end"/>
            </bpm>
            """
                    .formatted(trigger ? "wait" : "call", wait, FailingComponent.class.getName(), policy));
    }

    public static final class FailingComponent {
        private final String code;
        private volatile int calls;
        private volatile Thread invokingThread;

        public FailingComponent(String code) {
            this.code = code;
        }

        public void fail() {
            calls++;
            invokingThread = Thread.currentThread();
            ProcessExecution execution = ProcessExecution
                .builder()
                .traceId("business-trace")
                .invocationId("business-invocation")
                .namespace("business")
                .processCode("business.failure")
                .startedAt(Instant.EPOCH)
                .completedAt(Instant.EPOCH)
                .build();
            ProcessResult.failure(new ProcessError(code, "credential=must-not-escape"), execution).orElseThrow();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void longLegalProcessCodesStillReturnTheDepthFailure(ProcessRuntimeMode mode) {
        List<String> codes = IntStream.range(0, 33).mapToObj(index -> {
            String prefix = "flow" + index + "_";
            return prefix + "x".repeat(128 - prefix.length());
        }).toList();
        ProcessEngineConfig configuration = ProcessEngineConfig.builder().runtimeMode(mode).maxCallDepth(32).build();

        try (ProcessEngine engine = ProcessEngineFactory.create(configuration)) {
            for (int index = codes.size() - 1; index >= 0; index--) {
                String code = codes.get(index);
                String definition = index + 1 < codes.size() ? callFlow(code, codes.get(index + 1)) : emptyFlow(code);
                engine
                    .runtime()
                    .load(ProcessRef.version(code, "v1"),
                            ProcessDefinition.inline(ProcessModelType.TBBPM, code, definition));
            }
            // The adjacent legal chain proves every definition and exact child binding is usable.
            assertThat(engine.execute(ProcessRef.version(codes.get(1), "v1"), Map.of()).isSuccess()).isTrue();

            ProcessResult<Map<String, Object>> result = engine.execute(ProcessRef.version(codes.get(0), "v1"), Map.of());

            assertThat(result.isFailure()).isTrue();
            assertThat(result.getError().getCode()).isEqualTo(ErrorCode.CF_EXEC_013.getCode());
            assertThat(result.getError().getMessage()).contains(codes.get(0), codes.get(32), "[truncated]");
            assertThat(result.getError().getMessage().codePointCount(0, result.getError().getMessage().length()))
                .isLessThanOrEqualTo(4_096);
        }
    }

    private static String callFlow(String code, String child) {
        return """
            <bpm code="%s">
              <start id="start" g="0,0,32,32"><transition to="call"/></start>
              <bpmCall id="call" code="%s" version="v1" g="40,0,80,32"><transition to="end"/></bpmCall>
              <end id="end" g="140,0,32,32"/>
            </bpm>
            """
            .formatted(code, child);
    }

    private static String emptyFlow(String code) {
        return """
            <bpm code="%s">
              <start id="start" g="0,0,32,32"><transition to="end"/></start>
              <end id="end" g="140,0,32,32"/>
            </bpm>
            """
            .formatted(code);
    }
}
