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
package com.alibaba.compileflow.engine.spi.execution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.ProcessModelType;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ExecutionPolicySpiTest {
    private static final String SOURCE_DIGEST = "a".repeat(64);

    @Test
    void preservesV1InvocationKeyEncoding() {
        // Independent SHA-256 vector covers UTF-16 lengths, UTF-8 encoding and unpadded Base64 URL output.
        ActionExecutionContext action = new ActionExecutionContext("request:42", "commerce", "order.pay",
                ProcessModelType.TBBPM, SOURCE_DIGEST, "支付😀", 3L, 2);

        assertThat(action.getInvocationKey()).isEqualTo("cfai_MP3e-WH2zWu-ot6Qt2ZaL8dCdd1dkBL4veaFZpi7Qe8");
    }

    @Test
    void derivesAttemptsWithoutChangingTheInvocationOrThreadBinding() {
        ActionExecutionContext first = new ActionExecutionContext("request:42", "commerce", "order.pay",
                ProcessModelType.TBBPM, SOURCE_DIGEST, "支付😀", 3L, 1);

        try (ActionExecutionContext.Scope scope = ActionExecutionContext.open(first)) {
            assertThat(scope).isNotNull();
            ActionExecutionContext retry = first.withAttemptNumber(2);
            assertThat(ActionExecutionContext.current()).isSameAs(first);
            assertThat(first.getAttemptNumber()).isEqualTo(1);
            assertThat(retry.getAttemptNumber()).isEqualTo(2);
            assertThat(retry.getProcessInvocationId()).isEqualTo(first.getProcessInvocationId());
            assertThat(retry.getNamespace()).isEqualTo(first.getNamespace());
            assertThat(retry.getProcessCode()).isEqualTo(first.getProcessCode());
            assertThat(retry.getModelType()).isEqualTo(first.getModelType());
            assertThat(retry.getSourceDigest()).isEqualTo(first.getSourceDigest());
            assertThat(retry.getNodeId()).isEqualTo(first.getNodeId());
            assertThat(retry.getInvocationOrdinal()).isEqualTo(first.getInvocationOrdinal());
            assertThat(retry.getInvocationKey()).isEqualTo("cfai_MP3e-WH2zWu-ot6Qt2ZaL8dCdd1dkBL4veaFZpi7Qe8");
            assertThat(first.getInvocationKey()).isSameAs(retry.getInvocationKey());
            assertThatThrownBy(() -> retry.withAttemptNumber(0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("attemptNumber must be positive");
        }
        assertThat(ActionExecutionContext.currentOptional()).isEmpty();
    }

    @Test
    void sharesOneKeyWhenActionAndRetryFailureObserversReadItConcurrently() throws Exception {
        ActionExecutionContext action = new ActionExecutionContext("request:42", "commerce", "order.pay",
                ProcessModelType.TBBPM, SOURCE_DIGEST, "支付😀", 3L, 2);
        FailureContext failure = new FailureContext(action.withAttemptNumber(3), new IllegalStateException());
        int readers = 8;
        CyclicBarrier start = new CyclicBarrier(readers);
        ExecutorService pool = Executors.newFixedThreadPool(readers);
        try {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < readers; i++) {
                boolean observeFailure = i % 2 == 0;
                results.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return observeFailure ? failure.getInvocationKey() : action.getInvocationKey();
                }));
            }
            for (Future<String> result : results) {
                assertThat(result.get(10, TimeUnit.SECONDS))
                    .isEqualTo("cfai_MP3e-WH2zWu-ot6Qt2ZaL8dCdd1dkBL4veaFZpi7Qe8")
                    .isSameAs(action.getInvocationKey());
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void preservesLongestV1IdentityWhenFirstReadIsAfterScopeExit() {
        ActionExecutionContext action = new ActionExecutionContext("C".repeat(128), "A".repeat(128), "B".repeat(128),
                ProcessModelType.BPMN, "b".repeat(64), "😀".repeat(512), Long.MAX_VALUE, Integer.MAX_VALUE);
        try (ActionExecutionContext.Scope scope = ActionExecutionContext.open(action)) {
            assertThat(scope).isNotNull();
            assertThat(ActionExecutionContext.current()).isSameAs(action);
        }
        assertThat(ActionExecutionContext.currentOptional()).isEmpty();
        FailureContext failure = new FailureContext(action, new IllegalStateException());
        assertThat(failure.getInvocationKey()).isEqualTo("cfai_TPxra3u0VxtQzdaG5vUZY3zb4HOg_Vmo6OUcH2_RAlE");
        assertThat(failure.getInvocationKey()).isSameAs(action.getInvocationKey());
    }

    @Test
    void exposesValidatedImmutableFailureDetails() {
        IllegalStateException cause = new IllegalStateException("failed");
        ActionExecutionContext action = new ActionExecutionContext("process-1", "default", "order.process",
                ProcessModelType.TBBPM, SOURCE_DIGEST, "task", 3L, 2);
        FailureContext context = new FailureContext(action, cause);

        assertThat(action.getNamespace()).isEqualTo("default");
        assertThat(action.getProcessCode()).isEqualTo("order.process");
        assertThat(action.getModelType()).isEqualTo(ProcessModelType.TBBPM);
        assertThat(action.getSourceDigest()).isEqualTo(SOURCE_DIGEST);
        assertThat(context.getNodeId()).isEqualTo("task");
        assertThat(context.getInvocationKey()).startsWith("cfai_");
        assertThat(context.getActionExecution()).isSameAs(action);
        assertThat(context.getCause()).isSameAs(cause);
        assertThat(context.getAttemptCount()).isEqualTo(2);
        assertThat(context.toString()).contains("causeType=java.lang.IllegalStateException").doesNotContain("failed");
        assertThatThrownBy(() -> new ActionExecutionContext("process-1", "default", "order.process",
                ProcessModelType.TBBPM, SOURCE_DIGEST, " ", 1L, 1))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("nodeId");
        assertThatThrownBy(() -> new ActionExecutionContext("process-1", "default", "order.process",
                ProcessModelType.TBBPM, SOURCE_DIGEST, " task ", 1L, 1))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("nodeId must not contain surrounding whitespace");
        assertThatThrownBy(() -> new ActionExecutionContext("process-1", "default", "order.process",
                ProcessModelType.TBBPM, SOURCE_DIGEST, "task", 1L, 0))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("attemptNumber");
        assertThatThrownBy(() -> new ActionExecutionContext("process-1", "default", "order.process",
                ProcessModelType.TBBPM, "source-1", "task", 1L, 1))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("SHA-256");
    }

    @Test
    void localActionContextUsesTheCanonicalNamespace() {
        ActionExecutionContext action = new ActionExecutionContext("process-1", "default", "order.process",
                ProcessModelType.TBBPM, SOURCE_DIGEST, "task", 1L, 1);

        assertThat(action.getNamespace()).isEqualTo("default");
        assertThat(action.getInvocationKey()).startsWith("cfai_");
    }

    @Test
    void bindsAndRestoresNestedActionContexts() {
        ActionExecutionContext outer = new ActionExecutionContext("process-1", "default", "order.process",
                ProcessModelType.TBBPM, SOURCE_DIGEST, "outer", 1L, 1);
        ActionExecutionContext inner = new ActionExecutionContext("process-1", "default", "order.process",
                ProcessModelType.TBBPM, SOURCE_DIGEST, "inner", 1L, 1);

        assertThat(ActionExecutionContext.currentOptional()).isEmpty();
        try (ActionExecutionContext.Scope outerScope = ActionExecutionContext.open(outer)) {
            assertThat(outerScope).isNotNull();
            assertThat(ActionExecutionContext.current()).isSameAs(outer);
            try (ActionExecutionContext.Scope suspendedScope = ActionExecutionContext.suspend()) {
                assertThat(suspendedScope).isNotNull();
                assertThat(ActionExecutionContext.currentOptional()).isEmpty();
            }
            try (ActionExecutionContext.Scope innerScope = ActionExecutionContext.open(inner)) {
                assertThat(innerScope).isNotNull();
                assertThat(ActionExecutionContext.current()).isSameAs(inner);
            }
            assertThat(ActionExecutionContext.current()).isSameAs(outer);
        }
        assertThat(ActionExecutionContext.currentOptional()).isEmpty();
    }

    @Test
    void rejectsOutOfOrderScopesEvenWhenTheyBindTheSameContext() {
        ActionExecutionContext action = new ActionExecutionContext("process-1", "default", "order.process",
                ProcessModelType.TBBPM, SOURCE_DIGEST, "task", 1L, 1);
        try (ActionExecutionContext.Scope outer = ActionExecutionContext.open(action)) {
            try (ActionExecutionContext.Scope inner = ActionExecutionContext.open(action)) {
                assertThat(inner).isNotNull();
                assertThatThrownBy(outer::close).isInstanceOf(IllegalStateException.class).hasMessageContaining("LIFO");
                assertThat(ActionExecutionContext.current()).isSameAs(action);
            }
            assertThat(ActionExecutionContext.current()).isSameAs(action);
        }
        assertThat(ActionExecutionContext.currentOptional()).isEmpty();
    }

    @Test
    void rejectsOutOfOrderNestedSuspensions() {
        ActionExecutionContext action = new ActionExecutionContext("process-1", "default", "order.process",
                ProcessModelType.TBBPM, SOURCE_DIGEST, "task", 1L, 1);
        try (ActionExecutionContext.Scope bound = ActionExecutionContext.open(action)) {
            assertThat(bound).isNotNull();
            try (ActionExecutionContext.Scope outer = ActionExecutionContext.suspend()) {
                try (ActionExecutionContext.Scope inner = ActionExecutionContext.suspend()) {
                    assertThat(inner).isNotNull();
                    assertThatThrownBy(outer::close).isInstanceOf(IllegalStateException.class).hasMessageContaining(
                            "LIFO");
                    assertThat(ActionExecutionContext.currentOptional()).isEmpty();
                }
                assertThat(ActionExecutionContext.currentOptional()).isEmpty();
            }
            assertThat(ActionExecutionContext.current()).isSameAs(action);
        }
        assertThat(ActionExecutionContext.currentOptional()).isEmpty();
    }
}
