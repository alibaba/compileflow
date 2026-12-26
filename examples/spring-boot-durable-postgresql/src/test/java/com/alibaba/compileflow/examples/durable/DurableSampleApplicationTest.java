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
package com.alibaba.compileflow.examples.durable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import com.alibaba.compileflow.durable.api.DurableProcessEngine.WorkerState;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunStatus;
import com.alibaba.compileflow.durable.api.run.ProcessRunResult;
import com.alibaba.compileflow.durable.api.run.ProcessRun;
import com.alibaba.compileflow.durable.api.wait.WaitToken;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.examples.durabletest.PublicationRecoveryTestConfiguration;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestContext;
import org.springframework.test.context.TestExecutionListeners;
import org.springframework.test.context.support.AbstractTestExecutionListener;
import org.springframework.test.context.support.DirtiesContextTestExecutionListener;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(classes = DurableSampleApplication.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
@TestExecutionListeners(
        listeners = DurableSampleApplicationTest.PostgresContainerShutdownListener.class,
        mergeMode = TestExecutionListeners.MergeMode.MERGE_WITH_DEFAULTS)
@EnabledIf("postgresAvailable")
class DurableSampleApplicationTest {
    private static final boolean EXTERNAL_POSTGRES_CONFIGURED = externalPostgresConfigured(System.getenv());
    private static final PostgreSQLContainer POSTGRES_CONTAINER = createPostgresContainer();
    private final DurableProcessEngine processEngine;
    private final DataSource dataSource;

    @Autowired
    DurableSampleApplicationTest(DurableProcessEngine processEngine, DataSource dataSource) {
        this.processEngine = processEngine;
        this.dataSource = dataSource;
    }

    @BeforeEach
    void resetExampleAdapters() {
        DurableSampleApplication.DemoChargeAction.reset();
        DurableSampleApplication.DemoWaitNotifications.reset();
        new ResourceDatabasePopulator(new ClassPathResource("example/publication.sql")).execute(dataSource);
    }

    @DynamicPropertySource
    static void databaseProperties(DynamicPropertyRegistry registry) {
        if (POSTGRES_CONTAINER != null) {
            POSTGRES_CONTAINER.start();
        }
        registry.add("spring.datasource.url", DurableSampleApplicationTest::postgresUrl);
        registry.add("spring.datasource.username", DurableSampleApplicationTest::postgresUsername);
        registry.add("spring.datasource.password", DurableSampleApplicationTest::postgresPassword);
    }

    public static final class PostgresContainerShutdownListener extends AbstractTestExecutionListener {
        @Override
        public int getOrder() {
            // After callbacks run in reverse: close the cached context before its database.
            return DirtiesContextTestExecutionListener.ORDER - 1;
        }

        @Override
        public void afterTestClass(TestContext testContext) {
            if (POSTGRES_CONTAINER != null && POSTGRES_CONTAINER.isRunning()) {
                POSTGRES_CONTAINER.stop();
            }
        }
    }

    static boolean postgresAvailable() {
        if (EXTERNAL_POSTGRES_CONFIGURED) {
            return true;
        }
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    static SpringApplicationBuilder application(Class<?>... sources) {
        return new SpringApplicationBuilder(sources)
            .initializers(context -> context
                .getEnvironment()
                .getPropertySources()
                .addFirst(
                        new MapPropertySource("exampleDatabase",
                                Map.of("spring.datasource.url", postgresUrl(), "spring.datasource.username",
                                        postgresUsername(), "spring.datasource.password", postgresPassword()))));
    }

    static String postgresUrl() {
        return POSTGRES_CONTAINER == null
                ? System.getenv("COMPILEFLOW_DURABLE_EXAMPLE_TEST_POSTGRES_URL")
                : POSTGRES_CONTAINER.getJdbcUrl();
    }

    static String postgresUsername() {
        return POSTGRES_CONTAINER == null
                ? System.getenv("COMPILEFLOW_DURABLE_EXAMPLE_TEST_POSTGRES_USERNAME")
                : POSTGRES_CONTAINER.getUsername();
    }

    static String postgresPassword() {
        return POSTGRES_CONTAINER == null
                ? System.getenv("COMPILEFLOW_DURABLE_EXAMPLE_TEST_POSTGRES_PASSWORD")
                : POSTGRES_CONTAINER.getPassword();
    }

    private static PostgreSQLContainer createPostgresContainer() {
        if (EXTERNAL_POSTGRES_CONFIGURED) {
            return null;
        }
        return new PostgreSQLContainer(DockerImageName
            .parse("postgres:18.7-alpine3.24@sha256:35e905948140421ac0f2eb620a4c387d3d9de12d20e6654f14917dbd2851e0df")
            .asCompatibleSubstituteFor("postgres"));
    }

    static boolean externalPostgresConfigured(Map<String, String> environment) {
        String urlKey = "COMPILEFLOW_DURABLE_EXAMPLE_TEST_POSTGRES_URL";
        String usernameKey = "COMPILEFLOW_DURABLE_EXAMPLE_TEST_POSTGRES_USERNAME";
        String passwordKey = "COMPILEFLOW_DURABLE_EXAMPLE_TEST_POSTGRES_PASSWORD";
        if (!environment.containsKey(urlKey) && !environment.containsKey(usernameKey)
                && !environment.containsKey(passwordKey)) {
            return false;
        }
        String url = environment.get(urlKey);
        if (!hasText(url) || !url.startsWith("jdbc:postgresql:")) {
            throw new IllegalArgumentException(urlKey + " must be a PostgreSQL JDBC URL");
        }
        if (!hasText(environment.get(usernameKey))) {
            throw new IllegalArgumentException(usernameKey + " must be provided");
        }
        if (environment.get(passwordKey) == null) {
            throw new IllegalArgumentException(passwordKey + " must be provided");
        }
        return true;
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    @Test
    void persistsTimerEffectWaitCompletionAndRunCompletion() throws InterruptedException {
        ProcessRun started =
                processEngine.start(ProcessRunId.random(), DurableSampleApplication.PROCESS,
                        Map.of("orderId", "order-42"));

        await()
            .atMost(Duration.ofSeconds(20))
            .untilAsserted(() -> assertThat(DurableSampleApplication.DemoChargeAction.chargedOrderIds())
                .contains("order-42"));

        String waitToken =
                DurableSampleApplication.DemoWaitNotifications.awaitWaitToken(started.runId(), Duration.ofSeconds(20));
        await()
            .atMost(Duration.ofSeconds(20))
            .untilAsserted(() -> assertThat(processEngine.getRun(started.runId()))
                .get()
                .extracting(ProcessRun::status)
                .isEqualTo(ProcessRunStatus.WAITING));

        processEngine.completeWait(started.runId(), new WaitToken(waitToken), Map.of("approved", true));

        await()
            .atMost(Duration.ofSeconds(20))
            .untilAsserted(() -> assertThat(processEngine.getRun(started.runId()))
                .get()
                .extracting(ProcessRun::status)
                .isEqualTo(ProcessRunStatus.SUCCEEDED));
    }

    @Test
    void recoversApprovalInANewDeploymentAndRetriesALostPublishReply() throws InterruptedException {
        String submittedText = "Update shipping notice " + UUID.randomUUID();
        ProcessRun started = processEngine.start(ProcessRunId.random(), DurableSampleApplication.PUBLICATION_PROCESS,
                Map.of("submittedText", submittedText));
        WaitToken token = new WaitToken(DurableSampleApplication.DemoWaitNotifications.awaitWaitToken(started.runId(),
                Duration.ofSeconds(20)));
        awaitWaiting(started.runId());
        processEngine.stopWorkers();
        try (ConfigurableApplicationContext recovered = application(DurableSampleApplication.class,
                PublicationRecoveryTestConfiguration.class)
            .run("--spring.main.web-application-type=none", "--compileflow.durable.database.migrate=false")) {
            DurableProcessEngine recoveredEngine = recovered.getBean(DurableProcessEngine.class);
            var service = recovered.getBean("publicationService",
                    PublicationRecoveryTestConfiguration.LostReplyPublicationService.class);
            PublicationRecoveryTestConfiguration.UnavailableDefinitions definitions =
                    recovered.getBean(PublicationRecoveryTestConfiguration.UnavailableDefinitions.class);
            assertThat(recovered.getBean(DurableVersionDefinitionSource.class)).isSameAs(definitions);
            assertThat(recoveredEngine).isNotSameAs(processEngine);
            assertThat(processEngine.workerState()).isIn(WorkerState.DISABLED, WorkerState.STOPPED);

            recoveredEngine.completeWait(started.runId(), token, Map.of("approved", true));
            recoveredEngine.completeWait(started.runId(), token, Map.of("approved", true));
            await()
                .atMost(Duration.ofSeconds(20))
                .untilAsserted(() -> {
                    assertThat(recoveredEngine.getRunResult(started.runId()))
                        .isInstanceOfSatisfying(ProcessRunResult.Succeeded.class, result -> {
                            assertThat(result.output()).containsEntry("draft", "Draft: " + submittedText);
                            assertThat(result.output()).containsEntry("approved", true);
                            assertThat((String) result.output().get("publicationId")).startsWith("publication-");
                        });
                });
            assertThat(recoveredEngine.completeWait(started.runId(), token, Map.of("approved", true)).status())
                .isEqualTo(ProcessRunStatus.SUCCEEDED);
            assertThat(service.draftAttempts()).isZero();
            assertThat(service.publishAttempts()).isGreaterThanOrEqualTo(2);
            assertThat(service.publishEffectIds()).hasSize(1);
            String effectId = service.publishEffectIds().iterator().next();
            assertThat(((ProcessRunResult.Succeeded) recoveredEngine.getRunResult(started.runId())).output())
                .containsEntry("publicationId", "publication-" + effectId);
            assertThat(publicationResultCount("draft", submittedText)).isEqualTo(1);
            assertThat(publicationResultCount("publish", "Draft: " + submittedText)).isEqualTo(1);
            assertThat(definitions.requests()).isZero();
        } finally {
            processEngine.startWorkers();
        }
    }

    @Test
    void rejectedDraftCompletesWithoutPublishing() throws InterruptedException {
        String submittedText = "Reject shipping notice " + UUID.randomUUID();
        ProcessRun started = processEngine.start(ProcessRunId.random(), DurableSampleApplication.PUBLICATION_PROCESS,
                Map.of("submittedText", submittedText));
        WaitToken token = new WaitToken(DurableSampleApplication.DemoWaitNotifications.awaitWaitToken(started.runId(),
                Duration.ofSeconds(20)));
        awaitWaiting(started.runId());
        processEngine.completeWait(started.runId(), token, Map.of("approved", false));

        await()
            .atMost(Duration.ofSeconds(20))
            .untilAsserted(() -> {
                assertThat(processEngine.getRunResult(started.runId()))
                    .isInstanceOfSatisfying(ProcessRunResult.Succeeded.class, result -> assertThat(result.output())
                        .containsExactlyInAnyOrderEntriesOf(Map.of("draft", "Draft: " + submittedText, "approved", false,
                                "publicationId", "not-published")));
            });
        assertThat(publicationResultCount("draft", submittedText)).isEqualTo(1);
        assertThat(publicationResultCount("publish", "Draft: " + submittedText)).isZero();
    }

    @Test
    void publicationIdempotencySurvivesAdapterRecreationAndRejectsChangedRequests() {
        String key = UUID.randomUUID().toString();
        String submittedText = "Replay " + UUID.randomUUID();
        String draft = new PublicationService(dataSource).draft(submittedText, key);
        PublicationService freshService = new PublicationService(dataSource);

        assertThat(freshService.draft(submittedText, key)).isEqualTo(draft);
        assertThatThrownBy(() -> freshService.draft(submittedText + " changed", key))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> freshService.publish(submittedText, key)).isInstanceOf(IllegalArgumentException.class);
        assertThat(publicationResultCount("draft", submittedText)).isEqualTo(1);
    }

    private void awaitWaiting(ProcessRunId runId) {
        await()
            .atMost(Duration.ofSeconds(20))
            .untilAsserted(() -> assertThat(processEngine.getRun(runId))
                .get()
                .extracting(ProcessRun::status)
                .isEqualTo(ProcessRunStatus.WAITING));
    }

    private int publicationResultCount(String operation, String payload) {
        return new JdbcTemplate(dataSource)
            .queryForObject("SELECT count(*) FROM cf_example_publication_result WHERE operation = ? AND request_"
                    + "payload = ?", Integer.class, operation, payload);
    }

    @Test
    void validatesExternallyMigratedSchemaWithoutDdl() {
        try (ConfigurableApplicationContext context = application(DurableSampleApplication.class)
            .run("--spring.main.web-application-type=none", "--compileflow.durable.database.migrate=false",
                    "--compileflow.durable.worker.enabled=false")) {
            assertThat(context.isActive()).isTrue();
            assertThat(context.getEnvironment().getProperty("compileflow.durable.database.migrate", Boolean.class)).isFalse();
            assertThat(context.getEnvironment().getProperty("compileflow.durable.worker.enabled", Boolean.class)).isFalse();
        }
    }
}
