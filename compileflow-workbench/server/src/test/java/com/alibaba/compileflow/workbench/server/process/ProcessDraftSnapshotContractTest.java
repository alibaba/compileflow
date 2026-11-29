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
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.workbench.server.security.ServerIdentity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("test")
@Timeout(30)
class ProcessDraftSnapshotContractTest {
    @Autowired
    private EntityManagerFactory factory;
    @Autowired
    private ServerIdentity identity;
    private String processCode;

    @BeforeEach
    void chooseIsolatedProcessCode() {
        processCode = "snapshot.contract." + UUID.randomUUID();
    }

    @AfterEach
    void removeOnlyThisTestsDraft() {
        inTransaction(manager -> manager
            .createQuery("delete from ProcessDraftEntity f where f.code = :code")
            .setParameter("code", processCode)
            .executeUpdate());
    }

    private <T> T inTransaction(Function<EntityManager, T> action) {
        try (EntityManager manager = factory.createEntityManager()) {
            manager.getTransaction().begin();
            try {
                T result = action.apply(manager);
                manager.getTransaction().commit();
                return result;
            } finally {
                if (manager.getTransaction().isActive()) {
                    manager.getTransaction().rollback();
                }
            }
        }
    }

    private <T> T transaction(Function<ProcessDraftService, T> action) {
        return inTransaction(manager -> {
            ProcessDraftRepository repository =
                    new JpaRepositoryFactory(manager).getRepository(ProcessDraftRepository.class);
            return action.apply(new ProcessDraftService(repository, identity));
        });
    }

    private ProcessDraftService.ProcessRecord create(String xml) {
        return transaction(service -> service.createProcess(
                new ProcessDraftService.ProcessCreate(processCode, "Snapshot", ProcessModelType.TBBPM, xml, null,
                        List.of())));
    }

    private ProcessDraftService.ProcessRecord replace(ProcessDraftService.ProcessRecord original) {
        transaction(service -> service.deleteProcess(original.code(), original.revision()));
        return create("replacement");
    }

    @Test
    void snapshotUpdateAcceptsAnEarlierDatabaseClockObservation() {
        var original = create("original");
        Instant previousObservation =
                Instant.ofEpochMilli(Instant.parse(original.createdAt()).toEpochMilli() + 3_600_000L);
        inTransaction(manager -> manager
            .createQuery(
                    "update ProcessDraftEntity f set f.createdAt = :observedAt, f.updatedAt = :observedAt where f.code = :code")
            .setParameter("observedAt", previousObservation)
            .setParameter("code", processCode)
            .executeUpdate());

        var updated = transaction(service -> service
            .updateProcess(original.code(),
                    new ProcessDraftService.ProcessUpdate("Updated", "updated", null, List.of(), original.revision()))
            .orElseThrow());

        assertThat(Instant.parse(updated.createdAt())).isEqualTo(previousObservation);
        assertThat(Instant.parse(updated.updatedAt())).isBefore(previousObservation);
        assertThat(updated.revision()).isNotEqualTo(original.revision());
        var persisted = transaction(service -> service.getProcess(original.code()).orElseThrow());
        assertThat(persisted).isEqualTo(updated);
    }

    @Test
    void everySuccessfulSnapshotReceivesAFreshOpaqueToken() {
        var original = create("original");
        var updated = transaction(service -> service
            .updateProcess(original.code(),
                    new ProcessDraftService.ProcessUpdate(original.name(), original.xml(), null, List.of(),
                            original.revision()))
            .orElseThrow());
        assertThat(UUID.fromString(original.revision()).toString()).isEqualTo(original.revision());
        assertThat(UUID.fromString(updated.revision()).toString()).isEqualTo(updated.revision());
        assertThat(updated.revision()).isNotEqualTo(original.revision());
        assertThat(transaction(service -> service.getProcess(original.code()).orElseThrow()).revision())
            .isEqualTo(updated.revision());
    }

    @Test
    void staleUpdateCannotMutateARecreatedDraft() {
        stalePageCannotMutateARecreatedDraft(false);
    }

    @Test
    void staleDeleteCannotMutateARecreatedDraft() {
        stalePageCannotMutateARecreatedDraft(true);
    }

    private void stalePageCannotMutateARecreatedDraft(boolean delete) {
        var original = create("original");
        var replacement = replace(original);
        var storedReplacement = transaction(service -> service.getProcess(original.code()).orElseThrow());
        assertThat(replacement.revision()).isNotEqualTo(original.revision());
        assertThatThrownBy(() -> transaction(service -> delete
                ? service.deleteProcess(original.code(), original.revision())
                : service.updateProcess(original.code(),
                        new ProcessDraftService.ProcessUpdate("Stale", "stale", null, List.of(), original.revision()))))
            .isInstanceOf(ProcessRevisionConflictException.class);
        var retained = transaction(service -> service.getProcess(original.code()).orElseThrow());
        assertThat(retained).isEqualTo(storedReplacement);
    }

    @Test
    void sqlUpdateRejectsReplacementAfterTheApplicationRead() {
        sqlPredicateRejectsReplacementAfterTheApplicationRead(false);
    }

    @Test
    void sqlDeleteRejectsReplacementAfterTheApplicationRead() {
        sqlPredicateRejectsReplacementAfterTheApplicationRead(true);
    }

    private void sqlPredicateRejectsReplacementAfterTheApplicationRead(boolean delete) {
        var original = create("original");
        try (EntityManager manager = factory.createEntityManager()) {
            manager.getTransaction().begin();
            try {
                ProcessDraftRepository delegate =
                        new JpaRepositoryFactory(manager).getRepository(ProcessDraftRepository.class);
                var loaded = delegate.findById(original.code());
                // Preserve A's already-read entity while B commits delete/recreate on another connection.
                replace(original);
                AtomicBoolean firstRead = new AtomicBoolean(true);
                ProcessDraftRepository repository = (ProcessDraftRepository) Proxy.newProxyInstance(ProcessDraftRepository.class
                    .getClassLoader(), new Class<?>[] {ProcessDraftRepository.class}, (proxy, method, arguments) -> {
                    if (method.getName().equals("findById") && firstRead.getAndSet(false)) {
                        return loaded;
                    }
                    try {
                        return method.invoke(delegate, arguments);
                    } catch (InvocationTargetException failure) {
                        throw failure.getCause();
                    }
                });
                ProcessDraftService service = new ProcessDraftService(repository, identity);
                assertThatThrownBy(() -> {
                    if (delete) {
                        service.deleteProcess(original.code(), original.revision());
                    } else {
                        service.updateProcess(original.code(),
                                new ProcessDraftService.ProcessUpdate("Stale", "stale", null, List.of(),
                                        original.revision()));
                    }
                }).isInstanceOf(ProcessRevisionConflictException.class);
            } finally {
                if (manager.getTransaction().isActive()) {
                    manager.getTransaction().rollback();
                }
            }
        }
        var retained = transaction(service -> service.getProcess(original.code()).orElseThrow());
        assertThat(retained.xml()).isEqualTo("replacement");
        assertThat(retained.revision()).isNotEqualTo(original.revision());
    }
}
