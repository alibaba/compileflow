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
package com.alibaba.compileflow.workbench.server.execution.async;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.workbench.server.execution.published.PublishedProcessExecutionService;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.runtime.ProcessVersionRuntime;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.core.DefaultProcessEngine;
import com.alibaba.compileflow.workbench.server.monitoring.ExecutionLogService;
import com.alibaba.compileflow.workbench.server.config.ServerJacksonConfiguration;
import com.alibaba.compileflow.workbench.server.deployment.DeploymentExceptionHandler;
import com.alibaba.compileflow.workbench.server.web.ApiExceptionHandler;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

class AsyncAdmissionHttpContractTest {
    @ParameterizedTest
    @EnumSource(value = DeploymentErrorCode.class, names = {"CONVERGENCE_FAILED", "STORAGE_ERROR"})
    void aliasAdmissionFailureKeepsDeploymentStatusBeforePersistence(DeploymentErrorCode errorCode) throws Exception {
        var engine = mock(DefaultProcessEngine.class);
        when(engine.admitAlias(any(), any())).thenAnswer(call -> {
            ProcessRef.Alias alias = call.getArgument(0);
            throw DeploymentException
                .builder(errorCode, "private storage URL")
                .namespace(alias.namespace())
                .code(alias.code())
                .alias(alias.alias())
                .build();
        });
        var execution = new PublishedProcessExecutionService(engine,
                new DefaultListableBeanFactory().getBeanProvider(ProcessVersionRuntime.class),
                mock(ExecutionLogService.class));
        var store = mock(AsyncInvocationStore.class);
        var worker = mock(AsyncInvocationWorker.class);
        var service = new AsyncInvocationService(mock(AsyncInvocationRepository.class), store, worker, execution);
        JsonMapper.Builder mapper = JsonMapper.builder();
        new ServerJacksonConfiguration().strictJsonMapperBuilderCustomizer().customize(mapper);
        mapper.addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class);
        var mvc = MockMvcBuilders
            .standaloneSetup(new AsyncInvocationController(service))
            .setControllerAdvice(new DeploymentExceptionHandler(), new ApiExceptionHandler())
            .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper.build()))
            .build();

        var response = mvc
            .perform(post("/api/processes/order.approve/async-invocations")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                            {"invocationId":"inv-admission","routing":{"alias":"production"}}
                            """))
            .andExpect(status().isServiceUnavailable())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value(errorCode.name()))
            .andExpect(jsonPath("$.processCode").value("order.approve"))
            .andReturn();
        assertThat(response.getResponse().getContentAsString()).doesNotContain("private storage URL");
        verify(engine).admitAlias(any(), any());
        verifyNoMoreInteractions(engine);
        verifyNoInteractions(store, worker);
    }
}
