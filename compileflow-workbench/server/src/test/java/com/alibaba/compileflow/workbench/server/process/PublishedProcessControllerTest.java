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
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.api.version.PublishedProcessCursor;
import com.alibaba.compileflow.deploy.api.version.PublishedProcessPage;
import com.alibaba.compileflow.deploy.api.version.PublishedProcessQuery;
import com.alibaba.compileflow.workbench.server.api.ApiProblemException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class PublishedProcessControllerTest {
    @Test
    void readsPublishedDirectoryWithoutAnyDraftDependency() {
        var deployments = mock(ProcessDeploymentService.class);
        when(deployments.listPublishedProcesses(any()))
            .thenReturn(
                    new PublishedProcessPage(List.of("external.flow", "external.other"),
                            new PublishedProcessCursor("next-page")));
        var controller = new PublishedProcessController(deployments);
        var response = controller.listPublishedProcesses("external.", "previous-page", 2);
        assertThat(response.codes()).containsExactly("external.flow", "external.other");
        assertThat(response.hasMore()).isTrue();
        assertThat(response.nextCursor()).isEqualTo("next-page");
        var query = ArgumentCaptor.forClass(PublishedProcessQuery.class);
        verify(deployments).listPublishedProcesses(query.capture());
        assertThat(query.getValue())
            .isEqualTo(
                    new PublishedProcessQuery("default", "external.", new PublishedProcessCursor("previous-page"), 2));
    }

    @Test
    void rejectsUnboundedDirectoryQueriesBeforeAccessingStorage() {
        var deployments = mock(ProcessDeploymentService.class);
        var controller = new PublishedProcessController(deployments);
        assertThatThrownBy(() -> controller.listPublishedProcesses(null, null, 101)).isInstanceOf(
                ApiProblemException.class);
        verifyNoInteractions(deployments);
    }
}
