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
import static org.mockito.Mockito.mock;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineConfig;
import com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactory;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.engine.core.semantic.ProcessSemanticCompiler;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightOptions;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.slf4j.LoggerFactory;

class FlowProtocolAdvisoryIntegrationTest {
    private static final String CODE = "protocol.advisory";
    private static final String WAIT_WARNING = "WAIT_TIMEOUT_PRESERVES_OUTPUT";
    private static final String RETRY_WARNING = "ACTION_BROAD_RETRY";

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void ordinaryPreflightReportsBroadRetryWithoutRejectingTheDefinition(ProcessRuntimeMode mode) {
        try (var engine = ProcessEngineFactory.create(ProcessEngineConfig.builder().runtimeMode(mode).build());
                var logs = new AdvisoryLogs()) {
            for (ProcessModelType format : ProcessModelType.values()) {
                for (String policy :
                        List.of("maxAttempts=\"3\"", "maxAttempts=\"3\" retryOn=\"always\"",
                                "maxAttempts=\"3\" retryOn=\"transient\"", "maxAttempts=\"1\"",
                                "maxAttempts=\"3\" retryOn=\"never\"")) {
                    logs.clear();
                    var definition = ProcessDefinition.inline(format, CODE, action(format, policy));
                    assertThat(engine
                        .tooling()
                        .preflight(definition, ProcessPreflightOptions.strict())
                        .getOverallStatus())
                        .isEqualTo(ProcessPreflightReport.OverallStatus.PASS);
                    boolean broad =
                            policy.equals("maxAttempts=\"3\"") || policy.equals("maxAttempts=\"3\" retryOn=\"always\"");
                    logs.assertWarning(RETRY_WARNING, "lookup", broad);
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void durablePreparationReportsTimedWaitWithoutOutcomeOnlyWhenItHasBusinessOutputs(ProcessRuntimeMode mode) {
        try (var engine = DurableProcessEngineFactory.create(DurableProcessEngineConfig
            .builder(mock(DurableStore.class))
            .runtimeMode(mode)
            .build());
                var logs = new AdvisoryLogs()) {
            for (ProcessModelType format : ProcessModelType.values()) {
                for (boolean deadline : List.of(false, true)) {
                    for (boolean outcome : List.of(false, true)) {
                        for (boolean output : List.of(false, true)) {
                            logs.clear();
                            var definition =
                                    ProcessDefinition.inline(format, CODE, waitFlow(format, deadline, outcome, output));
                            assertThat(engine.tooling().prepare(definition).definitionCount()).isEqualTo(1);
                            logs.assertWarning(WAIT_WARNING, "approval", deadline && !outcome && output);
                        }
                    }
                }
            }
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void warnsOnlyWhenTwoConcurrentBranchesCanReenterTheSameTask(ProcessRuntimeMode mode) {
        String template =
                """
                <bpm code="protocol.advisory">
                  <start id="start"><transition to="fork"/></start>
                  <inclusive id="fork">
                    <transition to="task" condition="true"/>
                    <transition to="end" condition="true"/>
                    <transition %s/>
                  </inclusive>
                  <autoTask id="task">
                    <action type="class" class="java.lang.StringBuilder" method="capacity"/>
                    <transition to="end"/>
                  </autoTask>
                  <end id="end"/>
                </bpm>
                """;
        try (var engine = ProcessEngineFactory.create(ProcessEngineConfig.builder().runtimeMode(mode).build());
                var logs = new AdvisoryLogs()) {
            String concurrent = "to=\"task\" condition=\"true\"";
            for (String edge : List.of(concurrent, "to=\"task\"", "to=\"end\" condition=\"true\"")) {
                logs.clear();
                var definition = ProcessDefinition.inline(ProcessModelType.TBBPM, CODE, template.formatted(edge));
                var report = engine.tooling().preflight(definition, ProcessPreflightOptions.strict());
                assertThat(report.getOverallStatus()).as(edge).isEqualTo(ProcessPreflightReport.OverallStatus.PASS);
                logs.assertWarning("CONCURRENT_BRANCH_REENTRY", "fork", edge.equals(concurrent));
            }
        }
    }

    private static String action(ProcessModelType format, String policy) {
        if (format == ProcessModelType.TBBPM) {
            return """
                    <bpm code="protocol.advisory">
                      <start id="start"><transition to="lookup"/></start>
                      <autoTask id="lookup">
                        <action type="class" class="java.lang.StringBuilder" method="capacity">
                          <invocationPolicy %s/>
                        </action>
                        <transition to="end"/>
                      </autoTask>
                      <end id="end"/>
                    </bpm>
                    """
                .formatted(policy);
        }
        return """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                             xmlns:cf="http://www.compileflow.org" targetNamespace="urn:compileflow:test">
                  <process id="protocol.advisory" isExecutable="true">
                    <startEvent id="start"/>
                    <serviceTask id="lookup">
                      <extensionElements>
                        <cf:action type="class" class="java.lang.StringBuilder" method="capacity">
                          <cf:invocationPolicy %s/>
                        </cf:action>
                      </extensionElements>
                    </serviceTask>
                    <endEvent id="end"/>
                    <sequenceFlow id="a" sourceRef="start" targetRef="lookup"/>
                    <sequenceFlow id="b" sourceRef="lookup" targetRef="end"/>
                  </process>
                </definitions>
                """
            .formatted(policy);
    }

    private static String waitFlow(ProcessModelType format, boolean deadline, boolean outcome, boolean output) {
        String variables =
                """
                <var name="reply" dataType="String" inOutType="inner" defaultValue="private-literal"/>
                <var name="outcome" dataType="com.alibaba.compileflow.durable.api.wait.WaitOutcome" inOutType="inner"/>
                """;
        String attrs = (deadline ? " timeout=\"PT1S\"" : "") + (outcome ? " outcomeVariable=\"outcome\"" : "");
        String mapping = output ? "<output source=\"reply\" target=\"reply\"/>" : "";
        if (format == ProcessModelType.TBBPM) {
            return """
                    <bpm code="protocol.advisory">
                      %s
                      <start id="start"><transition to="approval"/></start>
                      <waitTask id="approval" event="approval.response"%s>
                        %s
                        <transition to="end"/>
                      </waitTask>
                      <end id="end"/>
                    </bpm>
                    """
                .formatted(variables, attrs, mapping);
        }
        return """
                <definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
                             xmlns:cf="http://www.compileflow.org" targetNamespace="urn:compileflow:test">
                  <message id="approvalMessage" name="approval.response"/>
                  <process id="protocol.advisory" isExecutable="true">
                    <extensionElements>%s</extensionElements>
                    <startEvent id="start"/>
                    <receiveTask id="approval" messageRef="approvalMessage"%s>%s</receiveTask>
                    <endEvent id="end"/>
                    <sequenceFlow id="a" sourceRef="start" targetRef="approval"/>
                    <sequenceFlow id="b" sourceRef="approval" targetRef="end"/>
                  </process>
                </definitions>
                """
            .formatted(variables.replace("<var ", "<cf:var "),
                    attrs.replace(" timeout=", " cf:timeout=").replace(" outcomeVariable=", " cf:outcomeVariable="),
                    output ? "<extensionElements>" + mapping.replace("<output ", "<cf:output ") + "</extensionElements>" :
                    "");
    }

    private static final class AdvisoryLogs implements AutoCloseable {
        private final Logger logger = (Logger) LoggerFactory.getLogger(ProcessSemanticCompiler.class);
        private final Level previous = logger.getLevel();
        private final ListAppender<ILoggingEvent> appender = new ListAppender<>();

        private AdvisoryLogs() {
            appender.start();
            logger.addAppender(appender);
            logger.setLevel(Level.WARN);
        }

        private void clear() {
            appender.list.clear();
        }

        private void assertWarning(String code, String node, boolean expected) {
            var messages = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
            assertThat(messages).allMatch(message -> !message.contains("private-literal"));
            if (expected) {
                assertThat(messages)
                    .anyMatch(message -> message.contains(code) && message.contains("process=" + CODE)
                            && message.contains("node=" + node));
            } else {
                assertThat(messages).noneMatch(message -> message.contains(code));
            }
            assertThat(appender.list).allSatisfy(event -> assertThat(event.getThrowableProxy()).isNull());
        }

        @Override
        public void close() {
            logger.detachAppender(appender);
            logger.setLevel(previous);
            appender.stop();
        }
    }
}
