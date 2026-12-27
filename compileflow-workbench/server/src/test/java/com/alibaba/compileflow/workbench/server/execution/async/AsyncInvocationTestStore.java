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
package com.alibaba.compileflow.workbench.server.execution.async;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.alibaba.compileflow.workbench.server.config.CompileFlowWorkbenchServerProperties;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

/**
 * In-memory repository behavior shared by async invocation service tests.
 */
final class AsyncInvocationTestStore {
    private AsyncInvocationTestStore() {
    }

    static AsyncInvocationStore invocationStore(AsyncInvocationRepository repository) {
        return invocationStore(repository, System::currentTimeMillis);
    }

    static AsyncInvocationStore invocationStore(AsyncInvocationRepository repository, LongSupplier clock) {
        AsyncInvocationAttemptRepository attempts = mock(AsyncInvocationAttemptRepository.class);
        when(attempts.saveAndFlush(any(AsyncInvocationAttemptEntity.class)))
            .thenAnswer(invocation -> invocation.getArgument(0));
        when(attempts.finishOwned(anyString(), anyString(), anyString(), anyString(), any(), any(), any(), any(),
                anyLong(), any()))
            .thenReturn(1);
        when(attempts.finishExpired(anyString(), anyString(), anyString(), anyString(), anyString(), anyString(),
                anyString(), any(), anyLong(), any()))
            .thenReturn(1);
        CompileFlowWorkbenchServerProperties properties = mock(CompileFlowWorkbenchServerProperties.class);
        CompileFlowWorkbenchServerProperties.Database database =
                mock(CompileFlowWorkbenchServerProperties.Database.class);
        when(properties.getDatabase()).thenReturn(database);
        when(database.getProvider()).thenReturn(CompileFlowWorkbenchServerProperties.Database.Provider.POSTGRESQL);
        EntityManager entityManager = mock(EntityManager.class);
        when(entityManager.createNativeQuery(anyString())).thenAnswer(call -> {
            Query query = mock(Query.class);
            AtomicReference<String> id = new AtomicReference<>();
            when(query.setParameter(eq("id"), any())).thenAnswer(binding -> {
                id.set(binding.getArgument(1));
                return query;
            });
            when(query.getResultList())
                .thenAnswer(ignored -> repository
                    .findById(id.get())
                    .map(entity -> List.of(entity.getInvocationId()))
                    .orElseGet(List::of));
            return query;
        });
        return new JpaAsyncInvocationStore(repository, attempts, entityManager, properties) {
            @Override
            public void insert(AsyncInvocationEntity invocation) {
                repository.save(invocation);
            }

            @Override
            public long currentTimeMillis() {
                return clock.getAsLong();
            }

            @Override
            public Set<String> renewLeases(Map<String, String> authorities, String runningStatus, long extensionMillis) {
                long now = currentTimeMillis();
                long leaseUntil = now > Long.MAX_VALUE - extensionMillis ? Long.MAX_VALUE : now + extensionMillis;
                Set<String> renewed = new LinkedHashSet<>();
                for (Map.Entry<String, String> authority : authorities.entrySet()) {
                    AsyncInvocationEntity entity = repository.findById(authority.getKey()).orElse(null);
                    if (entity != null && runningStatus.equals(entity.getStatus())
                            && authority.getValue().equals(entity.getLeaseToken()) && entity.getLeaseUntil() != null
                            && entity.getLeaseUntil() >= now) {
                        entity.setLeaseUntil(leaseUntil);
                        entity.setUpdatedAt(now);
                        repository.save(entity);
                        renewed.add(authority.getKey());
                    }
                }
                return Set.copyOf(renewed);
            }
        };
    }

