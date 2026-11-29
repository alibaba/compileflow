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

import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessDefinition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.ProcessDataMapper;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessExecutionOptions;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.ProcessResult;
import com.alibaba.compileflow.engine.ProcessTrigger;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.alibaba.compileflow.engine.config.ProcessObservabilityConfig;
import com.alibaba.compileflow.engine.spi.event.ProcessEvent;
import com.alibaba.compileflow.engine.test.support.helpers.ProcessEngineTestFactory;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

public class ProcessDataMapperIntegrationTest {
    @Test
    void inputMappingFailureDoesNotStartTheProcess() {
        List<ProcessEvent> events = new CopyOnWriteArrayList<>();
        ProcessDataMapper mapper = new ProcessDataMapper() {
            @Override
            public Map<String, Object> toVariables(Object value) {
                throw new IllegalArgumentException("secret input");
            }

            @Override
            public <T> T fromVariables(Map<String, ?> variables, Class<T> targetType) {
                throw new AssertionError("Output mapping must not run");
            }
        };
        ProcessEngineConfig config = ProcessEngineTestFactory
            .builder()
            .observability(ProcessObservabilityConfig.builder().eventsAsync(false).build())
            .build();
        ProcessDefinition ref = ProcessDefinition.classpath(ProcessModelType.TBBPM, "bpm.java-code.javaCodeSum",
                "bpm.java-code.javaCodeSum".replace(".", "/") + ".bpm");

        try (ProcessEngine engine = ProcessEngineTestFactory.create(config, ProcessEngineTestFactory.dataMapper(mapper),
                ProcessEngineTestFactory.eventListener(events::add))) {
            ProcessResult<String> result =
                    engine.execute(ref, new Object(), String.class, ProcessExecutionOptions.defaults());

            assertThat(result.isFailure()).isTrue();
            assertThat(result.getError().getCode()).isEqualTo(ErrorCode.CF_EXEC_010.getCode());
            assertThat(result.getError().getMessage()).doesNotContain("secret input");
            assertThat(result.getExecution().getProcessCode()).isEqualTo(ref.code());
            assertThat(result.getExecution().getProcessVersion()).isNull();
            assertThat(events).isEmpty();
        }
    }

    @Test
    void inputGetterErrorPropagatesBeforeTheProcessStarts() {
        List<ProcessEvent> events = new CopyOnWriteArrayList<>();
        AssertionError fatal = new AssertionError("fatal input getter");
        ProcessEngineConfig config = ProcessEngineTestFactory
            .builder()
            .observability(ProcessObservabilityConfig.builder().eventsAsync(false).build())
            .build();
        ProcessDefinition definition = ProcessDefinition.classpath(ProcessModelType.TBBPM, "bpm.java-code.javaCodeSum",
                "bpm/java-code/javaCodeSum.bpm");

        try (ProcessEngine engine =
                ProcessEngineTestFactory.create(config, ProcessEngineTestFactory.eventListener(events::add))) {
            assertThatThrownBy(() -> engine.execute(definition, new FatalInput(fatal), String.class,
                    ProcessExecutionOptions.defaults()))
                .isSameAs(fatal);
            assertThat(events).isEmpty();
        }
    }

