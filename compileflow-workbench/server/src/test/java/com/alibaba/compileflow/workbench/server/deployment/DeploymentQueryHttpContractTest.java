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
package com.alibaba.compileflow.workbench.server.deployment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.deploy.controlplane.DefaultProcessDeploymentService;
import com.alibaba.compileflow.deploy.controlplane.RolloutService;
import com.alibaba.compileflow.deploy.controlplane.VersionPublicationService;
import com.alibaba.compileflow.deploy.controlplane.observability.DeploymentOperationMetrics;
import com.alibaba.compileflow.deploy.controlplane.projection.ArtifactProjectionCoordinator;
import com.alibaba.compileflow.deploy.spi.store.ProcessAliasStore;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionStore;
import com.alibaba.compileflow.deploy.spi.store.RolloutStore;
import com.alibaba.compileflow.deploy.spi.store.RolloutStoreQuery;
import com.alibaba.compileflow.workbench.server.config.ServerJacksonConfiguration;
import com.alibaba.compileflow.workbench.server.process.ProcessController;
import com.alibaba.compileflow.workbench.server.process.ProcessDefinitionPreflightService;
import com.alibaba.compileflow.workbench.server.process.ProcessDraftService;
import com.alibaba.compileflow.workbench.server.process.PublishedProcessController;
import com.alibaba.compileflow.workbench.server.security.ServerIdentity;
import com.alibaba.compileflow.workbench.server.web.ApiExceptionHandler;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.http.converter.json.ProblemDetailJacksonMixin;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

class DeploymentQueryHttpContractTest {
    private final ProcessVersionStore versions = mock(ProcessVersionStore.class);
    private final RolloutStore rollouts = mock(RolloutStore.class);

    @ParameterizedTest
    @ValueSource(strings = {"/api/deployments", "/api/published-processes", "/api/processes/order.flow/versions"})
    void malformedCursorIsAClientErrorBeforeStorageAccess(String path) throws Exception {
        mvc()
            .perform(get(path).param("cursor", "not-a-cursor"))
            .andExpect(status().isBadRequest())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("INVALID_ARGUMENT"))
            .andExpect(jsonPath("$.detail").value("Invalid deployment request"));
        verifyNoInteractions(versions, rollouts);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/api/deployments", "/api/published-processes", "/api/processes/order.flow/versions"})
    void internalProviderArgumentFailureIsAServerErrorWithoutItsMessage(String path) throws Exception {
        String privateDetail = "provider-internal-detail";
        IllegalArgumentException failure = new IllegalArgumentException(privateDetail);
        when(versions.list(anyString(), anyString(), any(), any(), anyInt())).thenThrow(failure);
        when(versions.listProcessCodes(anyString(), any(), any(), anyInt())).thenThrow(failure);
        when(rollouts.list(any(RolloutStoreQuery.class))).thenThrow(failure);

        var response = mvc()
            .perform(get(path))
            .andExpect(status().isInternalServerError())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
            .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
            .andExpect(jsonPath("$.detail").value("An unexpected server error occurred"))
            .andReturn()
            .getResponse();
        assertThat(response.getContentAsString(StandardCharsets.UTF_8)).doesNotContain(privateDetail);
    }

    @ParameterizedTest
    @MethodSource("invalidIdentityFilters")
    void malformedIdentityFilterIsAClientErrorBeforeStorageAccess(String field, String value) throws Exception {
        var request = get("/api/deployments").param(field, value);
        if ("alias".equals(field)) {
            request.param("processCode", "payment.approve");
        }
        mvc().perform(request).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(versions, rollouts);
    }

    private static Stream<Arguments> invalidIdentityFilters() {
        return Stream.of("processCode", "alias").flatMap(field -> {
            String identity = "processCode".equals(field) ? "payment.approve" : "production";
            return Stream
                .of("!" + identity, identity + "!", "invalid identity", "", " ", "\t", "\n", "\r\n", " " + identity,
                        identity + " ", identity + "\n")
                .map(value -> Arguments.of(field, value));
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"\n", "\r", "\r\n"})
    void aliasFilterPreservesAndRejectsTrailingLineTerminators(String ending) throws Exception {
        mvc()
            .perform(get("/api/deployments")
                .param("processCode", "payment.approve")
                .param("alias", "production" + ending))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(versions, rollouts);
    }

    @ParameterizedTest
    @CsvSource({"processCode,payment.approve", "keyword,payment", "status,in_progress"})
    void rejectsNullCharactersBeforeNormalizingDeploymentFilters(String field, String value) throws Exception {
        mvc()
            .perform(get("/api/deployments").param(field, value + "\u0000"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(versions, rollouts);
    }

    @Test
    void rejectsNullCharactersBeforeTreatingAnAliasFilterAsAbsent() throws Exception {
        mvc()
            .perform(get("/api/deployments").param("alias", "\u0000"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(versions, rollouts);
    }

    @Test
    void rejectsNullCharactersBeforeNormalizingDeploymentIds() throws Exception {
        mvc()
            .perform(get("/api/deployments/{id}", "rollout-1\u0000"))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        verifyNoInteractions(versions, rollouts);
    }

    private MockMvc mvc() {
        ArtifactProjectionCoordinator projection = mock(ArtifactProjectionCoordinator.class);
        DeploymentOperationMetrics metrics = mock(DeploymentOperationMetrics.class);
        RolloutService rolloutService = new RolloutService(rollouts, versions, projection, metrics);
        DefaultProcessDeploymentService controlPlane = new DefaultProcessDeploymentService(mock(
                        VersionPublicationService.class), projection, metrics, rolloutService, versions,
                mock(ProcessAliasStore.class), Optional.empty());
        ServerIdentity identity = mock(ServerIdentity.class);
        JsonMapper.Builder mapper = JsonMapper.builder();
        new ServerJacksonConfiguration().strictJsonMapperBuilderCustomizer().customize(mapper);
        mapper.addMixIn(ProblemDetail.class, ProblemDetailJacksonMixin.class);
        return MockMvcBuilders
            .standaloneSetup(new DeploymentController(new DeploymentService(controlPlane, identity), null),
                    new PublishedProcessController(controlPlane),
                    new ProcessController(null, mock(ProcessDefinitionPreflightService.class),
                            mock(ProcessDraftService.class), controlPlane, identity))
            .setControllerAdvice(new ApiExceptionHandler(), new DeploymentExceptionHandler())
            .setMessageConverters(new JacksonJsonHttpMessageConverter(mapper.build()))
            .build();
    }
}
