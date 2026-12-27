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
package com.alibaba.compileflow.deploy.controlplane;

import com.alibaba.compileflow.deploy.api.error.DeploymentErrorCode;
import com.alibaba.compileflow.deploy.api.error.DeploymentException;
import com.alibaba.compileflow.deploy.api.rollout.ProcessRollout;
import com.alibaba.compileflow.deploy.api.rollout.RolloutConstraints;
import com.alibaba.compileflow.deploy.api.rollout.RolloutOperationKind;
import com.alibaba.compileflow.deploy.api.rollout.RolloutPhase;
import com.alibaba.compileflow.deploy.api.rollout.RolloutStrategy;
import com.alibaba.compileflow.deploy.spi.store.RolloutCreateRequest;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionRecord;
import com.alibaba.compileflow.deploy.spi.store.ProcessVersionStore;
import com.alibaba.compileflow.engine.ProcessRef;
import java.time.Instant;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Validates observable Provider result contracts before exposing results to callers.
 */
final class DeploymentStoreResults {
    private DeploymentStoreResults() {
    }

    static Optional<ProcessVersionRecord> version(ProcessVersionStore store, ProcessRef.Version ref) {
        return lookup(store.find(ref.namespace(), ref.code(), ref.version()), record -> ref.equals(record.getRef()),
                "Version");
    }

    static ProcessVersionRecord requireVersion(ProcessVersionStore store, ProcessRef.Version version) {
        return version(store, version)
            .orElseThrow(() -> DeploymentException
                .builder(DeploymentErrorCode.VERSION_NOT_FOUND, "Target version is not published")
                .namespace(version.namespace())
                .code(version.code())
                .version(version.version())
                .build());
    }

    static <T> Optional<T> lookup(Optional<T> result, Predicate<T> matches, String subject) {
        if (result == null) {
            throw invalid("Store returned a null " + subject + " lookup");
        }
        require(result.isEmpty() || matches.test(result.get()), "Store returned a different " + subject + " identity");
        return result;
    }

    static <T> List<T> page(List<T> records, int maximum, String subject) {
        if (records == null || maximum < 0) {
            throw invalid("Store returned an invalid " + subject + " page size");
        }
        List<T> snapshot = new ArrayList<>();
        for (T record : records) {
            if (snapshot.size() == maximum) {
                throw invalid("Store returned an invalid " + subject + " page size");
            }
            snapshot.add(record);
        }
        require(snapshot.stream().noneMatch(Objects::isNull), "Store returned a null " + subject + " record");
        return List.copyOf(snapshot);
    }

    /**
     * Strict descending keyset order with unsigned UTF-8 bytes as the identity tie-breaker.
     * Java's UTF-16 String order is different for supplementary Unicode characters.
     */
    static boolean beforeKey(long time, String identity, long previousTime, String previousIdentity) {
        return time < previousTime
                || (time == previousTime
                && Arrays.compareUnsigned(identity.getBytes(StandardCharsets.UTF_8),
                        previousIdentity.getBytes(StandardCharsets.UTF_8)) < 0);
    }

    static long createdAt(Instant value) {
        if (value == null || !value.isAfter(Instant.EPOCH)) {
            throw invalid("Store returned an invalid creation timestamp");
        }
        try {
            long millis = value.toEpochMilli();
            require(Instant.ofEpochMilli(millis).equals(value), "Store creation timestamp exceeds keyset precision");
            return millis;
        } catch (ArithmeticException failure) {
            throw DeploymentException.of(DeploymentErrorCode.STORAGE_ERROR,
                    "Store creation timestamp exceeds keyset range", failure);
        }
    }

    /**
     * Checks immutable request identity. A canary replay may return a later committed phase
     * or weight; the Store remains responsible for validating the complete original fingerprint.
     */
    static ProcessRollout createdRollout(RolloutCreateRequest request, ProcessRollout receipt) {
        ProcessRef.Alias alias = ProcessRef.alias(request.getNamespace(), request.getCode(), request.getAlias());
        ProcessRef.Version target = request.getTargetVersion() == null
                ? null
                : ProcessRef.version(request.getNamespace(), request.getCode(), request.getTargetVersion());
        if (receipt == null) {
            throw invalid("Store returned a Rollout receipt inconsistent with the creation request");
        }
        require(alias.equals(receipt.getAlias()) && Objects.equals(target, receipt.getTargetVersion())
                && request.getOperationKind() == receipt.getOperationKind()
                && request.getStrategy() == receipt.getStrategy()
                && request.getIdempotencyKey().equals(receipt.getIdempotencyKey())
                && request.getExpectedAliasRevision() == receipt.getBaseAliasRevision()
                && request.getActor().equals(receipt.getCreatedBy())
                && Objects.equals(request.getNotes(), receipt.getNotes())
                && Objects.equals(request.getTargeting(), receipt.getTargeting()),
                "Store returned a Rollout receipt inconsistent with the creation request");
        if (receipt.getRolloutRevision() == 1) {
            boolean canary = request.getStrategy() == RolloutStrategy.CANARY;
            int weight = canary
                    ? request.getCanaryWeightBps()
                    : request.getOperationKind() == RolloutOperationKind.RETIRE ? 0 : RolloutConstraints.FULL_WEIGHT_BPS;
            require(receipt.getPhase() == (canary ? RolloutPhase.IN_PROGRESS : RolloutPhase.COMPLETED)
                    && receipt.getTargetWeightBps() == weight, "Store returned an invalid initial Rollout state");
        }
        return receipt;
    }

    static ProcessRollout mutatedRollout(String rolloutId, long expectedRolloutRevision, RolloutPhase phase,
            int weightBps, ProcessRollout receipt) {
        if (receipt == null) {
            throw invalid("Store returned a Rollout receipt inconsistent with the mutation request");
        }
        require(rolloutId.equals(receipt.getId()) && receipt.getStrategy() == RolloutStrategy.CANARY
                && expectedRolloutRevision < Long.MAX_VALUE
                && receipt.getRolloutRevision() == expectedRolloutRevision + 1 && receipt.getPhase() == phase
                && receipt.getTargetWeightBps() == weightBps,
                "Store returned a Rollout receipt inconsistent with the mutation request");
        // A malformed receipt cannot establish whether the requested mutation committed.
        return receipt;
    }

    static void require(boolean condition, String message) {
        if (!condition) {
            throw invalid(message);
        }
    }

    private static DeploymentException invalid(String message) {
        return DeploymentException.of(DeploymentErrorCode.STORAGE_ERROR, message);
    }
}
