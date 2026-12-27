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
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.error.DurableErrorCode;
import com.alibaba.compileflow.durable.api.error.DurableProcessException;
import com.alibaba.compileflow.durable.api.run.ActiveWorkSummary;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessRunResult;
import com.alibaba.compileflow.durable.api.wait.WaitToken;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.examples.durabletest.PublicationRecoveryTestConfiguration.UnavailableDefinitions;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIf;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/**
 * Kills a worker between application commit and Effect acknowledgement. Both deployments
 * use the same disposable PostgreSQL database and start with empty JVM state.
 */
@EnabledIf("externalPostgres")
class PublicationCrashRecoveryTest {
    @TempDir
    Path directory;

    static boolean externalPostgres() {
        return DurableSampleApplicationTest.externalPostgresConfigured(System.getenv());
    }

    @Test
    void recoversCommittedPublicationAfterWorkerProcessIsKilled() throws Exception {
        ProcessRunId runId = ProcessRunId.random();
        DataSource database = new DriverManagerDataSource(DurableSampleApplicationTest.postgresUrl(),
                DurableSampleApplicationTest.postgresUsername(), DurableSampleApplicationTest.postgresPassword());
        new ResourceDatabasePopulator(new ClassPathResource("example/publication.sql")).execute(database);
        JdbcTemplate observer = new JdbcTemplate(database);
        StoredResult draft;
        StoredResult publication;
        Process first = launch(runId, "admit");
        try {
            await()
                .atMost(Duration.ofSeconds(75))
                .until(() -> Files.exists(directory.resolve("committed")) || !first.isAlive());
            assertThat(first.isAlive()).as("Worker exited before the kill point. %s", diagnostic()).isTrue();
            // A separate connection must already see both writes while publish() is still blocked.
            draft = storedResult(observer, "draft", submittedText(runId));
            assertThat(draft.value()).isEqualTo("Draft: " + submittedText(runId));
            publication = storedResult(observer, "publish", draft.value());
            assertThat(publication.value()).isEqualTo("publication-" + publication.effectId());
            assertThat(first.isAlive()).isTrue();
        } finally {
            killAndJoin(first);
        }
        assertThat(first.exitValue()).isNotZero();

        Process replacement = launch(runId, "recover");
        try {
            assertThat(replacement.waitFor(75, TimeUnit.SECONDS)).as("Recovery JVM timed out").isTrue();
            assertThat(replacement.exitValue()).as("Recovery failed. %s", diagnostic()).isZero();
            assertThat(directory.resolve("recovered")).exists();
        } finally {
            killAndJoin(replacement);
        }
        assertThat(storedResult(observer, "draft", submittedText(runId))).isEqualTo(draft);
        assertThat(storedResult(observer, "publish", draft.value())).isEqualTo(publication);
    }

