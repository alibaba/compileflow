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
package com.alibaba.compileflow.engine.spi.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.ProcessRef;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class AliasTargetingTest {
    @Test
    void validatesCopiesAndRedactsConfiguration() {
        Map<String, String> source = new LinkedHashMap<>();
        source.put("tenant-group", "private-value");

        AliasTargeting targeting = new AliasTargeting("enterprise-cohort", source);
        source.clear();

        assertThat(targeting.parameters()).containsEntry("tenant-group", "private-value");
        assertThat(targeting.toString()).contains("tenant-group").doesNotContain("private-value");
        assertThatThrownBy(() -> targeting.parameters().put("other", "value"))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> new AliasTargeting("EnterpriseCohort"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("lowercase kebab-case");
    }

    @Test
    void rejectsDuplicateParameterNamesUnderValueEquality() {
        Map<String, String> parameters = new IdentityHashMap<>();
        parameters.put(new String("cohort"), "a");
        parameters.put(new String("cohort"), "b");
        assertThat(parameters).hasSize(2);
        assertThatThrownBy(() -> new AliasTargeting("enterprise-cohort", parameters))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Duplicate Alias targeting parameter name");
    }

    @Test
    void aggregateBudgetCountsNamesAndValuesAsUtf8Bytes() {
        Map<String, String> parameters = new LinkedHashMap<>();
        for (int index = 0; index < 3; index++) {
            parameters.put("k" + index, "😀".repeat(2_048));
        }
        parameters.put("k3", "😀".repeat(2_046));
        assertThat(new AliasTargeting("enterprise-cohort", parameters).parameters()).hasSize(4);
        parameters.put("k3", "😀".repeat(2_046) + "x");
        assertThatThrownBy(() -> new AliasTargeting("enterprise-cohort", parameters))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("32768 UTF-8 bytes");
    }

    @Test
    void rejectsConcurrentGrowthAfterTheParameterSizeObservation() throws InterruptedException {
        Map<String, String> boundary = new LinkedHashMap<>();
        for (int index = 0; index < 32; index++) {
            boundary.put("key-" + index, "value");
        }
        assertThat(new AliasTargeting("enterprise-cohort", boundary).parameters()).hasSize(32);

        ConcurrentGrowthParameters parameters = new ConcurrentGrowthParameters();
        parameters.putAll(boundary);
        AtomicReference<Throwable> writerFailure = new AtomicReference<>();
        Thread writer = new Thread(() -> {
            try {
                await(parameters.sizeObserved);
                parameters.put("inserted-after-size-observation", "value");
            } catch (Throwable failure) {
                writerFailure.set(failure);
            } finally {
                parameters.insertionComplete.countDown();
            }
        }, "alias-targeting-concurrent-growth");
        writer.setDaemon(true);
        writer.start();
        try {
            assertThatThrownBy(() -> new AliasTargeting("enterprise-cohort", parameters))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not contain more than 32 entries");
        } finally {
            parameters.sizeObserved.countDown();
            writer.join(10_000L);
            assertThat(writer.isAlive()).as("parameter writer terminated").isFalse();
            assertThat(writerFailure.get()).as("parameter writer failure").isNull();
            assertThat(parameters.observedSize).isEqualTo(32);
            assertThat(parameters.mappingCount()).isEqualTo(33L);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out coordinating concurrent parameter growth");
            }
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            throw new AssertionError(failure);
        }
    }

    private static final class ConcurrentGrowthParameters extends ConcurrentHashMap<String, String> {
        private static final long serialVersionUID = 1L;
        private final transient CountDownLatch sizeObserved = new CountDownLatch(1);
        private final transient CountDownLatch insertionComplete = new CountDownLatch(1);
        private volatile int observedSize;

        @Override
        public int size() {
            int observed = super.size();
            observedSize = observed;
            sizeObserved.countDown();
            await(insertionComplete);
            return observed;
        }
    }

    @Test
    void requiresTargetingOnlyOnCandidateRoutes() {
        var alias = ProcessRef.alias("default", "order", "prod");

        assertThatThrownBy(() -> new ProcessAliasRoute(alias, ProcessRef.version("default", "order", "v1"), null, 0,
                new AliasTargeting("enterprise-cohort"), 1L))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("without a candidateVersion");
    }
}