    static AsyncInvocationRepository repository() {
        AsyncInvocationRepository repository = mock(AsyncInvocationRepository.class);
        Map<String, AsyncInvocationEntity> store = new ConcurrentHashMap<>();
        when(repository.findById(any(String.class))).thenAnswer(inv -> {
            String invocationId = inv.getArgument(0);
            AsyncInvocationEntity entity = store.get(invocationId);
            return entity == null ? Optional.empty() : Optional.of(copy(entity));
        });
        when(repository.save(any(AsyncInvocationEntity.class))).thenAnswer(inv -> {
            AsyncInvocationEntity entity = copy(inv.getArgument(0));
            store.put(entity.getInvocationId(), entity);
            return copy(entity);
        });
        when(repository.claimQueued(any(String.class), any(String.class), any(String.class), anyLong(),
                any(String.class), anyLong()))
            .thenAnswer(inv -> {
                String invocationId = inv.getArgument(0);
                String queued = inv.getArgument(1);
                String running = inv.getArgument(2);
                Long now = inv.getArgument(3);
                String leaseToken = inv.getArgument(4);
                Long leaseUntil = inv.getArgument(5);
                AsyncInvocationEntity entity = store.get(invocationId);
                if (entity == null || !queued.equals(entity.getStatus()) || entity.getAvailableAt() > now) {
                    return 0;
                }
                entity.setStatus(running);
                entity.setAttempts(entity.getAttempts() + 1);
                entity.setTotalAttempts(entity.getTotalAttempts() + 1L);
                entity.setStartedAt(now);
                entity.setUpdatedAt(now);
                entity.setLeaseToken(leaseToken);
                entity.setLeaseUntil(leaseUntil);
                return 1;
            });
        when(repository.completeOwned(any(String.class), any(String.class), any(String.class), any(String.class),
                any(String.class), any(String.class), any(), any(), anyLong()))
            .thenAnswer(inv -> {
                AsyncInvocationEntity entity = owned(store, inv, 0, 1, 3, 8);
                if (entity == null) {
                    return 0;
                }
                long now = inv.getArgument(8);
                entity.setStatus(inv.getArgument(2));
                entity.setRoutingJson(inv.getArgument(4));
                entity.setResultJson(inv.getArgument(5));
                entity.setErrorCode(null);
                entity.setErrorMessage(null);
                entity.setTraceId(inv.getArgument(6));
                entity.setDurationMs(inv.getArgument(7));
                finishOwnership(entity, now, now);
                return 1;
            });
        when(repository.retryOwned(any(String.class), any(String.class), any(String.class), any(String.class),
                any(String.class), any(), any(String.class), any(String.class), any(), any(), anyLong(), anyLong()))
            .thenAnswer(inv -> {
                AsyncInvocationEntity entity = owned(store, inv, 0, 1, 3, 11);
                if (entity == null || entity.getAttempts() >= entity.getMaxAttempts()) {
                    return 0;
                }
                long now = inv.getArgument(11);
                entity.setStatus(inv.getArgument(2));
                entity.setRoutingJson(inv.getArgument(4));
                entity.setResultJson(inv.getArgument(5));
                entity.setErrorCode(inv.getArgument(6));
                entity.setErrorMessage(inv.getArgument(7));
                entity.setTraceId(inv.getArgument(8));
                entity.setDurationMs(inv.getArgument(9));
                finishOwnership(entity, inv.getArgument(10), now);
                entity.setCompletedAt(null);
                return 1;
            });
        when(repository.deadLetterOwned(any(String.class), any(String.class), any(String.class), any(String.class),
                any(String.class), any(), any(String.class), any(String.class), any(), any(), anyLong()))
            .thenAnswer(inv -> {
                AsyncInvocationEntity entity = owned(store, inv, 0, 1, 3, 10);
                if (entity == null) {
                    return 0;
                }
                long now = inv.getArgument(10);
                entity.setStatus(inv.getArgument(2));
                entity.setRoutingJson(inv.getArgument(4));
                entity.setResultJson(inv.getArgument(5));
                entity.setErrorCode(inv.getArgument(6));
                entity.setErrorMessage(inv.getArgument(7));
                entity.setTraceId(inv.getArgument(8));
                entity.setDurationMs(inv.getArgument(9));
                finishOwnership(entity, now, now);
                return 1;
            });
        when(repository.recoverExpiredForRetry(any(String.class), any(String.class), any(String.class),
                any(String.class), any(String.class), any(String.class), anyLong(), anyLong()))
            .thenAnswer(inv -> {
                AsyncInvocationEntity entity = expired(store, inv, 0, 1, 7);
                if (entity == null || entity.getAttempts() >= entity.getMaxAttempts()) {
                    return 0;
                }
                if (!inv.getArgument(3).equals(entity.getLeaseToken())) {
                    return 0;
                }
                entity.setStatus(inv.getArgument(2));
                entity.setErrorCode(inv.getArgument(4));
                entity.setErrorMessage(inv.getArgument(5));
                finishOwnership(entity, inv.getArgument(6), inv.getArgument(7));
                entity.setCompletedAt(null);
                return 1;
            });
        when(repository.recoverExpiredToDeadLetter(any(String.class), any(String.class), any(String.class),
                any(String.class), any(String.class), any(String.class), anyLong()))
            .thenAnswer(inv -> {
                AsyncInvocationEntity entity = expired(store, inv, 0, 1, 6);
                if (entity == null || entity.getAttempts() < entity.getMaxAttempts()) {
                    return 0;
                }
                if (!inv.getArgument(3).equals(entity.getLeaseToken())) {
                    return 0;
                }
                long now = inv.getArgument(6);
                entity.setStatus(inv.getArgument(2));
                entity.setErrorCode(inv.getArgument(4));
                entity.setErrorMessage(inv.getArgument(5));
                finishOwnership(entity, now, now);
                return 1;
            });
        when(repository.requeueDeadLetter(any(String.class), any(String.class), any(String.class), anyInt(), anyLong()))
            .thenAnswer(inv -> {
                AsyncInvocationEntity entity = store.get(inv.getArgument(0));
                if (entity == null || !inv.getArgument(1).equals(entity.getStatus())
                        || entity.getRedriveCount() != (int) inv.getArgument(3)) {
                    return 0;
                }
                long now = inv.getArgument(4);
                entity.setStatus(inv.getArgument(2));
                entity.setAttempts(0);
                entity.setRedriveCount(entity.getRedriveCount() + 1);
                entity.setErrorCode(null);
                entity.setErrorMessage(null);
                entity.setResultJson(null);
                entity.setTraceId(null);
                entity.setDurationMs(null);
                entity.setStartedAt(null);
                entity.setCompletedAt(null);
                finishOwnership(entity, now, now);
                entity.setCompletedAt(null);
                return 1;
            });
        when(repository.findReadyInvocationIds(anyString(), anyLong(), any(PageRequest.class))).thenAnswer(inv -> {
            String status = inv.getArgument(0);
            long availableAt = inv.getArgument(1);
            PageRequest pageRequest = inv.getArgument(2);
            return store
                .values()
                .stream()
                .filter(entity -> status.equals(entity.getStatus()) && entity.getAvailableAt() <= availableAt)
                .sorted(Comparator
                    .comparingLong(AsyncInvocationEntity::getAvailableAt)
                    .thenComparingLong(AsyncInvocationEntity::getCreatedAt)
                    .thenComparing(AsyncInvocationEntity::getInvocationId))
                .limit(pageRequest.getPageSize())
                .map(AsyncInvocationEntity::getInvocationId)
                .toList();
        });
        when(repository.findByStatus(any(String.class), any(PageRequest.class))).thenAnswer(inv -> {
            String status = inv.getArgument(0);
            PageRequest pageRequest = inv.getArgument(1);
            List<AsyncInvocationEntity> matches = new ArrayList<>();
            for (AsyncInvocationEntity entity : store.values()) {
                if (status.equals(entity.getStatus())) {
                    matches.add(copy(entity));
                }
            }
            return new PageImpl<>(matches, pageRequest, matches.size()).map(AsyncInvocationTestStore::summary);
        });
        when(repository.findAllProjectedBy(any(PageRequest.class))).thenAnswer(inv -> {
            PageRequest pageRequest = inv.getArgument(0);
            List<AsyncInvocationEntity> matches = copies(store.values());
            return new PageImpl<>(matches, pageRequest, matches.size()).map(AsyncInvocationTestStore::summary);
        });
        when(repository.findByProcessCode(any(String.class), any(PageRequest.class))).thenAnswer(inv -> {
            String processCode = inv.getArgument(0);
            PageRequest pageRequest = inv.getArgument(1);
            List<AsyncInvocationEntity> matches = new ArrayList<>();
            for (AsyncInvocationEntity entity : store.values()) {
                if (processCode.equals(entity.getProcessCode())) {
                    matches.add(copy(entity));
                }
            }
            return new PageImpl<>(matches, pageRequest, matches.size()).map(AsyncInvocationTestStore::summary);
        });
        when(repository.findByProcessCodeAndStatus(any(String.class), any(String.class), any(PageRequest.class)))
            .thenAnswer(inv -> {
                String processCode = inv.getArgument(0);
                String status = inv.getArgument(1);
                PageRequest pageRequest = inv.getArgument(2);
                List<AsyncInvocationEntity> matches = new ArrayList<>();
                for (AsyncInvocationEntity entity : store.values()) {
                    if (processCode.equals(entity.getProcessCode()) && status.equals(entity.getStatus())) {
                        matches.add(copy(entity));
                    }
                }
                return new PageImpl<>(matches, pageRequest, matches.size()).map(AsyncInvocationTestStore::summary);
            });
        when(repository.findExpiredRecoveryCandidates(anyString(), anyLong(), any(PageRequest.class))).thenAnswer(inv -> {
            String status = inv.getArgument(0);
            long leaseUntil = inv.getArgument(1);
            PageRequest pageRequest = inv.getArgument(2);
            return store
                .values()
                .stream()
                .filter(entity -> status.equals(entity.getStatus()) && entity.getLeaseUntil() != null
                        && entity.getLeaseUntil() < leaseUntil)
                .limit(pageRequest.getPageSize())
                .map(entity -> new AsyncInvocationRecoveryCandidate(entity.getInvocationId(), entity.getLeaseToken(),
                        entity.getStartedAt(), entity.getRetryDelayMs()))
                .toList();
        });
        when(repository.countByStatusAndAvailableAtLessThanEqual(anyString(), anyLong())).thenAnswer(inv -> {
            String status = inv.getArgument(0);
            long availableAt = inv.getArgument(1);
            return store
                .values()
                .stream()
                .filter(entity -> status.equals(entity.getStatus()) && entity.getAvailableAt() <= availableAt)
                .count();
        });
        when(repository.findOldestReadyAvailableAt(anyString(), anyLong())).thenAnswer(inv -> {
            String status = inv.getArgument(0);
            long availableAt = inv.getArgument(1);
            return store
                .values()
                .stream()
                .filter(entity -> status.equals(entity.getStatus()) && entity.getAvailableAt() <= availableAt)
                .map(AsyncInvocationEntity::getAvailableAt)
                .min(Long::compareTo)
                .orElse(null);
        });
        when(repository.countByStatus(any(String.class))).thenAnswer(inv -> {
            String status = inv.getArgument(0);
            long count = 0;
            for (AsyncInvocationEntity entity : store.values()) {
                if (status.equals(entity.getStatus())) {
                    count++;
                }
            }
            return count;
        });
        when(repository.countByStatusAndLeaseUntilLessThan(any(String.class), anyLong())).thenAnswer(inv -> {
            String status = inv.getArgument(0);
            Long leaseUntil = inv.getArgument(1);
            long count = 0;
            for (AsyncInvocationEntity entity : store.values()) {
                if (status.equals(entity.getStatus()) && entity.getLeaseUntil() != null
                        && entity.getLeaseUntil() < leaseUntil) {
                    count++;
                }
            }
            return count;
        });
        return repository;
    }

