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
import com.alibaba.compileflow.engine.ProcessTooling;
import com.alibaba.compileflow.engine.ProcessTrigger;
import com.alibaba.compileflow.engine.test.support.config.ProcessEngineTestConfiguration;
import com.alibaba.compileflow.engine.test.support.helpers.ProcessContextBuilder;
import com.alibaba.compileflow.engine.test.support.helpers.ProcessEngineTestFactory;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit.jupiter.SpringExtension;

@ExtendWith(SpringExtension.class)
@ContextConfiguration(classes = ProcessEngineTestConfiguration.class)
@DisplayName("Trigger Entry Integration Tests")
@Execution(ExecutionMode.SAME_THREAD)
class TriggerEntryIntegrationTest {
    protected ProcessEngine engine;
    private ProcessTooling toolingService;

    @BeforeEach
    void setUp() {
        engine = ProcessEngineTestFactory.create();
        toolingService = engine.tooling();
    }

    @AfterEach
    void tearDown() throws Exception {
        if (engine != null) {
            engine.close();
        }
    }

    @Nested
    @DisplayName("Basic Waiting Node Tests")
    class BasicWaitingNodeTests {
        @Test
        @DisplayName("should handle waitTask node with trigger when external task completes")
        void shouldHandleWaitTaskNodeWhenTriggered() {
            // Given: Process with a waitTask entry and task data
            String waitTaskProcessCode = "bpm.trigger.waitTaskProcess";
            Map<String, Object> taskContext =
                    ProcessContextBuilder.newContext().with("taskData", "test_task_data").build();
            // Verify code generation
            assertThat(toolingService.generateJavaCode(ProcessDefinition.classpath(ProcessModelType.TBBPM,
                    waitTaskProcessCode, "bpm/trigger/waitTaskProcess.bpm")))
                .as("Code generation should succeed")
                .contains("private int _cf$awaitWaitTask1()")
                .contains("this._cf$triggerPending")
                .contains("return _CF_PAUSED;");
            // The initial invocation stops at the external task boundary.
            ProcessResult<Map<String, Object>> initialResult = engine.execute(ProcessDefinition.classpath(ProcessModelType.TBBPM,
                            waitTaskProcessCode, waitTaskProcessCode.replace(".", "/") + ".bpm"), taskContext);
            assertThat(initialResult.isSuccess()).isTrue();
            assertThat(initialResult.getExecution().getReachedTrigger()).contains(ProcessTrigger.at("waitTask1"));
            // The application supplies its task result to a new invocation.
            taskContext.put("waitResult", "external_result");
            ProcessResult<Map<String, Object>> triggerResult = engine.trigger(ProcessDefinition.classpath(ProcessModelType.TBBPM,
                            waitTaskProcessCode, waitTaskProcessCode.replace(".", "/") + ".bpm"),
                    ProcessTrigger.at("waitTask1"), taskContext);
            // Then: Verify execution success and semantic output (waitResult)
            assertThat(triggerResult.isSuccess()).as("WaitTask flow should execute successfully").isTrue();
            assertThat(triggerResult.getExecution().getInvocationId())
                .isNotBlank()
                .isNotEqualTo(initialResult.getExecution().getInvocationId());
            assertThat(triggerResult.getOutput())
                .as("Result data should contain waitResult")
                .containsEntry("waitResult", "completed_external_result");
        }

        @Test
        @DisplayName("should generate actionless wait entries without empty branches")
        void shouldGenerateActionlessWaitEntriesWithoutEmptyBranches() {
            String source = toolingService.generateJavaCode(ProcessDefinition.classpath(ProcessModelType.TBBPM,
                    "bpm.trigger." + "nestedWaitSubProcess", "bpm/trigger/nestedWaitSubProcess.bpm"));

            assertThat(source)
                .contains("_cf$awaitAfterSubProcess1", "_cf$awaitAfterSubProcess2", "_cf$awaitMainWait")
                .contains("this._cf$triggerPending")
                .contains("return _CF_PAUSED;")
                .doesNotContain("while (current")
                .doesNotContain("if (_cf$triggering) {\n" + "                    } else {");
        }

