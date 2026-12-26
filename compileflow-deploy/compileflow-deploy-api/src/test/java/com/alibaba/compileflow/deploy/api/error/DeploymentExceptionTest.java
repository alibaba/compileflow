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
package com.alibaba.compileflow.deploy.api.error;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static java.util.Map.entry;
import com.alibaba.compileflow.engine.ProcessRef;
import org.junit.jupiter.api.Test;

class DeploymentExceptionTest {
    @Test
    void onlyMatchingPublicationFailuresCarryCallSiteDetailsAcrossCommitChanges() {
        var ref = ProcessRef.version("sales", "order", "v1");
        var child = ProcessRef.version("sales", "pricing", "v2");
        var failure = DeploymentException.fromRef(DeploymentErrorCode.DEPENDENCY_NOT_FOUND, "missing", ref);
        var copy =
                failure
            .withCallSite("price", child)
            .withCommitOutcome(DeploymentException.CommitOutcome.NOT_COMMITTED);
        assertThat(failure.getCallSiteId()).isNull();
        assertThat(failure.getDependency()).isNull();
        assertThat(copy.getCallSiteId()).isEqualTo("price");
        assertThat(copy.getDependency()).isEqualTo(child);
        assertThat(copy.getStackTrace()).containsExactly(failure.getStackTrace());
        assertThat(copy.toLogFields()).doesNotContainKeys("callSiteId", "dependency");
        assertThatThrownBy(() -> failure.withCallSite("price", ProcessRef.version("other", "pricing", "v2")))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> failure.withCallSite("price", null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> failure.withCallSite(" ", child)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> DeploymentException
            .of(DeploymentErrorCode.STORAGE_ERROR, "failed")
            .withCallSite("price", null))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void builderNormalizesContextAndExposesImmutableStructuredFields() {
        IllegalStateException cause = new IllegalStateException("store unavailable");
        DeploymentException failure = DeploymentException
            .builder(DeploymentErrorCode.STORAGE_ERROR, "publication failed", cause)
            .namespace(" tenant-a ")
            .code(" order.checkout ")
            .version(" v7 ")
            .alias(" stable ")
            .build();

        assertThat(failure.getErrorCode()).isEqualTo(DeploymentErrorCode.STORAGE_ERROR);
        assertThat(failure.getMessage()).isEqualTo("publication failed");
        assertThat(failure.getCause()).isSameAs(cause);
        assertThat(failure.getNamespace()).isEqualTo("tenant-a");
        assertThat(failure.getCode()).isEqualTo("order.checkout");
        assertThat(failure.getVersion()).isEqualTo("v7");
        assertThat(failure.getAlias()).isEqualTo("stable");
        assertThat(failure.toLogFields())
            .containsExactly(entry("errorCode", "STORAGE_ERROR"), entry("commitOutcome", "UNKNOWN"),
                    entry("namespace", "tenant-a"), entry("code", "order.checkout"), entry("version", "v7"),
                    entry("alias", "stable"));
        assertThatThrownBy(() -> failure.toLogFields().put("unexpected", "value"))
            .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void versionFactoriesPreserveExactIdentityAndOptionalCause() {
        ProcessRef.Version ref = ProcessRef.version("tenant-a", "order.checkout", "v7");
        RuntimeException cause = new RuntimeException("source unavailable");

        DeploymentException withoutCause =
                DeploymentException.fromRef(DeploymentErrorCode.VERSION_NOT_FOUND, "missing", ref);
        DeploymentException withCause =
                DeploymentException.fromRef(DeploymentErrorCode.VERSION_NOT_FOUND, "missing", ref, cause);

        assertThat(withoutCause.toLogFields())
            .containsExactly(entry("errorCode", "VERSION_NOT_FOUND"), entry("commitOutcome", "UNKNOWN"),
                    entry("namespace", "tenant-a"), entry("code", "order.checkout"), entry("version", "v7"));
        assertThat(withCause.getCause()).isSameAs(cause);
        assertThat(withCause.toLogFields()).isEqualTo(withoutCause.toLogFields());
    }

    @Test
    void nullVersionFactoriesProduceContextFreeFailures() {
        RuntimeException cause = new RuntimeException("lookup failed");

        DeploymentException withoutCause =
                DeploymentException.fromRef(DeploymentErrorCode.VERSION_NOT_FOUND, "missing", null);
        DeploymentException withCause =
                DeploymentException.fromRef(DeploymentErrorCode.VERSION_NOT_FOUND, "missing", null, cause);

        assertThat(withoutCause.toLogFields())
            .containsExactly(entry("errorCode", "VERSION_NOT_FOUND"), entry("commitOutcome", "UNKNOWN"));
        assertThat(withCause.getCause()).isSameAs(cause);
        assertThat(withCause.getNamespace()).isNull();
        assertThat(withCause.getCode()).isNull();
        assertThat(withCause.getVersion()).isNull();
        assertThat(withCause.getAlias()).isNull();
    }

    @Test
    void commitKnowledgePreservesOriginalFailureWithoutMutatingIt() {
        var original =
                DeploymentException.of(DeploymentErrorCode.STORAGE_ERROR, "failed", new IllegalStateException("cause"));
        var suppressed = new IllegalArgumentException("suppressed");
        original.addSuppressed(suppressed);
        var committed = original.withCommitOutcome(DeploymentException.CommitOutcome.COMMITTED);
        assertThat(original.getCommitOutcome()).isEqualTo(DeploymentException.CommitOutcome.UNKNOWN);
        assertThat(committed.getCommitOutcome()).isEqualTo(DeploymentException.CommitOutcome.COMMITTED);
        assertThat(committed.getCause()).isSameAs(original.getCause());
        assertThat(committed.getStackTrace()).containsExactly(original.getStackTrace());
        assertThat(committed.getSuppressed()).containsExactly(suppressed);
        assertThat(committed.toLogFields()).containsEntry("commitOutcome", "COMMITTED");
    }

    @Test
    void rejectsMissingErrorCodeAtEveryConstructionBoundary() {
        assertThatThrownBy(() -> DeploymentException.of(null, "invalid"))
            .isInstanceOf(NullPointerException.class)
            .hasMessage("errorCode");
        assertThatThrownBy(() -> DeploymentException.builder(null, "invalid"))
            .isInstanceOf(NullPointerException.class)
            .hasMessage("errorCode");
    }
}
