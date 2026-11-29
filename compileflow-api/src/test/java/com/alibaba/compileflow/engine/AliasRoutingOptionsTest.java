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
package com.alibaba.compileflow.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.Test;

class AliasRoutingOptionsTest {
    @Test
    void preservesOpaqueRoutingKey() {
        AliasRoutingOptions options = new AliasRoutingOptions(" customer-1 ");

        assertThat(options.routingKey()).isEqualTo(" customer-1 ");
    }

    @Test
    void rejectsInvalidRoutingKeys() {
        assertThatThrownBy(() -> new AliasRoutingOptions("route\uD800"))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("valid Unicode");
        assertThatThrownBy(() -> new AliasRoutingOptions("x".repeat(513)))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("512");
    }

    @Test
    void sharesEmptyDefaults() {
        assertThat(AliasRoutingOptions.defaults().isEmpty()).isTrue();
        assertThat(AliasRoutingOptions.defaults()).isSameAs(AliasRoutingOptions.defaults());
        assertThat(new AliasRoutingOptions("").isEmpty()).isTrue();
        assertThat(new AliasRoutingOptions("secret").toString()).doesNotContain("secret");
    }

    @Test
    void rejectsNullAttributeEntriesAsInvalidArguments() {
        Map<String, String> attributes = new LinkedHashMap<>();
        attributes.put("private-name", null);
        assertThatThrownBy(() -> new AliasRoutingOptions(null, attributes))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Alias routing attribute names and values must not be null");
        attributes.clear();
        attributes.put(null, "private-value");
        assertThatThrownBy(() -> new AliasRoutingOptions(null, attributes))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("Alias routing attribute names and values must not be null");
        assertThat(new AliasRoutingOptions(null, Map.of("region", "")).attributes()).containsEntry("region", "");
        assertThat(new AliasRoutingOptions(null, null).isEmpty()).isTrue();
    }

    @Test
    void rejectsDuplicateAttributeNamesUnderValueEquality() {
        Map<String, String> attributes = new IdentityHashMap<>();
        attributes.put(new String("region"), "east");
        attributes.put(new String("region"), "west");
        assertThat(attributes).hasSize(2);
        assertThatThrownBy(() -> new AliasRoutingOptions(null, attributes))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("Duplicate Alias routing attribute name");
    }

    @Test
    void acceptsAndCopiesExactlyThirtyTwoAttributes() {
        Map<String, String> source = new LinkedHashMap<>();
        for (int index = 0; index < 32; index++) {
            source.put("key" + index, "value");
        }

        AliasRoutingOptions options = new AliasRoutingOptions("cohort", source);

        assertThat(options.attributes()).hasSize(32).containsExactlyEntriesOf(source);
        source.put("extra", "value");
        assertThat(options.attributes()).hasSize(32).doesNotContainKey("extra");
    }

    @Test
    void rejectsAttributesGrowingPastTheLimitDuringCopy() throws Exception {
        CountDownLatch copyStarted = new CountDownLatch(1);
        CountDownLatch sourceGrown = new CountDownLatch(1);
        ConcurrentHashMap<String, String> source = new ConcurrentHashMap<>() {
            @Override
            public void forEach(BiConsumer<? super String, ? super String> action) {
                copyStarted.countDown();
                try {
                    assertThat(sourceGrown.await(5, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
                super.forEach(action);
            }
        };
        for (int index = 0; index < 32; index++) {
            source.put("key" + index, "value");
        }
        FutureTask<Void> growth = new FutureTask<>(() -> {
            try {
                assertThat(copyStarted.await(5, TimeUnit.SECONDS)).isTrue();
                source.put("extra", "value");
                return null;
            } finally {
                sourceGrown.countDown();
            }
        });
        Thread writer = new Thread(growth, "alias-attributes-growth");
        writer.setDaemon(true);
        writer.start();
        try {
            assertThatThrownBy(() -> new AliasRoutingOptions("cohort", source))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Alias routing attributes must not contain more than 32 entries");
            growth.get(5, TimeUnit.SECONDS);
            assertThat(source).hasSize(33).containsEntry("extra", "value");
        } finally {
            copyStarted.countDown();
            writer.interrupt();
            writer.join(5_000L);
            assertThat(writer.isAlive()).isFalse();
        }
    }

    @Test
    void aggregateBudgetIncludesTheRoutingKeyAndExactUtf8Bytes() {
        Map<String, String> attributes = new LinkedHashMap<>();
        String value = "😀".repeat(2_048);
        for (int index = 0; index < 3; index++) {
            attributes.put("k" + index, value);
        }
        attributes.put("k3", "x".repeat(2_048));
        assertThat(new AliasRoutingOptions("😀".repeat(512), attributes).attributes()).hasSize(4);
        attributes.put("k3", value);
        assertThatThrownBy(() -> new AliasRoutingOptions(null, attributes))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("32768 UTF-8 bytes");
        // Attribute names and values total 32,764 bytes, leaving exactly four bytes for the key.
        attributes.put("k3", "😀".repeat(2_045));
        assertThat(new AliasRoutingOptions("😀", attributes).attributes()).hasSize(4);
        assertThatThrownBy(() -> new AliasRoutingOptions("😀x", attributes))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("32768 UTF-8 bytes");
    }

    @Test
    void validatesCopiesAndRedactsTargetingAttributes() {
        Map<String, String> source = new LinkedHashMap<>();
        source.put("region", "private-value");

        AliasRoutingOptions options = new AliasRoutingOptions("cohort", source);
        source.clear();

        assertThat(options.attributes()).containsEntry("region", "private-value");
        assertThat(options.toString()).contains("region").doesNotContain("private-value").doesNotContain("cohort");
        assertThatThrownBy(() -> options.attributes().put("tier", "gold")).isInstanceOf(
                UnsupportedOperationException.class);
        assertThatThrownBy(() -> new AliasRoutingOptions(null, Map.of("__cf_secret", "value")))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("reserved");
    }
}
