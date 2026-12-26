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
package com.alibaba.compileflow.workbench.server.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.durable.api.DurableProcessTooling;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.workbench.server.config.ServerJacksonConfiguration;
import com.alibaba.compileflow.workbench.server.config.WorkbenchExecutionProperties;
import com.alibaba.compileflow.workbench.server.durable.DurableRequestLimits;
import com.alibaba.compileflow.workbench.server.security.ServerIdentity;
import com.alibaba.compileflow.workbench.server.web.ApiExceptionHandler;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

class ProcessPreflightHttpContractTest {
    private static final DurableProcessTooling.Preparation PREPARED =
            new DurableProcessTooling.Preparation("order.approve", ProcessModelType.TBBPM, "a".repeat(64), 1);
    private DurableProcessTooling tooling;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        tooling = mock(DurableProcessTooling.class);
        var beans = new DefaultListableBeanFactory();
        var durableEngine = mock(DurableProcessEngine.class);
        when(durableEngine.tooling()).thenReturn(tooling);
        beans.registerSingleton("durableEngine", durableEngine);
        var properties = new WorkbenchExecutionProperties(WorkbenchExecutionProperties.Target.DURABLE,
                WorkbenchExecutionProperties.Environment.PRODUCTION, true, false, false, 1, 1, 1, 1);
        var preflight = new ProcessDefinitionPreflightService(mock(ProcessEngine.class),
                beans.getBeanProvider(DurableProcessEngine.class), properties, new DurableRequestLimits(properties));
        var controller = new ProcessController(null, preflight, mock(ProcessDraftService.class),
                mock(ProcessDeploymentService.class), mock(ServerIdentity.class));
        JsonMapper.Builder mapper = JsonMapper.builder();
        new ServerJacksonConfiguration().strictJsonMapperBuilderCustomizer().customize(mapper);
        mapper.addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class);
        mvc = MockMvcBuilders
            .standaloneSetup(controller)
            .setControllerAdvice(new ApiExceptionHandler())
            .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper.build()))
            .build();
    }

    @Test
    void concurrentPreflightReturns429WithoutStartingPreparationAndRecoversAfterCompletion() throws Exception {
        CountDownLatch preparing = new CountDownLatch(1);
        CountDownLatch finish = new CountDownLatch(1);
        when(tooling.prepare(any(ProcessDefinition.class))).thenAnswer(invocation -> {
            preparing.countDown();
            assertThat(finish.await(5, TimeUnit.SECONDS)).isTrue();
            return PREPARED;
        });
        var executor = Executors.newSingleThreadExecutor();
        try {
            var first = executor.submit(() -> preflight().andExpect(status().isOk()));
            assertThat(preparing.await(5, TimeUnit.SECONDS)).isTrue();

            preflight()
                .andExpect(status().isTooManyRequests())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.code").value("DURABLE_CAPACITY_EXHAUSTED"));
            verify(tooling).prepare(any(ProcessDefinition.class));

            finish.countDown();
            first.get(5, TimeUnit.SECONDS);
            preflight()
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overallStatus").value("PASS"))
                .andExpect(jsonPath("$.items[0].type").value("RUNTIME_CHECK"));
            verify(tooling, times(2)).prepare(any(ProcessDefinition.class));
        } finally {
            finish.countDown();
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void unexpectedPreparationFailureRemainsRedactedAndReleasesCapacity() throws Exception {
        when(tooling.prepare(any(ProcessDefinition.class)))
            .thenThrow(new IllegalStateException("private source literal"))
            .thenReturn(PREPARED);

        var failure = preflight()
            .andExpect(status().isInternalServerError())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
            .andExpect(jsonPath("$.detail").value("Internal preflight error"))
            .andReturn();
        assertThat(failure.getResponse().getContentAsString()).doesNotContain("private source literal");
        preflight().andExpect(status().isOk());
    }

    @Test
    void reportsDurableEligibilityAtTheExactRootNodeWithoutCompilerSource() throws Exception {
        when(tooling.prepare(any(ProcessDefinition.class)))
            .thenThrow(DurableProcessException
                .builder(DurableErrorCode.UNSUPPORTED_PROCESS, "private source literal")
                .context("processCode", "order.approve")
                .context("nodeId", "review")
                .context("problemCode", "DURABLE_WAIT_OUTPUT_TARGET_INVALID")
                .build());

        var result = preflight()
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.overallStatus").value("FAIL"))
            .andExpect(jsonPath("$.items[0].diagnostic.problemCode").value("DURABLE_WAIT_OUTPUT_TARGET_INVALID"))
            .andExpect(jsonPath("$.items[0].diagnostic.nodeId").value("review"))
            .andExpect(jsonPath("$.items[0].diagnostic.fieldPath").doesNotExist())
            .andReturn();
        assertThat(result.getResponse().getContentAsString()).doesNotContain("private source literal");
    }

    @Test
    void doesNotAttributeChildProcessFailureToAnIdenticallyNamedRootNode() throws Exception {
        when(tooling.prepare(any(ProcessDefinition.class)))
            .thenThrow(DurableProcessException
                .builder(DurableErrorCode.UNSUPPORTED_PROCESS, "private compiler cause")
                .context("processCode", "payment.child")
                .context("nodeId", "review")
                .context("problemCode", "DURABLE_ACTION_SIGNATURE_INVALID")
                .build());

        var result = preflight()
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.overallStatus").value("FAIL"))
            .andExpect(jsonPath("$.items[0].diagnostic.problemCode").value("DURABLE_ACTION_SIGNATURE_INVALID"))
            .andExpect(jsonPath("$.items[0].diagnostic.nodeId").doesNotExist())
            .andExpect(jsonPath("$.items[0].diagnostic.fieldPath").doesNotExist())
            .andReturn();
        assertThat(result.getResponse().getContentAsString())
            .contains("payment.child")
            .doesNotContain("private compiler cause");
    }

    @Test
    void fallsBackToTheRealDurableCategoryWhenDiagnosticContextIsInvalid() throws Exception {
        when(tooling.prepare(any(ProcessDefinition.class)))
            .thenThrow(DurableProcessException
                .builder(DurableErrorCode.UNSUPPORTED_PROCESS, "private compiler cause")
                .context("processCode", "order.approve")
                .context("nodeId", "unsafe\nsource")
                .context("problemCode", "unsafe\nsource")
                .context("causeCode", "unsafe\nsource")
                .build());

        var result = preflight()
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.overallStatus").value("FAIL"))
            .andExpect(jsonPath("$.items[0].diagnostic.problemCode").value("UNSUPPORTED_PROCESS"))
            .andExpect(jsonPath("$.items[0].diagnostic.nodeId").doesNotExist())
            .andReturn();
        assertThat(result.getResponse().getContentAsString()).doesNotContain("private compiler cause", "unsafe",
                "source");
    }

    private ResultActions preflight() throws Exception {
        return mvc.perform(post("/api/processes/preflight")
            .contentType(MediaType.APPLICATION_JSON)
            .content("""
                    {"code":"order.approve","modelType":"TBBPM","xml":"<bpm code='order.approve'/>"}
                    """));
    }
}
