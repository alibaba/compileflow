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
package com.alibaba.compileflow.workbench.server.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.alibaba.compileflow.workbench.server.config.CompileFlowWorkbenchServerProperties;
import com.alibaba.compileflow.workbench.server.config.CompileFlowWorkbenchServerProperties.Authentication;
import com.alibaba.compileflow.workbench.server.config.CompileFlowWorkbenchServerProperties.AuthenticationMode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.actuate.autoconfigure.endpoint.EndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.endpoint.web.WebEndpointAutoConfiguration;
import org.springframework.boot.actuate.autoconfigure.endpoint.web.WebEndpointProperties;
import org.springframework.boot.actuate.autoconfigure.web.server.ManagementContextAutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.health.autoconfigure.actuate.endpoint.HealthEndpointAutoConfiguration;
import org.springframework.boot.health.autoconfigure.contributor.HealthContributorAutoConfiguration;
import org.springframework.boot.health.autoconfigure.registry.HealthContributorRegistryAutoConfiguration;
import org.springframework.boot.health.actuate.endpoint.HealthEndpointWebExtension;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.test.context.assertj.AssertableWebApplicationContext;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.actuate.endpoint.web.WebMvcEndpointHandlerMapping;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.ObjectMapper;

class ApiKeyHealthEndpointSecurityTest {
    private static final String API_KEY = "0123456789abcdef".repeat(4);
    private final WebApplicationContextRunner contextRunner = new WebApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(JacksonAutoConfiguration.class,
                DispatcherServletAutoConfiguration.class, WebMvcAutoConfiguration.class, EndpointAutoConfiguration.class,
                WebEndpointAutoConfiguration.class, HealthContributorAutoConfiguration.class,
                HealthContributorRegistryAutoConfiguration.class, HealthEndpointAutoConfiguration.class,
                ManagementContextAutoConfiguration.class))
        .withUserConfiguration(HealthConfiguration.class)
        .withPropertyValues("management.endpoints.web.exposure.include=health",
                "management.endpoint.health.show-details=never", "management.endpoint.health.show-components=never",
                "management.endpoint.health.group.liveness.include=up",
                "management.endpoint.health.group.readiness.include=up",
                "management.endpoint.health.group.internal.include=down");

    @ParameterizedTest
    @CsvSource({"liveness,internal", "readiness,internal", "liveness,missing", "readiness,missing"})
    void anonymousProbeKeepsItsPathSelectorWhenQueryParameterIsSupplied(String probe, String selector) {
        contextRunner.run(context -> {
            MockMvc mvc = mockMvc(context);

            mvc
                .perform(get("/actuator/health/" + probe).param("path", selector))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components").doesNotExist())
                .andExpect(jsonPath("$.details").doesNotExist());
        });
    }

    @Test
    void otherHealthGroupsRequireTheApiKeyThroughTheActualEndpointMapping() {
        contextRunner.run(context -> {
            MockMvc mvc = mockMvc(context);

            mvc.perform(get("/actuator/health/internal")).andExpect(status().isUnauthorized());
            mvc
                .perform(get("/actuator/health/internal").header("X-API-Key", API_KEY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("DOWN"))
                .andExpect(jsonPath("$.components").doesNotExist())
                .andExpect(jsonPath("$.details").doesNotExist());
        });
    }

    @Test
    void customManagementPathAndApplicationContextKeepTheSameSecurityBoundary() {
        contextRunner
            .withPropertyValues("management.endpoints.web.base-path=/manage",
                    "management.endpoints.web.path-mapping.health=healthcheck")
            .run(context -> {
                MockMvc mvc = mockMvc(context);

                mvc
                    .perform(get("/workbench/manage/healthcheck/liveness")
                        .contextPath("/workbench")
                        .param("path", "internal"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("UP"));
                mvc
                    .perform(get("/workbench/manage/healthcheck/internal").contextPath("/workbench"))
                    .andExpect(status().isUnauthorized());
                mvc
                    .perform(get("/workbench/manage/healthcheck/internal")
                        .contextPath("/workbench")
                        .header("X-API-Key", API_KEY))
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.status").value("DOWN"));
            });
    }

    private static MockMvc mockMvc(AssertableWebApplicationContext context) {
        assertThat(context)
            .hasNotFailed()
            .hasSingleBean(HealthEndpointWebExtension.class)
            .hasSingleBean(WebMvcEndpointHandlerMapping.class);
        CompileFlowWorkbenchServerProperties properties = mock(CompileFlowWorkbenchServerProperties.class);
        Authentication authentication = mock(Authentication.class);
        when(properties.getAuthentication()).thenReturn(authentication);
        when(authentication.getMode()).thenReturn(AuthenticationMode.API_KEY);
        when(authentication.getApiKey()).thenReturn(API_KEY);
        ApiKeyAuthFilter filter = new ApiKeyAuthFilter(properties, context.getBean(WebEndpointProperties.class),
                context.getBean(ObjectMapper.class));
        return MockMvcBuilders.webAppContextSetup(context).addFilters(filter).build();
    }

    @Configuration(proxyBeanMethods = false)
    static class HealthConfiguration {
        @Bean
        HealthIndicator up() {
            return () -> Health.up().build();
        }

        @Bean
        HealthIndicator down() {
            return () -> Health.down().withDetail("private", "test-only-health-detail").build();
        }
    }
}
