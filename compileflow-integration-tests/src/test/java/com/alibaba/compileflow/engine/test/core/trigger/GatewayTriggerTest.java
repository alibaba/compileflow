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
package com.alibaba.compileflow.engine.test.core.trigger;

import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessDefinition;
import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.ProcessTrigger;
import com.alibaba.compileflow.engine.test.support.config.ProcessEngineTestConfiguration;
import com.alibaba.compileflow.engine.test.support.helpers.ProcessContextBuilder;
import com.alibaba.compileflow.engine.test.support.helpers.ProcessEngineTestFactory;
import com.alibaba.compileflow.engine.test.support.helpers.TriggerAssertions;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;

@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = ProcessEngineTestConfiguration.class)
@DisplayName("Gateway Trigger Tests")
@Tag("integration")
@Tag("trigger")
@Execution(ExecutionMode.SAME_THREAD)
public class GatewayTriggerTest {
    protected ProcessEngine engine;

    static Stream<Arguments> exclusiveGatewayCases() {
        return Stream
            // caseName, amount, creditScore, triggerNodeId, triggerEvent, extraKey,
            .of(Arguments
                        // extraValue, expectedFinal
                        .of("high amount approval", 15000, 750, "waitHighAmountApproval", "highAmountApprovalComplete",
                                "approval_reason", "excellent_credit", "combined_approved_excellent_credit"),
                    Arguments.of("low amount approval", 5000, 650, "waitLowAmountApproval", "lowAmountApprovalComplete",
                            null, null, "combined_approved_loan_application"),
                    Arguments.of("high amount wins over low score", 20000, 500, "waitHighAmountApproval",
                            "highAmountApprovalComplete", "approval_reason", "amount_priority",
                            "combined_approved_amount_priority"),
                    Arguments.of("rejection", 9999, 500, "waitRejection", "rejectionComplete", "rejection_reason",
                            "poor_credit", "combined_poor_credit_loan_application"));
    }

    @BeforeEach
    void setUp() {
        engine = ProcessEngineTestFactory.create();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (engine != null) {
            engine.close();
        }
    }

    @Test
    @DisplayName("should omit an empty pause guard after a suspending gateway")
    void shouldOmitEmptyPauseGuardAfterSuspendingGateway() {
        String source = engine
            .tooling()
            .generateJavaCode(ProcessDefinition.classpath(ProcessModelType.TBBPM, "bpm.trigger.complexExclusiveGateway",
                    "bpm/trigger/complexExclusiveGateway.bpm"));

        assertThat(source)
            .contains("return _cf$runWaitHighAmountApproval();")
            .contains("return _cf$runWaitLowAmountApproval();")
            .contains("return _cf$runWaitRejection();")
            .doesNotContain("$N", "if (!_cf$paused) {\n" + "        }");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("exclusiveGatewayCases")
    @DisplayName("should handle exclusive gateway with multiple conditional triggers")
    void routesExclusiveGatewayTriggersByCondition(String caseName, int amount, int creditScore, String triggerNodeId,
            String triggerEvent, String extraKey, String extraValue, String expectedFinal) {
        String code = "bpm.trigger.complexExclusiveGateway";
        // Input: process context containing fields required for triggering branches.
        Map<String, Object> context = ProcessContextBuilder
            .newContext()
            .with("requestType", "loan_application")
            .with("amount", amount)
            .with("creditScore", creditScore)
            // default approval result is used by both approval paths
            .with("high_approval_result", "approved")
            .with("low_approval_result", "approved")
            .build();

        ProcessDefinition definition =
                ProcessDefinition.classpath(ProcessModelType.TBBPM, code, code.replace(".", "/") + ".bpm");
        ProcessTrigger expected = ProcessTrigger.on(triggerNodeId, triggerEvent);
        var fromStart = engine.execute(definition, context);
        assertThat(fromStart.isSuccess()).as(caseName).isTrue();
        assertThat(fromStart.getExecution().getReachedTrigger()).contains(expected);

        Map<String, Object> triggerContext = new HashMap<>(context);
        if (extraKey != null) {
            triggerContext.put(extraKey, extraValue);
        }

        ProcessResult<Map<String, Object>> result = engine.trigger(definition, expected, triggerContext);
        // Assert (unified interface): success + return var key exists + value determined
        TriggerAssertions.assertSuccessAndHasKey(result, "finalResult", caseName + " should succeed");
        assertThat(result.getOutput()).containsEntry("finalResult", expectedFinal);
    }

    @Test
    @DisplayName("should reject waiting nodes inside a parallel region")
    void shouldRejectWaitingNodesInsideParallelRegion() {
        assertUnsupportedConcurrentWait("bpm.trigger.complexParallelGateway",
                Map.of("orderId", "order_12345", "customerId", "customer_67890"));
    }

    @Test
    @DisplayName("should reject waiting nodes inside an inclusive region")
    void shouldRejectWaitingNodesInsideInclusiveRegion() {
        assertUnsupportedConcurrentWait("bpm.trigger.complexInclusiveGateway",
                Map.of("orderType", "premium", "customerTier", "gold", "hasSpecialRequests", true));
    }

    private void assertUnsupportedConcurrentWait(String code, Map<String, Object> context) {
        ProcessResult<Map<String, Object>> result = engine.execute(ProcessDefinition.classpath(ProcessModelType.TBBPM,
                        code, code.replace(".", "/") + ".bpm"), context);

        assertThat(result.isFailure()).isTrue();
        assertThat(result.getError().getCode()).isEqualTo(ErrorCode.CF_VALIDATION_005.getCode());
    }
}