    private static AsyncInvocationEntity owned(Map<String, AsyncInvocationEntity> store, InvocationOnMock invocation,
            int invocationIdIndex, int statusIndex, int leaseTokenIndex, int nowIndex) {
        AsyncInvocationEntity entity = store.get(invocation.getArgument(invocationIdIndex));
        long now = invocation.getArgument(nowIndex);
        if (entity == null || !invocation.getArgument(statusIndex).equals(entity.getStatus())
                || !invocation.getArgument(leaseTokenIndex).equals(entity.getLeaseToken())
                || entity.getLeaseUntil() == null || entity.getLeaseUntil() < now) {
            return null;
        }
        return entity;
    }

    private static AsyncInvocationEntity expired(Map<String, AsyncInvocationEntity> store, InvocationOnMock invocation,
            int invocationIdIndex, int statusIndex, int nowIndex) {
        AsyncInvocationEntity entity = store.get(invocation.getArgument(invocationIdIndex));
        long now = invocation.getArgument(nowIndex);
        if (entity == null || !invocation.getArgument(statusIndex).equals(entity.getStatus())
                || entity.getLeaseUntil() == null || entity.getLeaseUntil() >= now) {
            return null;
        }
        return entity;
    }

    private static void finishOwnership(AsyncInvocationEntity entity, long availableAt, long now) {
        entity.setLeaseToken(null);
        entity.setLeaseUntil(null);
        entity.setAvailableAt(availableAt);
        entity.setUpdatedAt(now);
        entity.setCompletedAt(now);
    }

