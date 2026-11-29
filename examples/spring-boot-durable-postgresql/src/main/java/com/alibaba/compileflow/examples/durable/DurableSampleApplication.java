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

import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.durable.spi.admission.DurableVersionDefinitionSource;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.spi.outbox.DurableOutboxSink;
import com.alibaba.compileflow.durable.spi.outbox.DurableOutboxSink.OutboundEvent;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessRef;
import com.alibaba.compileflow.common.extension.ExtensionRealization;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;

/**
 * Runs the order and publication examples with PostgreSQL-backed Durable state.
 *
 * @author yusu
 */
@SpringBootApplication
public class DurableSampleApplication {
    public static final ProcessRef.Version PROCESS = ProcessRef.version("default", "durable.sample.order", "v1");
    public static final ProcessRef.Version PUBLICATION_PROCESS =
            ProcessRef.version("default", "durable.sample.publication", "v1");

    public static void main(String[] args) {
        SpringApplication.run(DurableSampleApplication.class, args);
    }

    @Bean
    DurableVersionDefinitionSource durableVersionDefinitionSource() throws IOException {
        Map<ProcessRef.Version, DurableVersionDefinitionSource.VersionDefinition> definitions = Map.of(PROCESS,
                definition(PROCESS, "flows/durable-order.bpm"), PUBLICATION_PROCESS,
                definition(PUBLICATION_PROCESS, "flows/durable-publication.bpm"));
        return requested -> Optional.ofNullable(definitions.get(requested));
    }

    private static DurableVersionDefinitionSource.VersionDefinition definition(ProcessRef.Version version,
            String resource) throws IOException {
        String content = new String(new ClassPathResource(resource).getContentAsByteArray(), StandardCharsets.UTF_8);
        return new DurableVersionDefinitionSource.VersionDefinition(ProcessDefinition.inline(ProcessModelType.TBBPM,
                version.code(), content));
    }

    @Bean
    PublicationService publicationService(DataSource dataSource) {
        return new PublicationService(dataSource);
    }

    /**
     * Demo Effect Action resolved by the current deployment, never persisted as Kernel identity.
     */
    public static final class DemoChargeAction {
        private static final List<String> CHARGED_ORDER_IDS = new CopyOnWriteArrayList<>();

        public String charge(String orderId) {
            String value = Objects.requireNonNull(orderId, "orderId").trim();
            if (value.isEmpty()) {
                throw new IllegalArgumentException("orderId must not be blank");
            }
            CHARGED_ORDER_IDS.add(value);
            return "rcpt-" + value;
        }

        static List<String> chargedOrderIds() {
            return List.copyOf(CHARGED_ORDER_IDS);
        }

        static void reset() {
            CHARGED_ORDER_IDS.clear();
        }
    }

    /**
     * Declared, stateless notification adapter for this in-memory test fixture.
     * Production delivery must return only after an authenticated destination durably accepts the event.
     */
    @ExtensionRealization
    public static final class RecordingOutboxSink implements DurableOutboxSink {
        @Override
        public void deliver(OutboundEvent event) {
            DemoWaitNotifications.record(event);
        }
    }

    /**
     * Passive example notification data, shared across engine instances and partitioned by Run ID.
     * This fixture has no durable-delivery guarantee and must be replaced by a production review channel.
     */
    static final class DemoWaitNotifications {
        private static final Map<ProcessRunId, Inbox> INBOXES = new ConcurrentHashMap<>();

        private DemoWaitNotifications() {
        }

        private static void record(OutboundEvent event) {
            Objects.requireNonNull(event, "event");
            if (!"WAIT_COMMITTED".equals(event.eventType())) {
                return;
            }
            Object token = event.payload().get("waitToken");
            if (!(token instanceof String value) || value.isBlank()) {
                throw new IllegalArgumentException("WAIT_COMMITTED must include a non-blank waitToken");
            }
            Inbox inbox = INBOXES.computeIfAbsent(event.runId(), ignored -> new Inbox());
            synchronized (inbox) {
                if (inbox.delivered.add(event.eventId())) {
                    inbox.waitTokens.add(value);
                }
            }
        }

        static String awaitWaitToken(ProcessRunId runId, Duration timeout) throws InterruptedException {
            Objects.requireNonNull(runId, "runId");
            Objects.requireNonNull(timeout, "timeout");
            Inbox inbox = INBOXES.computeIfAbsent(runId, ignored -> new Inbox());
            String token = inbox.waitTokens.poll(timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (token == null) {
                throw new IllegalStateException("Timed out waiting for a Durable Wait token for Run " + runId);
            }
            return token;
        }

        static void reset() {
            INBOXES.clear();
        }

        private static final class Inbox {
            private final Set<UUID> delivered = ConcurrentHashMap.newKeySet();
            private final LinkedBlockingQueue<String> waitTokens = new LinkedBlockingQueue<>();
        }
    }
}
