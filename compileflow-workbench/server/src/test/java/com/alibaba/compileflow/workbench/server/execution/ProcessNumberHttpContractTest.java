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
package com.alibaba.compileflow.workbench.server.execution;

import static org.mockito.Mockito.mock;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.workbench.server.execution.published.PublishedProcessExecutionService;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.api.runtime.ProcessVersionRuntime;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.config.ProcessRuntimeMode;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogService;
import com.alibaba.compileflow.workbench.server.config.ServerJacksonConfiguration;
import com.alibaba.compileflow.workbench.server.process.ProcessController;
import com.alibaba.compileflow.workbench.server.process.ProcessDefinitionPreflightService;
import com.alibaba.compileflow.workbench.server.process.ProcessDraftService;
import com.alibaba.compileflow.workbench.server.security.ServerIdentity;
import com.alibaba.compileflow.workbench.server.web.ApiExceptionHandler;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

class ProcessNumberHttpContractTest {
    @ParameterizedTest
    @EnumSource(ProcessRuntimeMode.class)
    void httpNumbersReachDeclaredNumericProcessInputsWithoutLosingSignOrScale(ProcessRuntimeMode mode) throws Exception {
        try (var engine = ProcessEngineFactory.create(ProcessEngineConfig.builder().runtimeMode(mode).build())) {
            var version = ProcessRef.version("default", "signed.zero", "v1");
            engine
                .runtime()
                .load(version,
                        ProcessDefinition.inline(ProcessModelType.TBBPM, version.code(),
                                """
                <bpm code="signed.zero">
                  <var name="doubleValue" dataType="double" inOutType="param"/>
                  <var name="floatValue" dataType="float" inOutType="param"/>
                  <var name="intValue" dataType="int" inOutType="param"/>
                  <var name="longValue" dataType="long" inOutType="param"/>
                  <var name="decimalValue" dataType="java.math.BigDecimal" inOutType="param"/>
                  <var name="observed" dataType="java.lang.String" inOutType="return"/>
                  <start id="start"><transition to="inspect"/></start>
                  <scriptTask id="inspect"><action type="script" language="java">
                    <input target="doubleValue" source="doubleValue" dataType="double"/>
                    <input target="floatValue" source="floatValue" dataType="float"/>
                    <input target="intValue" source="intValue" dataType="int"/>
                    <input target="longValue" source="longValue" dataType="long"/>
                    <input target="decimalValue" source="decimalValue" dataType="java.math.BigDecimal"/>
                    <output target="observed" dataType="java.lang.String"/>
                    <code><![CDATA[return Long.toString(Double.doubleToRawLongBits(doubleValue))
                      + ":" + Float.floatToRawIntBits(floatValue) + ":" + intValue + ":" + longValue
                      + ":" + decimalValue.scale() + ":" + decimalValue.equals(new java.math.BigDecimal("0.0000"));]]></code>
                  </action><transition to="end"/></scriptTask>
                  <end id="end"/>
                </bpm>
                """));
            var service = new PublishedProcessExecutionService(engine,
                    new DefaultListableBeanFactory().getBeanProvider(ProcessVersionRuntime.class),
                    mock(ExecutionLogService.class));
            JsonMapper.Builder mapper = JsonMapper.builder();
            new ServerJacksonConfiguration().strictJsonMapperBuilderCustomizer().customize(mapper);
            var mvc = MockMvcBuilders
                .standaloneSetup(
                        new ProcessController(service, mock(ProcessDefinitionPreflightService.class),
                                mock(ProcessDraftService.class), mock(ProcessDeploymentService.class),
                                mock(ServerIdentity.class)))
                .setControllerAdvice(new ApiExceptionHandler())
                .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper.build()))
                .build();

            for (String zero : List.of("-0", "-0.0", "-0.0000", "-0e0", "-0.000E+9", "-0e-1000")) {
                BigDecimal expectedDecimal = new BigDecimal(zero);
                mvc
                    .perform(post("/api/processes/signed.zero/execute")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                            {"routing":{"version":"v1"},
                             "params":{"doubleValue":%s,"floatValue":%s,"decimalValue":%s,"intValue":-0,"longValue":-0}}
                            """
                            .formatted(zero, zero, zero)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andExpect(jsonPath("$.result.observed")
                        .value(
                                "-9223372036854775808:-2147483648:0:0:" + expectedDecimal.scale() + ":"
                                + expectedDecimal.equals(new BigDecimal("0.0000"))));
            }
        }
    }
}