    private static List<AsyncInvocationEntity> copies(Iterable<AsyncInvocationEntity> entities) {
        List<AsyncInvocationEntity> result = new ArrayList<>();
        for (AsyncInvocationEntity entity : entities) {
            result.add(copy(entity));
        }
        return result;
    }

    static AsyncInvocationSummaryProjection summary(AsyncInvocationEntity entity) {
        return new org.springframework.data.projection.SpelAwareProxyProjectionFactory()
            .createProjection(AsyncInvocationSummaryProjection.class, entity);
    }

    private static AsyncInvocationEntity copy(AsyncInvocationEntity source) {
        AsyncInvocationEntity target = new AsyncInvocationEntity();
        target.setInvocationId(source.getInvocationId());
        target.setProcessCode(source.getProcessCode());
        target.setStatus(source.getStatus());
        target.setAttempts(source.getAttempts());
        target.setTotalAttempts(source.getTotalAttempts());
        target.setRedriveCount(source.getRedriveCount());
        target.setMaxAttempts(source.getMaxAttempts());
        target.setRetryDelayMs(source.getRetryDelayMs());
        target.setAvailableAt(source.getAvailableAt());
        target.setParamsJson(source.getParamsJson());
        target.setRequestFingerprint(source.getRequestFingerprint());
        target.setRoutingJson(source.getRoutingJson());
        target.setResultJson(source.getResultJson());
        target.setErrorCode(source.getErrorCode());
        target.setErrorMessage(source.getErrorMessage());
        target.setTraceId(source.getTraceId());
        target.setLeaseToken(source.getLeaseToken());
        target.setLeaseUntil(source.getLeaseUntil());
        target.setDurationMs(source.getDurationMs());
        target.setCreatedAt(source.getCreatedAt());
        target.setUpdatedAt(source.getUpdatedAt());
        target.setStartedAt(source.getStartedAt());
        target.setCompletedAt(source.getCompletedAt());
        return target;
    }
}