        @Test
        @DisplayName("should handle multiple event-qualified Wait nodes in sequence when events are triggered")
        void shouldHandleMultipleNamedWaitsWhenEventsAreTriggered() {
            // Given: Process with multiple event-qualified Wait entries
            String multiWaitEventFlowCode = "bpm.trigger.multiWaitEventFlow";
            Map<String, Object> orderContext = new HashMap<>();
            orderContext.put("orderData", "order_123");
            // When: Trigger payment complete event
            Map<String, Object> paymentContext = new HashMap<>(orderContext);
            paymentContext.put("paymentResult", "payment_success");
            // trigger starts a new execution at the named entry with caller-supplied variables.
            ProcessResult<Map<String, Object>> paymentResult = engine.trigger(ProcessDefinition.classpath(ProcessModelType.TBBPM,
                            multiWaitEventFlowCode, multiWaitEventFlowCode.replace(".", "/") + ".bpm"),
                    ProcessTrigger.on("waitPayment", "paymentComplete"), paymentContext);
            // Then: Verify payment trigger succeeds and semantic output
            assertThat(paymentResult.isSuccess()).as("Payment trigger should succeed").isTrue();
            assertThat(paymentResult.getOutput())
                .as("Payment trigger should return a data map")
                .isNotNull()
                .containsEntry("paymentResult", "payment_success");
            assertThat(paymentResult.getExecution().getReachedTrigger())
                .contains(ProcessTrigger.on("waitDelivery", "deliveryComplete"));
            assertThat(paymentResult.getOutput().get("finalResult")).isNull();
            // NOTE: A fresh invocation may leave output variables from upstream steps unset.
            // When: Trigger delivery complete event
            Map<String, Object> deliveryContext = new HashMap<>(orderContext);
            deliveryContext.put("deliveryResult", "delivery_success");
            ProcessResult<Map<String, Object>> deliveryResult = engine.trigger(ProcessDefinition.classpath(ProcessModelType.TBBPM,
                            multiWaitEventFlowCode, multiWaitEventFlowCode.replace(".", "/") + ".bpm"),
                    ProcessTrigger.on("waitDelivery", "deliveryComplete"), deliveryContext);
            // Then: Verify delivery trigger succeeds and semantic outputs
            assertThat(deliveryResult.isSuccess()).as("Delivery trigger should succeed").isTrue();
            assertThat(deliveryResult.getOutput())
                .as("Delivery trigger should return a data map")
                .isNotNull()
                .containsEntry("deliveryResult", "delivery_success")
                .containsEntry("finalResult", "combined_null_delivery_success");
            assertThat(deliveryResult.getOutput().get("paymentResult")).isNull();
            assertThat(deliveryResult.getExecution().getReachedTrigger()).isEmpty();
            // A trigger result contains only values produced by this new invocation.
        }
    }

    @Nested
    @DisplayName("Nested Wait Subprocess Tests")
    class NestedWaitSubProcessTests {
        @Test
        @DisplayName("should reject a synchronous call to a child process containing a wait entry")
        void shouldRejectSynchronousCallToChildWithWaitEntry() {
            // Given: Nested subprocess with a wait entry and main data
            String nestedWaitSubProcessCode = "bpm.trigger.nestedWaitSubProcess";
            Map<String, Object> subprocessContext = new HashMap<>();
            subprocessContext.put("mainData", "main_process_data");
            // When: Trigger main event
            ProcessResult<Map<String, Object>> mainTriggerResult = engine.trigger(ProcessDefinition.classpath(ProcessModelType.TBBPM,
                            nestedWaitSubProcessCode, nestedWaitSubProcessCode.replace(".", "/") + ".bpm"),
                    ProcessTrigger.on("mainWait", "mainEvent"), subprocessContext);
            // A synchronous call must finish rather than return a child's partial output.
            assertThat(mainTriggerResult.isFailure()).isTrue();
            assertThat(mainTriggerResult.getError().getCode()).isEqualTo(ErrorCode.CF_EXEC_014.getCode());
        }
    }

    @Nested
    @DisplayName("BPMN Trigger Entry Tests")
    class BpmnTriggerEntryTests {
        @Test
        @DisplayName("should handle BPMN receive task flow when approval message is received")
        void shouldInvokeBpmnReceiveTaskEntry() {
            // Given: a BPMN receive task entry
            try (ProcessEngine engine = ProcessEngineTestFactory.create()) {
                String bpmnReceiveTaskCode = "bpmn20.trigger.receive_task";
                Map<String, Object> receiveTaskContext = new HashMap<>();
                receiveTaskContext.put("taskData", "user_task_data");
                // Verify code generation
                ProcessTooling tooling = engine.tooling();
                assertThat(tooling.generateJavaCode(ProcessDefinition.classpath(ProcessModelType.BPMN,
                        bpmnReceiveTaskCode, "bpmn20/trigger/receive_task.bpmn")))
                    .as("Code generation should succeed")
                    .isNotNull();
                // When: Trigger final approval
                Map<String, Object> approvalContext = new HashMap<>(receiveTaskContext);
                approvalContext.put("final_approval", "approved");
                ProcessResult<Map<String, Object>> modelIdTrigger = engine.trigger(ProcessDefinition.classpath(ProcessModelType.BPMN,
                                bpmnReceiveTaskCode, bpmnReceiveTaskCode.replace(".", "/") + ".bpmn"),
                        ProcessTrigger.on("receiveTask1", "approvalMessage"), approvalContext);
                assertThat(modelIdTrigger.isFailure()).as("BPMN message id is model identity, not the trigger event").isTrue();
                assertThat(modelIdTrigger.getError().getCode()).isEqualTo(ErrorCode.CF_EXEC_008.getCode());

                ProcessResult<Map<String, Object>> triggerResult = engine.trigger(ProcessDefinition.classpath(ProcessModelType.BPMN,
                                bpmnReceiveTaskCode, bpmnReceiveTaskCode.replace(".", "/") + ".bpmn"),
                        ProcessTrigger.on("receiveTask1", "approval.received"), approvalContext);
                // Then: Verify trigger succeeds
                assertThat(triggerResult.isSuccess()).as("BPMN receive task should succeed").isTrue();
                assertThat(triggerResult.getOutput()).as("Result data should not be null").isNotNull();
                assertThat(triggerResult.getOutput().get("approvalResult")).isNull();
                assertThat(triggerResult.getExecution().getReachedTrigger()).isEmpty();
            }
        }