    private Process launch(ProcessRunId runId, String phase) throws IOException {
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        return new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx256m", "-cp",
                classpath, Worker.class.getName(), phase, runId.value(), directory.toString())
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start();
    }

    private static void killAndJoin(Process child) throws InterruptedException {
        if (child.isAlive()) {
            child.destroyForcibly();
            assertThat(child.waitFor(10, TimeUnit.SECONDS)).as("Worker JVM did not exit").isTrue();
        }
    }

    private String diagnostic() throws IOException {
        Path failure = directory.resolve("failure");
        return Files.exists(failure) ? Files.readString(failure) : "";
    }

    private static String submittedText(ProcessRunId runId) {
        return "Update delivery notice " + runId.value();
    }

    private record StoredResult(String effectId, String value, String writingTransaction) {}

    // Require exactly one row. PostgreSQL xmin also detects a retry rewriting that row with identical values.
    private static StoredResult storedResult(JdbcTemplate jdbc, String operation, String payload) {
        return jdbc.queryForObject("""
                SELECT effect_id, result_payload, xmin::text FROM cf_example_publication_result
                WHERE operation = ? AND request_payload = ?
                """,
                (row, number) -> new StoredResult(row.getString(1), row.getString(2), row.getString(3)), operation,
                payload);
    }

    /**
     * Uses the starter without scanning the admission application's version source in the replacement JVM.
     */
    @EnableAutoConfiguration
    public static class Worker {
        public static void main(String[] args) throws Throwable {
            boolean recovery = "recover".equals(args[0]);
            ProcessRunId runId = new ProcessRunId(args[1]);
            Path directory = Path.of(args[2]);
            try {
                try (ConfigurableApplicationContext context = DurableSampleApplicationTest
                    .application(Worker.class)
                    .initializers(app -> app
                        .getBeanFactory()
                        .registerSingleton("deployment", new Deployment(recovery)))
                    .run("--spring.main.web-application-type=none",
                            "--compileflow.durable.database.migrate=" + !recovery)) {
                    DurableProcessEngine engine = context.getBean(DurableProcessEngine.class);
                    Probe service = context.getBean(Probe.class);
                    if (recovery) {
                        verifyRecovery(engine, runId, service, context);
                    } else {
                        submitApproval(engine, runId);
                        assertThat(service.committed.await(25, TimeUnit.SECONDS)).as("Publication commit").isTrue();
                        assertThat(service.drafts.get()).isOne();
                        assertThat(service.publications).hasSize(1);
                        assertThat(engine.getRun(runId).orElseThrow().activeWork()).isEqualTo(
                                new ActiveWorkSummary(0, 0, 1, 1, 0, 0));
                        Files.createFile(directory.resolve("committed"));
                        awaitKill();
                    }
                }
                Files.createFile(directory.resolve("recovered"));
            } catch (Throwable failure) {
                // Only expose exception type and code location. Never forward child logs or exception payloads.
                Files.writeString(directory.resolve("failure"), location(failure));
                throw failure;
            }
        }

        private static String location(Throwable failure) {
            for (StackTraceElement frame : failure.getStackTrace()) {
                if (frame.getClassName().equals(Worker.class.getName())) {
                    return failure.getClass().getName() + " at " + frame;
                }
            }
            return failure.getClass().getName();
        }

        @Bean
        DurableVersionDefinitionSource durableVersionDefinitionSource(Deployment deployment) throws IOException {
            return deployment.recovery()
                    ? new UnavailableDefinitions()
                    : new DurableSampleApplication().durableVersionDefinitionSource();
        }

        @Bean
        Probe publicationService(DataSource dataSource, Deployment deployment) {
            return new Probe(dataSource, deployment.recovery());
        }

        private static void submitApproval(DurableProcessEngine engine, ProcessRunId runId) throws InterruptedException {
            engine.start(runId, DurableSampleApplication.PUBLICATION_PROCESS,
                    Map.of("submittedText", submittedText(runId)));
            WaitToken token =
                    new WaitToken(DurableSampleApplication.DemoWaitNotifications.awaitWaitToken(runId,
                            Duration.ofSeconds(25)));
            engine.stopWorkers();
            Map<String, Boolean> approval = Map.of("approved", true);
            assertThatThrownBy(() -> engine.completeWait(ProcessRunId.random(), token, approval))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.INVALID_WAIT_TOKEN));
            assertThat(engine.getRun(runId).orElseThrow().activeWork().waits()).isOne();
            assertThat(engine.completeWait(runId, token, approval).runId()).isEqualTo(runId);
            assertThat(engine.completeWait(runId, token, approval).runId()).isEqualTo(runId);
            assertThatThrownBy(() -> engine.completeWait(runId, token, Map.of("approved", false)))
                .isInstanceOfSatisfying(DurableProcessException.class, failure -> assertThat(failure.getErrorCode())
                    .isEqualTo(DurableErrorCode.WAIT_COMPLETION_MISMATCH));
            engine.startWorkers();
        }

        private static void verifyRecovery(DurableProcessEngine engine, ProcessRunId runId, Probe service,
                ConfigurableApplicationContext context) {
            String draft = "Draft: " + submittedText(runId);
            StoredResult publication =
                    storedResult(new JdbcTemplate(context.getBean(DataSource.class)), "publish", draft);
            await()
                .atMost(Duration.ofSeconds(45))
                .until(() -> engine.getRun(runId).orElseThrow().status().isTerminal());
            assertThat(engine.getRunResult(runId)).isInstanceOfSatisfying(ProcessRunResult.Succeeded.class, success -> {
                assertThat(success.processVersion()).isEqualTo(DurableSampleApplication.PUBLICATION_PROCESS);
                assertThat(success.output())
                    .containsExactlyInAnyOrderEntriesOf(Map.of("draft", draft, "approved", true, "publicationId",
                            publication.value()));
            });
            assertThat(engine.getRun(runId).orElseThrow().activeWork()).isEqualTo(ActiveWorkSummary.NONE);
            assertThat(service.drafts.get()).isZero();
            assertThat(service.publications).containsExactly(publication.effectId());
            assertThat(context.getBean(DurableVersionDefinitionSource.class))
                .isInstanceOfSatisfying(UnavailableDefinitions.class, source -> assertThat(source.requests()).isZero());
        }
    }

    private record Deployment(boolean recovery) {}

    public static final class Probe extends PublicationService {
        private final boolean recovery;
        private final CountDownLatch committed = new CountDownLatch(1);
        private final AtomicInteger drafts = new AtomicInteger();
        private final List<String> publications = new CopyOnWriteArrayList<>();

        Probe(DataSource database, boolean recovery) {
            super(database);
            this.recovery = recovery;
        }

        @Override
        public String draft(String submittedText, String effectId) {
            drafts.incrementAndGet();
            return super.draft(submittedText, effectId);
        }

        @Override
        public String publish(String draft, String effectId) {
            publications.add(effectId);
            String result = super.publish(draft, effectId);
            if (!recovery) {
                committed.countDown();
                awaitKill();
            }
            return result;
        }
    }

    private static void awaitKill() {
        try {
            new CountDownLatch(1).await(90, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        throw new IllegalStateException("Expected the test driver to kill this JVM");
    }
}