    @Test
    void outputMappingFailureIsReportedAfterTheProcessCompletes() {
        List<ProcessEvent> events = new CopyOnWriteArrayList<>();
        ProcessDataMapper mapper = new ProcessDataMapper() {
            @Override
            public Map<String, Object> toVariables(Object value) {
                return Map.of("inputA", 15, "inputB", 25);
            }

            @Override
            public <T> T fromVariables(Map<String, ?> variables, Class<T> targetType) {
                throw new IllegalArgumentException("secret output");
            }
        };
        ProcessEngineConfig config = ProcessEngineTestFactory
            .builder()
            .observability(ProcessObservabilityConfig.builder().eventsAsync(false).build())
            .build();

        try (ProcessEngine engine = ProcessEngineTestFactory.create(config, ProcessEngineTestFactory.dataMapper(mapper),
                ProcessEngineTestFactory.eventListener(events::add))) {
            ProcessResult<String> result = engine.execute(ProcessDefinition.classpath(ProcessModelType.TBBPM,
                            "bpm.java-code.javaCodeSum", "bpm.java-code.javaCodeSum".replace(".", "/") + ".bpm"),
                    new Object(), String.class, ProcessExecutionOptions.defaults());

            assertThat(result.isFailure()).isTrue();
            assertThat(result.getError().getCode()).isEqualTo(ErrorCode.CF_EXEC_009.getCode());
            assertThat(result.getError().getMessage())
                .contains("side effects may already have occurred")
                .doesNotContain("secret output");
            assertThat(events)
                .extracting(ProcessEvent::getType)
                .contains(ProcessEvent.Type.EXECUTION_STARTED, ProcessEvent.Type.EXECUTION_COMPLETED)
                .doesNotContain(ProcessEvent.Type.EXECUTION_FAILED);
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void outputMapperCannotReturnASuccessWithTheWrongRuntimeType(ProcessRuntimeMode mode) {
        ProcessDataMapper mapper = new ProcessDataMapper() {
            @Override
            public Map<String, Object> toVariables(Object value) {
                return Map.of("inputA", 15, "inputB", 25);
            }

            @Override
            // Model a broken or unchecked third-party mapper.
            @SuppressWarnings("unchecked")
            public <T> T fromVariables(Map<String, ?> variables, Class<T> targetType) {
                return (T) Integer.valueOf(40);
            }
        };
        ProcessDefinition definition = ProcessDefinition.classpath(ProcessModelType.TBBPM, "bpm.java-code.javaCodeSum",
                "bpm/java-code/javaCodeSum.bpm");
        ProcessEngineConfig config = ProcessEngineTestFactory.builder().runtimeMode(mode).build();
        try (ProcessEngine engine = ProcessEngineTestFactory.create(config, ProcessEngineTestFactory.dataMapper(mapper))) {
            ProcessResult<String> wrong = engine.execute(definition, new Object(), String.class);
            assertThat(wrong.isFailure()).isTrue();
            assertThat(wrong.getError().getCode()).isEqualTo(ErrorCode.CF_EXEC_009.getCode());
            assertThat(wrong.getError().getMessage()).contains("side effects may already have occurred");
            assertThat(engine.execute(definition, new Object(), Integer.class).orElseThrow()).isEqualTo(40);
            assertThat(engine.execute(definition, new Object(), int.class).orElseThrow()).isEqualTo(40);
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void outputMappingFailurePreservesTheReachedTrigger(ProcessRuntimeMode mode) {
        List<ProcessEvent> events = new CopyOnWriteArrayList<>();
        ProcessDataMapper mapper = new ProcessDataMapper() {
            @Override
            public Map<String, Object> toVariables(Object value) {
                return Map.of();
            }

            @Override
            public <T> T fromVariables(Map<String, ?> variables, Class<T> targetType) {
                throw new IllegalArgumentException("unmappable output");
            }
        };
        ProcessEngineConfig config = ProcessEngineTestFactory
            .builder()
            .runtimeMode(mode)
            .observability(ProcessObservabilityConfig.builder().eventsAsync(false).build())
            .build();
        ProcessDefinition definition = ProcessDefinition.inline(ProcessModelType.TBBPM, "mapping.wait",
                """
                <bpm code="mapping.wait">
                  <start id="start"><transition to="approval"/></start>
                  <waitTask id="approval"><transition to="end"/></waitTask>
                  <end id="end"/>
                </bpm>
                """);
        try (ProcessEngine engine = ProcessEngineTestFactory.create(config, ProcessEngineTestFactory.dataMapper(mapper),
                ProcessEngineTestFactory.eventListener(events::add))) {
            ProcessResult<String> result = engine.execute(definition, new Object(), String.class);
            assertThat(result.isFailure()).isTrue();
            assertThat(result.getError().getCode()).isEqualTo(ErrorCode.CF_EXEC_009.getCode());
            assertThat(result.getError().getMessage()).contains("Invocation completed");
            assertThat(result.getExecution().getReachedTrigger()).contains(ProcessTrigger.at("approval"));
            assertThat(events)
                .extracting(ProcessEvent::getType)
                .contains(ProcessEvent.Type.EXECUTION_COMPLETED)
                .doesNotContain(ProcessEvent.Type.EXECUTION_FAILED);
        }
    }

    @Test
    void typedTriggerUsesTheDeclaredMapperOnBothSidesOfTheMapPipeline() {
        AtomicInteger inputMappings = new AtomicInteger();
        AtomicInteger outputMappings = new AtomicInteger();
        ProcessDataMapper mapper = new ProcessDataMapper() {
            @Override
            public Map<String, Object> toVariables(Object value) {
                inputMappings.incrementAndGet();
                return Map.of("taskData", "task-c");
            }

            @Override
            public <T> T fromVariables(Map<String, ?> variables, Class<T> targetType) {
                outputMappings.incrementAndGet();
                return targetType.cast("mapped-output");
            }
        };
        ProcessEngineConfig config = ProcessEngineTestFactory.config();
        ProcessRef.Version ref = ProcessRef.version("default", "bpm.trigger.waitTaskProcess", "v1");
        ProcessDefinition definition =
                ProcessDefinition.classpath(ProcessModelType.TBBPM, ref.code(), "bpm/trigger/waitTaskProcess.bpm");

        try (ProcessEngine engine = ProcessEngineTestFactory.create(config, ProcessEngineTestFactory.dataMapper(mapper))) {
            engine.runtime().load(ref, definition);

            ProcessResult<String> result = engine.trigger(ref, ProcessTrigger.at("waitTask1"), new Object(),
                    String.class, ProcessExecutionOptions.defaults());

            assertThat(result.isSuccess()).as(String.valueOf(result.getError())).isTrue();
            assertThat(result.getOutput()).isEqualTo("mapped-output");
            assertThat(inputMappings).hasValue(1);
            assertThat(outputMappings).hasValue(1);
            assertThat(result.getExecution().getInvocationId()).isNotBlank();
        }
    }

    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void typedInputPreservesMemberTypesThroughActionsAndReconstructsOutput(ProcessRuntimeMode mode) {
        Customer customer = new Customer("C-42");
        List<Customer> customers = List.of(customer);
        byte[] bytes = {1, 2};
        Customer[] array = {customer};
        Map<String, Customer> byId = Map.of("primary", customer);
        Request request = new Request(customer, customers, Status.CREATED, bytes, array, byId, null, "local-only");
        Map<String, Object> variables = new java.util.LinkedHashMap<>();
        variables.put("customer", customer);
        variables.put("customers", customers);
        variables.put("status", Status.CREATED);
        variables.put("bytes", bytes);
        variables.put("array", array);
        variables.put("byId", byId);
        variables.put("optional", null);
        ProcessDefinition definition = memberTypesDefinition();

        try (ProcessEngine engine =
                ProcessEngineTestFactory.create(ProcessEngineTestFactory.builder().runtimeMode(mode).build())) {
            Receipt canonical = (Receipt) engine.execute(definition, variables).orElseThrow().get("receipt");
            Receipt typed = engine.execute(definition, request, Response.class).orElseThrow().receipt();

            for (Receipt receipt : List.of(canonical, typed)) {
                assertThat(receipt.customer()).isEqualTo(customer);
                assertThat(receipt.customers()).containsExactly(customer);
                assertThat(receipt.status()).isEqualTo(Status.CREATED);
                assertThat(receipt.bytes()).containsExactly((byte) 1, (byte) 2);
                assertThat(receipt.array()).containsExactly(customer);
                assertThat(receipt.byId()).containsEntry("primary", customer);
                assertThat(receipt.optional()).isNull();
            }
        }
    }

    private static ProcessDefinition memberTypesDefinition() {
        String customer = Customer.class.getCanonicalName();
        String list = "java.util.List&lt;" + customer + "&gt;";
        String map = "java.util.Map&lt;java.lang.String, " + customer + "&gt;";
        String status = Status.class.getCanonicalName();
        String receipt = Receipt.class.getCanonicalName();
        return ProcessDefinition.inline(ProcessModelType.TBBPM, "mapper.memberTypes",
                """
                <bpm code="mapper.memberTypes">
                  <var name="customer" dataType="%1$s" inOutType="param"/>
                  <var name="customers" dataType="%2$s" inOutType="param"/>
                  <var name="status" dataType="%3$s" inOutType="param"/>
                  <var name="bytes" dataType="byte[]" inOutType="param"/>
                  <var name="array" dataType="%1$s[]" inOutType="param"/>
                  <var name="byId" dataType="%4$s" inOutType="param"/>
                  <var name="optional" dataType="java.lang.String" inOutType="param" defaultValue="fallback"/>
                  <var name="receipt" dataType="%5$s" inOutType="return"/>
                  <start id="start"><transition to="accept"/></start>
                  <autoTask id="accept">
                    <action type="class" class="%6$s" method="accept">
                      <input source="customer" target="customer" dataType="%1$s"/>
                      <input source="customers" target="customers" dataType="%2$s"/>
                      <input source="status" target="status" dataType="%3$s"/>
                      <input source="bytes" target="bytes" dataType="byte[]"/>
                      <input source="array" target="array" dataType="%1$s[]"/>
                      <input source="byId" target="byId" dataType="%4$s"/>
                      <input source="optional" target="optional" dataType="java.lang.String"/>
                      <output target="receipt" dataType="%5$s"/>
                    </action>
                    <transition to="end"/>
                  </autoTask>
                  <end id="end"/>
                </bpm>
                """
                    .formatted(customer, list, status, map, receipt, MemberActions.class.getName()));
    }

    public record Customer(String id) {}

    public enum Status {
        CREATED
    }

    public record Request(@JsonProperty("customer") Customer person, List<Customer> customers, Status status,
            byte[] bytes, Customer[] array, Map<String, Customer> byId,
            @JsonInclude(JsonInclude.Include.NON_NULL) String optional, @JsonIgnore String localNote) {}

    public record Receipt(Customer customer, List<Customer> customers, Status status, byte[] bytes, Customer[] array,
            Map<String, Customer> byId, String optional) {}

    public record Response(Receipt receipt) {}

    public static final class FatalInput {
        private final Error failure;

        private FatalInput(Error failure) {
            this.failure = failure;
        }

        public String getValue() {
            throw failure;
        }
    }

    public static final class MemberActions {
        public Receipt accept(Customer customer, List<Customer> customers, Status status, byte[] bytes, Customer[] array,
                Map<String, Customer> byId, String optional) {
            // Access typed members in the Action; generic outer-container checks alone are insufficient.
            if (!customer.id().equals(customers.get(0).id()) || !customer.id().equals(array[0].id())
                    || !customer.id().equals(byId.get("primary").id()) || status != Status.CREATED || bytes.length != 2) {
                throw new IllegalArgumentException("Unexpected typed input");
            }
            return new Receipt(customer, customers, status, bytes, array, byId, optional);
        }
    }
}