        @Test
        @DisplayName("should reject BPMN parallel waits without token correlation")
        void shouldRejectBpmnParallelWaitsWithoutTokenCorrelation() {
            try (ProcessEngine bpmnEngine = ProcessEngineTestFactory.create()) {
                String parallelWaitFlowCode = "bpmn20.trigger.parallel_gateway";
                ProcessResult<Map<String, Object>> result = bpmnEngine.execute(ProcessDefinition.classpath(ProcessModelType.BPMN,
                                parallelWaitFlowCode, parallelWaitFlowCode.replace(".", "/") + ".bpmn"),
                        Map.of("processData", "parallel_process_data"));

                assertThat(result.isFailure()).isTrue();
                assertThat(result.getError().getCode()).isEqualTo(ErrorCode.CF_VALIDATION_005.getCode());
            }
        }
    }

    @Nested
    @DisplayName("Error Handling and Edge Cases")
    class ErrorHandlingTests {
        @Test
        @DisplayName("should handle an unknown trigger entry gracefully")
        void rejectsUnknownTriggerEntry() {
            // Given: A process with a trigger entry and an unknown node ID
            String waitTaskProcessCode = "bpm.trigger.waitTaskProcess";
            Map<String, Object> taskContext = new HashMap<>();
            taskContext.put("taskData", "test_data");
            // When: Try to trigger with the unknown node id
            ProcessResult<Map<String, Object>> triggerResult = engine.trigger(ProcessDefinition.classpath(ProcessModelType.TBBPM,
                            waitTaskProcessCode, waitTaskProcessCode.replace(".", "/") + ".bpm"),
                    ProcessTrigger.at("invalidTag"), taskContext);
            // Then: Verify failure and error information
            assertThat(triggerResult.isSuccess()).as("Trigger with an unknown trigger entry should fail").isFalse();
            assertThat(triggerResult.getError().getCode()).isEqualTo(ErrorCode.CF_EXEC_008.getCode());
            assertThat(triggerResult.getError().getMessage())
                .as("Error message should be present")
                .isNotNull()
                .as("Error message should not be empty")
                .hasSizeGreaterThan(0);
        }

        @Test
        @DisplayName("should reject a trigger on a BPMN process without a trigger entry")
        void rejectsTriggerOnBpmnProcessWithoutEntry() {
            // Given: Process without a trigger entry
            String processWithoutEntryCode = "bpmn20.features.simple_service";
            Map<String, Object> processContext = new HashMap<>();
            // When: Try to invoke a missing trigger entry
            ProcessResult<Map<String, Object>> triggerResult = engine.trigger(ProcessDefinition.classpath(ProcessModelType.BPMN,
                            processWithoutEntryCode, "bpmn20/features/simple_service.bpmn"),
                    ProcessTrigger.at("someTag"), processContext);
            // Then: Verify failure and error information
            assertThat(triggerResult.isSuccess()).as("A missing trigger entry must fail").isFalse();
            assertThat(triggerResult.getError().getCode()).isEqualTo(ErrorCode.CF_EXEC_008.getCode());
            assertThat(triggerResult.getError().getMessage())
                .as("Error message should be present")
                .isNotNull()
                .as("Error message should not be empty")
                .hasSizeGreaterThan(0);
        }

