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
package com.alibaba.compileflow.workbench.server.web;

import static org.assertj.core.api.Assertions.assertThat;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class ApiCacheControlFilterTest {
    @ParameterizedTest
    @ValueSource(strings = {"/api/processes/order", "/api/async-invocations/attempt", "/api/monitoring/logs",
            "/api/deployments/1", "/api/durable/runs/run",
            "/%61pi/processes/order", "/api;v=1/processes/order"})
    void everyApiSurfaceDisablesStorageBeforeSuccessOrAuthenticationFailure(String path) throws Exception {
        for (int status : new int[] {200, 401, 404, 503}) {
            var request = new MockHttpServletRequest("GET", "/workbench" + path);
            request.setContextPath("/workbench");
            var response = new MockHttpServletResponse();
            new ApiCacheControlFilter().doFilter(request, response, (ignoredRequest, ignoredResponse) -> {
                assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
                response.setStatus(status);
            });
            assertThat(response.getStatus()).isEqualTo(status);
            assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/assets/app.js", "/api-lookalike/processes"})
    void staticResourcesRetainTheirOwnCachePolicy(String path) throws Exception {
        var response = new MockHttpServletResponse();
        new ApiCacheControlFilter()
            .doFilter(new MockHttpServletRequest("GET", path), response, (request, result) -> response.setHeader("Cac"
                    + "he-Control", "public, max-age=3600"));
        assertThat(response.getHeader("Cache-Control")).isEqualTo("public, max-age=3600");
    }
}
