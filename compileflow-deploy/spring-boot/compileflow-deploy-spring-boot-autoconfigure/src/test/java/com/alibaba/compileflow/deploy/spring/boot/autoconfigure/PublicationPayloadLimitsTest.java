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
package com.alibaba.compileflow.deploy.spring.boot.autoconfigure;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.deploy.api.ProcessDeploymentService;
import com.alibaba.compileflow.deploy.api.command.PublishProcessVersionCommand;
import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.controlplane.VersionPublicationService;
import com.alibaba.compileflow.deploy.controlplane.validation.ProcessPublicationValidation;
import com.alibaba.compileflow.deploy.controlplane.validation.ProcessPublicationValidator;
import com.alibaba.compileflow.deploy.protocol.ProcessArtifactCodec;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionRecord;
import com.alibaba.compileflow.deploy.spi.store.DeployStore;
import com.alibaba.compileflow.deploy.testkit.InMemoryProcessVersionStore;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessEngine;
import com.alibaba.compileflow.engine.ProcessEngineFactory;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.engine.config.ProcessEngineConfig;
import com.alibaba.compileflow.engine.preflight.ProcessPreflightReport;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class PublicationPayloadLimitsTest {
    @Test
    void previewAndPublishIdentifyUnversionedAndMissingCallsWithTheDefaultSpringValidator() {
        DeployStore store = mock(DeployStore.class);
        when(store.routingDelivery()).thenReturn(DeployStore.RoutingDelivery.AUTHORITY_ONLY);
        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowDeployPropertiesAutoConfiguration.class,
                    CompileFlowDeployStoreAutoConfiguration.class, CompileFlowDeploymentMetricsAutoConfiguration.class,
                    CompileFlowDeployControlPlaneAutoConfiguration.class))
            .withPropertyValues("compileflow.deploy.enabled=true", "compileflow.deploy.topology=AUTHORITY")
            .withBean(DeployStore.class, () -> store)
            .withBean(ProcessEngine.class, () -> ProcessEngineFactory.create(ProcessEngineConfig.defaults()))
            .run(context -> {
                assertThat(context).hasNotFailed();
                var service = context.getBean(ProcessDeploymentService.class);
                var ref = ProcessRef.version("sales", "parent", "v1");
                var source = parentDefinition(1);
                var local = ProcessDefinition.inline(source.modelType(), source.code(),
                        source.content().replace("version=\"v1\"", "classpath=\"flows/child.bpm\""));
                var localRequest = new PublishProcessVersionCommand(ref, local, "alice", Map.of());
                var versionedRequest = new PublishProcessVersionCommand(ref, source, "alice", Map.of());
                var missing = ProcessRef.version("sales", "child", "v1");
                assertCallFailure(() -> service.previewPublication(localRequest), DeploymentErrorCode.INVALID_ARGUMENT,
                        null);
                assertCallFailure(() -> service.publish(localRequest), DeploymentErrorCode.INVALID_ARGUMENT, null);
                assertCallFailure(() -> service.previewPublication(versionedRequest),
                        DeploymentErrorCode.DEPENDENCY_NOT_FOUND, missing);
                assertCallFailure(() -> service.publish(versionedRequest), DeploymentErrorCode.DEPENDENCY_NOT_FOUND,
                        missing);
                verify(store, never()).save(any(ProcessVersionRecord.class));
            });
    }

    private static void assertCallFailure(Runnable operation, DeploymentErrorCode code, ProcessRef.Version target) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(DeploymentException.class, failure -> {
            assertThat(failure.getErrorCode()).isEqualTo(code);
            assertThat(failure.getCommitOutcome()).isEqualTo(DeploymentException.CommitOutcome.NOT_COMMITTED);
            assertThat(failure.getCallSiteId()).isEqualTo("call0");
            assertThat(failure.getDependency()).isEqualTo(target);
        });
    }

    @Test
    void sourceDerivedBindingsMustFitTheCompleteArtifactBeforePublication() {
        ProcessEngineConfig config = ProcessEngineConfig.defaults();
        InMemoryProcessVersionStore repository = new InMemoryProcessVersionStore();
        AtomicReference<ProcessPublicationValidation> validation = new AtomicReference<>();
        try (ProcessEngine engine = ProcessEngineFactory.create(config)) {
            ProcessPublicationValidator firstParty = new CompileFlowDeployControlPlaneAutoConfiguration.CorePublicationValidationConfiguration()
                .processPublicationValidator(engine);
            ProcessPublicationValidator observed =
                    (ref, definition) -> {
                ProcessPublicationValidation result = firstParty.validate(ref, definition);
                validation.set(result);
                return result;
            };
            VersionPublicationService publication =
                    new VersionPublicationService(repository, observed, config.getDefinitionConfig().getMaxBytes());
            publication.publish(ProcessRef.version("limits", "child", "v1"),
                    ProcessDefinition.inline(ProcessModelType.TBBPM, "child",
                            "<bpm code=\"child\"><start id=\"s\"><transition to=\"e\"/></start><end id=\"e\"/></bpm>"),
                    Map.of(), "test");

            for (int count : new int[] {19_998, 19_999, 20_000}) {
                ProcessRef.Version ref = ProcessRef.version("limits", "parent", "v" + count);
                ProcessDefinition.Inline definition = parentDefinition(count);
                assertThat(definition.content().getBytes(StandardCharsets.UTF_8).length)
                    .isLessThan(config.getDefinitionConfig().getMaxBytes());
                if (count == 19_998) {
                    ProcessVersionRecord published = publication.publish(ref, definition, Map.of(), "test");
                    assertThat(ProcessArtifactCodec.parse(ProcessArtifactCodec.artifactJson(published.toArtifact())))
                        .isEqualTo(published.toArtifact());
                    assertThat(repository.find(ref.namespace(), ref.code(), ref.version())).contains(published);
                } else {
                    assertThatThrownBy(() -> publication.publish(ref, definition, Map.of(), "test"))
                        .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                            .isEqualTo(DeploymentErrorCode.INVALID_ARGUMENT));
                    assertThat(repository.find(ref.namespace(), ref.code(), ref.version())).isEmpty();
                }
                assertThat(validation.get().report().getOverallStatus()).isEqualTo(
                        ProcessPreflightReport.OverallStatus.PASS);
                assertThat(validation.get().callBindings()).hasSize(count);
            }
        }
    }

    @Test
    void independentPublicationAppliesItsConfiguredUtf8LimitBeforeValidationOrStorage() {
        String source =
                """
                <bpm code="independent">
                  <!--é-->
                  <start id="s"><transition to="e"/></start><end id="e"/>
                </bpm>
                """;
        int limit = source.getBytes(StandardCharsets.UTF_8).length;
        DeployStore store = mock(DeployStore.class);
        when(store.routingDelivery()).thenReturn(DeployStore.RoutingDelivery.AUTHORITY_ONLY);
        when(store.currentTimeMillis()).thenReturn(1L);
        when(store.save(any(ProcessVersionRecord.class))).thenAnswer(invocation -> invocation.getArgument(0));
        AtomicInteger validationCount = new AtomicInteger();
        ProcessPublicationValidator validator =
                (ref, definition) -> {
            validationCount.incrementAndGet();
            ProcessPreflightReport report = ProcessPreflightReport
                .builder()
                .code(definition.code())
                .addItem(ProcessPreflightReport.ItemType.LINT, ProcessPreflightReport.ItemStatus.PASS, 0, "valid")
                .build();
            return new ProcessPublicationValidation(report, List.of());
        };

        new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(CompileFlowDeployPropertiesAutoConfiguration.class,
                    CompileFlowDeployStoreAutoConfiguration.class, CompileFlowDeploymentMetricsAutoConfiguration.class,
                    CompileFlowDeployControlPlaneAutoConfiguration.class))
            .withPropertyValues("compileflow.deploy.enabled=true", "compileflow.deploy.topology=AUTHORITY",
                    "compileflow.deploy.artifact.max-definition-bytes=" + limit)
            .withBean(DeployStore.class, () -> store)
            .withBean(ProcessPublicationValidator.class, () -> validator)
            .run(context -> {
                assertThat(context).hasNotFailed().hasSingleBean(VersionPublicationService.class);
                assertThat(context).doesNotHaveBean(ProcessEngine.class).doesNotHaveBean(ProcessEngineConfig.class);
                VersionPublicationService publication = context.getBean(VersionPublicationService.class);
                ProcessDefinition.Inline exact = ProcessDefinition.inline(ProcessModelType.TBBPM, "independent", source);
                ProcessVersionRecord published =
                        publication.publish(ProcessRef.version("limits", "independent", "v1"), exact, Map.of(), "test");
                assertThat(published.getProcessDefinition()).isEqualTo(exact);
                ProcessDefinition.Inline oversized =
                        ProcessDefinition.inline(ProcessModelType.TBBPM, "independent",
                                source.replace("<!--é-->", "<!--éé-->"));

                assertThatThrownBy(() -> publication.publish(ProcessRef.version("limits", "independent", "v2"),
                        oversized, Map.of(), "test"))
                    .isInstanceOfSatisfying(DeploymentException.class, failure -> assertThat(failure.getErrorCode())
                        .isEqualTo(DeploymentErrorCode.INVALID_ARGUMENT))
                    .hasMessageContaining("publication size limit of " + limit + " bytes");
                assertThat(validationCount).hasValue(1);
                verify(store).save(published);
                verify(store, never()).find("limits", "independent", "v2");
            });
    }

    private static ProcessDefinition.Inline parentDefinition(int count) {
        StringBuilder source = new StringBuilder("<bpm code=\"parent\">");
        source.append("<start id=\"start\"><transition to=\"call0\"/></start>");
        for (int index = 0; index < count; index++) {
            source
                .append("<bpmCall id=\"call")
                .append(index)
                .append("\" code=\"child\" version=\"v1\"><transition to=\"")
                .append(index + 1 < count ? "call" + (index + 1) : "end")
                .append("\"/></bpmCall>");
        }
        source.append("<end id=\"end\"/></bpm>");
        return ProcessDefinition.inline(ProcessModelType.TBBPM, "parent", source.toString());
    }
}