        @Test
        @DisplayName("should isolate concurrent trigger invocations for the same process")
        void shouldIsolateConcurrentTriggerInvocations() throws Exception {
            // Given: Process with a waitTask entry and concurrent execution setup
            String waitTaskProcessCode = "bpm.trigger.waitTaskProcess";
            int concurrentThreadCount = 5;
            List<Future<ProcessResult<Map<String, Object>>>> triggerFutures = new ArrayList<>();
            ExecutorService threadPoolExecutor = Executors.newFixedThreadPool(concurrentThreadCount);
            try {
                for (int i = 0; i < concurrentThreadCount; i++) {
                    final int threadIndex = i;
                    triggerFutures.add(threadPoolExecutor.submit(() -> {
                        Map<String, Object> context = Map.of("waitResult", "concurrent_test_" + threadIndex);
                        return engine.trigger(ProcessDefinition.classpath(ProcessModelType.TBBPM, waitTaskProcessCode,
                                        waitTaskProcessCode.replace(".", "/") + ".bpm"), ProcessTrigger.at("waitTask1"),
                                context);
                    }));
                }
                for (int i = 0; i < triggerFutures.size(); i++) {
                    ProcessResult<Map<String, Object>> result = triggerFutures.get(i).get(10, TimeUnit.SECONDS);
                    assertThat(result.isSuccess()).as("Concurrent trigger failed: %s", result.getError()).isTrue();
                    assertThat(result.getOutput()).containsEntry("waitResult", "completed_concurrent_test_" + i);
                }
            } finally {
                threadPoolExecutor.shutdownNow();
                assertThat(threadPoolExecutor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
            }
        }
    }

    @Nested
    @DisplayName("Repeated and multi-step trigger tests")
    class RepeatedTriggerTests {
        @Test
        @DisplayName("should preserve results across repeated sequential triggers")
        void shouldPreserveResultsAcrossRepeatedSequentialTriggers() {
            // Given: Process with a waitTask entry and iteration count
            String waitTaskProcessCode = "bpm.trigger.waitTaskProcess";
            int rapidTriggerIterations = 50;

            for (int i = 0; i < rapidTriggerIterations; i++) {
                Map<String, Object> rapidTriggerContext = new HashMap<>();
                rapidTriggerContext.put("waitResult", "rapid_test_" + i);

                ProcessResult<Map<String, Object>> rapidTriggerResult = engine.trigger(ProcessDefinition.classpath(ProcessModelType.TBBPM,
                                waitTaskProcessCode, waitTaskProcessCode.replace(".", "/") + ".bpm"),
                        ProcessTrigger.at("waitTask1"), rapidTriggerContext);

                assertThat(rapidTriggerResult.isSuccess()).as("Rapid trigger %d should succeed", i).isTrue();
                assertThat(rapidTriggerResult.getOutput()).containsEntry("waitResult", "completed_rapid_test_" + i);
            }
        }

        @Test
        @DisplayName("should execute independent trigger entries across multiple waiting nodes")
        void shouldInvokeMultipleTriggerEntriesIndependently() {
            // Given: Process with multiple event-qualified Wait entries
            String multiWaitEventFlowCode = "bpm.trigger.multiWaitEventFlow";
            Map<String, Object> orderContext = new HashMap<>();
            orderContext.put("orderData", "performance_test_order");
            // Payment trigger
            Map<String, Object> paymentTriggerContext = new HashMap<>(orderContext);
            paymentTriggerContext.put("paymentResult", "payment_success");

            ProcessResult<Map<String, Object>> paymentTriggerResult = engine.trigger(ProcessDefinition.classpath(ProcessModelType.TBBPM,
                            multiWaitEventFlowCode, multiWaitEventFlowCode.replace(".", "/") + ".bpm"),
                    ProcessTrigger.on("waitPayment", "paymentComplete"), paymentTriggerContext);

            assertThat(paymentTriggerResult.isSuccess()).as("Payment trigger should succeed").isTrue();
            assertThat(paymentTriggerResult.getOutput()).containsEntry("paymentResult", "payment_success");
            assertThat(paymentTriggerResult.getExecution().getReachedTrigger())
                .contains(ProcessTrigger.on("waitDelivery", "deliveryComplete"));
            // Delivery trigger
            Map<String, Object> deliveryTriggerContext = new HashMap<>(orderContext);
            deliveryTriggerContext.put("deliveryResult", "delivery_success");

            ProcessResult<Map<String, Object>> deliveryTriggerResult = engine.trigger(ProcessDefinition.classpath(ProcessModelType.TBBPM,
                            multiWaitEventFlowCode, multiWaitEventFlowCode.replace(".", "/") + ".bpm"),
                    ProcessTrigger.on("waitDelivery", "deliveryComplete"), deliveryTriggerContext);

            assertThat(deliveryTriggerResult.isSuccess()).as("Delivery trigger should succeed").isTrue();
            assertThat(deliveryTriggerResult.getOutput()).containsEntry("finalResult", "combined_null_delivery_success");
            assertThat(deliveryTriggerResult.getExecution().getReachedTrigger()).isEmpty();
        }
    }
}
