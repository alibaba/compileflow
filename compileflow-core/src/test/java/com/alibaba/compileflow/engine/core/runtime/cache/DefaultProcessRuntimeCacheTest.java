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
package com.alibaba.compileflow.engine.core.runtime.cache;

import static com.alibaba.compileflow.engine.core.runtime.RuntimeTestFixtures.bindingKey;
import static com.alibaba.compileflow.engine.core.runtime.RuntimeTestFixtures.inline;
import static com.alibaba.compileflow.engine.core.runtime.RuntimeTestFixtures.resolved;
import static com.alibaba.compileflow.engine.core.runtime.RuntimeTestFixtures.runtimeIdentity;
import static com.alibaba.compileflow.engine.core.runtime.RuntimeTestFixtures.versioned;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.engine.CompileFlowException;
import com.alibaba.compileflow.engine.ErrorCode;
import com.alibaba.compileflow.engine.core.runtime.NoOpProcessRuntime;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntime;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeEntry;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeRequest;
import com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeIdentity;
import com.alibaba.compileflow.engine.core.runtime.cache.ProcessRuntimeCache.Installation;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class DefaultProcessRuntimeCacheTest {
    private static final ProcessRuntime TEST_RUNTIME = NoOpProcessRuntime.INSTANCE;

    @Test
    void batchInstallIsIdempotentForTheSameRuntimeIdentity() {
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(2048);
        ProcessRuntimeRequest source = versioned("default", "order.checkout", "7", "<process/>");
        ProcessRuntimeIdentity runtimeIdentity = runtimeIdentity(source, getClass().getClassLoader());
        ProcessRuntimeEntry first = new ProcessRuntimeEntry(TEST_RUNTIME, runtimeIdentity);
        ProcessRuntimeEntry equalButNotCurrent = new ProcessRuntimeEntry(TEST_RUNTIME, runtimeIdentity);
        String key = bindingKey(source);

        assertThat(cache.installAndRetainBatch(List.of(new Installation(key, first)), "test-owner"))
            .isEqualTo(ProcessRuntimeCache.InstallResult.INSTALLED);
        assertThat(cache.installAndRetainBatch(List.of(new Installation(key, equalButNotCurrent)), "test-owner"))
            .isEqualTo(ProcessRuntimeCache.InstallResult.ALREADY_INSTALLED);
        assertThat(cache.getIfPresent(key)).isSameAs(first);
        assertThat(cache.installAndRetainBatch(List.of(new Installation(key, equalButNotCurrent)), "other-owner"))
            .isEqualTo(ProcessRuntimeCache.InstallResult.ALREADY_INSTALLED);
        assertThat(cache.release(key, "test-owner")).isEqualTo(ProcessRuntimeCache.ReleaseResult.RETAINED);
        assertThat(cache.getIfPresent(key)).isSameAs(first);
        assertThat(cache.release(key, "other-owner")).isEqualTo(ProcessRuntimeCache.ReleaseResult.INVALIDATED);
    }

    @Test
    void cacheExactCanonicalizesWithoutCreatingABinding() {
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(2048);
        ClassLoader classLoader = getClass().getClassLoader();
        ProcessRuntimeRequest source = inline("order.checkout", "<process/>");
        ProcessRuntimeIdentity identity = runtimeIdentity(source, classLoader);
        ProcessRuntimeEntry first = new ProcessRuntimeEntry(TEST_RUNTIME, identity);
        ProcessRuntimeEntry duplicate = new ProcessRuntimeEntry(TEST_RUNTIME, identity);

        assertThat(cache.cacheExact(first)).isSameAs(first);
        assertThat(cache.cacheExact(duplicate)).isSameAs(first);

        assertThat(cache.getIfPresent(bindingKey(source))).isNull();
        assertThat(cache.getIfPresent(identity)).isSameAs(first);
        assertThat(cache.size()).isOne();
    }

    @Test
    void rejectsRebindingOneVersionToDifferentContent() {
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(2048);
        ClassLoader classLoader = getClass().getClassLoader();
        ProcessRuntimeRequest firstSource = versioned("default", "order.checkout", "7", "<process id='first'/>");
        ProcessRuntimeRequest secondSource = versioned("default", "order.checkout", "7", "<process id='second'/>");
        ProcessRuntimeIdentity firstIdentity = runtimeIdentity(firstSource, classLoader);
        ProcessRuntimeIdentity secondIdentity = runtimeIdentity(secondSource, classLoader);
        ProcessRuntimeEntry first = new ProcessRuntimeEntry(TEST_RUNTIME, firstIdentity);
        ProcessRuntimeEntry second = new ProcessRuntimeEntry(TEST_RUNTIME, secondIdentity);
        String key = bindingKey(firstSource);

        assertThat(cache.installAndRetainBatch(List.of(new Installation(key, first)), "test-owner"))
            .isEqualTo(ProcessRuntimeCache.InstallResult.INSTALLED);
        assertThat(cache.installAndRetainBatch(List.of(new Installation(key, second)), "test-owner"))
            .isEqualTo(ProcessRuntimeCache.InstallResult.VERSION_CONFLICT);

        assertThat(cache.getIfPresent(key)).isSameAs(first);
        assertThat(cache.getIfPresent(firstIdentity)).isSameAs(first);
        assertThat(cache.getIfPresent(secondIdentity)).isNull();
    }

    @Test
    void lastOwnerReleaseRemovesTheLocalBinding() {
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(2048);
        ClassLoader classLoader = getClass().getClassLoader();
        ProcessRuntimeRequest firstSource = versioned("default", "order.checkout", "7", "<process id='first'/>");
        ProcessRuntimeRequest changedSource = versioned("default", "order.checkout", "7", "<process id='changed'/>");
        ProcessRuntimeIdentity firstIdentity = runtimeIdentity(firstSource, classLoader);
        ProcessRuntimeIdentity changedIdentity = runtimeIdentity(changedSource, classLoader);
        ProcessRuntimeEntry first = new ProcessRuntimeEntry(TEST_RUNTIME, firstIdentity);
        ProcessRuntimeEntry changed = new ProcessRuntimeEntry(TEST_RUNTIME, changedIdentity);
        String key = bindingKey(firstSource);

        assertThat(cache.installAndRetainBatch(List.of(new Installation(key, first)), "test-owner"))
            .isEqualTo(ProcessRuntimeCache.InstallResult.INSTALLED);

        assertThat(cache.release(key, "test-owner")).isEqualTo(ProcessRuntimeCache.ReleaseResult.INVALIDATED);

        assertThat(cache.getIfPresent(key)).isNull();
        assertThat(cache.getIfPresent(firstIdentity)).isNull();
        assertThat(cache.conflictsWithImmutableBinding(key, firstIdentity)).isFalse();
        assertThat(cache.conflictsWithImmutableBinding(key, changedIdentity)).isFalse();
        assertThat(cache.installAndRetainBatch(List.of(new Installation(key, changed)), "test-owner"))
            .isEqualTo(ProcessRuntimeCache.InstallResult.INSTALLED);
    }

    @Test
    void exactRuntimeCanBeEvictedToInstallARetainedBinding() {
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(1);
        ClassLoader classLoader = getClass().getClassLoader();
        ProcessRuntimeRequest firstSource = inline("order.checkout", "<process id='first'/>");
        ProcessRuntimeRequest otherSource = versioned("default", "invoice.create", "1", "<process id='other'/>");
        ProcessRuntimeIdentity firstIdentity = runtimeIdentity(firstSource, classLoader);
        ProcessRuntimeIdentity otherIdentity = runtimeIdentity(otherSource, classLoader);
        ProcessRuntimeEntry first = new ProcessRuntimeEntry(TEST_RUNTIME, firstIdentity);
        ProcessRuntimeEntry other = new ProcessRuntimeEntry(TEST_RUNTIME, otherIdentity);

        assertThat(cache.cacheExact(first)).isSameAs(first);
        assertThat(cache.installAndRetainBatch(List.of(new Installation(bindingKey(otherSource), other)), "test-owner"))
            .isEqualTo(ProcessRuntimeCache.InstallResult.INSTALLED);

        assertThat(cache.getIfPresent(firstIdentity)).isNull();
        assertThat(cache.getIfPresent(bindingKey(firstSource))).isNull();
        assertThat(cache.bindingCount()).isEqualTo(1);
    }

    @Test
    void batchPromotionProtectsCachedCandidatesAndEvictsOnlyUnboundRuntimes() {
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(3);
        ClassLoader loader = getClass().getClassLoader();
        ProcessRuntimeEntry first =
                new ProcessRuntimeEntry(TEST_RUNTIME, runtimeIdentity(inline("first", "<process/>"), loader));
        ProcessRuntimeEntry second =
                new ProcessRuntimeEntry(TEST_RUNTIME, runtimeIdentity(inline("second", "<process/>"), loader));
        ProcessRuntimeEntry third =
                new ProcessRuntimeEntry(TEST_RUNTIME, runtimeIdentity(inline("third", "<process/>"), loader));
        ProcessRuntimeEntry fourth =
                new ProcessRuntimeEntry(TEST_RUNTIME, runtimeIdentity(inline("fourth", "<process/>"), loader));
        cache.cacheExact(first);
        cache.cacheExact(second);
        cache.cacheExact(third);

        cache.installAndRetainBatch(List.of(new Installation("a", first), new Installation("b", first),
                        new Installation("c", fourth)), "owner");
        assertThat(cache.size()).isEqualTo(3);
        assertThat(cache.getIfPresent(first.getRuntimeIdentity())).isSameAs(first);
        assertThat(cache.getIfPresent(second.getRuntimeIdentity())).isNull();
        assertThat(cache.getIfPresent(third.getRuntimeIdentity())).isSameAs(third);
        assertThat(cache.getIfPresent("c")).isSameAs(fourth);

        cache.release("a", "owner");
        cache.cacheExact(second);
        assertThat(cache.getIfPresent("b")).isSameAs(first);
        assertThat(cache.getIfPresent(third.getRuntimeIdentity())).isNull();
        cache.invalidateAll();
        assertThat(cache.bindingCount()).isZero();
        assertThat(cache.size()).isZero();
        assertThat(cache.cacheExact(first)).isSameAs(first);
    }

    @Test
    void rejectsRebindingOneVersionToAnotherRuntimeIdentity() {
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(2048);
        ProcessRuntimeRequest source = versioned("default", "order.checkout", "7", "<process/>");
        ProcessRuntimeIdentity.PipelineIdentity pipeline = ProcessRuntimeIdentity.newPipelineIdentity();
        ClassLoader classLoader = getClass().getClassLoader();
        ProcessRuntimeIdentity firstIdentity = runtimeIdentity(resolved(source), pipeline, classLoader);
        ProcessRuntimeEntry first = new ProcessRuntimeEntry(TEST_RUNTIME, firstIdentity);
        String key = bindingKey(source);

        assertThat(cache.installAndRetainBatch(List.of(new Installation(key, first)), "test-owner"))
            .isEqualTo(ProcessRuntimeCache.InstallResult.INSTALLED);

        List<ProcessRuntimeIdentity> otherIdentities = List.of(runtimeIdentity(resolved(source),
                        ProcessRuntimeIdentity.newPipelineIdentity(), classLoader),
                runtimeIdentity(resolved(source), pipeline, new ClassLoader(classLoader) {
                }));
        for (ProcessRuntimeIdentity otherIdentity : otherIdentities) {
            ProcessRuntimeEntry other = new ProcessRuntimeEntry(TEST_RUNTIME, otherIdentity);
            assertThat(cache.conflictsWithImmutableBinding(key, otherIdentity)).isTrue();
            assertThat(cache.installAndRetainBatch(List.of(new Installation(key, other)), "test-owner"))
                .isEqualTo(ProcessRuntimeCache.InstallResult.VERSION_CONFLICT);
            assertThat(cache.getIfPresent(key)).isSameAs(first);
            assertThat(cache.getIfPresent(otherIdentity)).isNull();
        }
    }

    @Test
    void bindingsRemainBoundedDuringVersionChurn() {
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(2048);
        ProcessRuntimeRequest source = versioned("default", "order.checkout", "7", "<process/>");
        ProcessRuntimeIdentity identity = runtimeIdentity(source, getClass().getClassLoader());
        ProcessRuntimeEntry runtime = new ProcessRuntimeEntry(TEST_RUNTIME, identity);

        for (int version = 0; version < 100_000; version++) {
            String bindingKey = "default#order.checkout#" + version;
            assertThat(cache.installAndRetainBatch(List.of(new Installation(bindingKey, runtime)), "test-owner"))
                .isEqualTo(ProcessRuntimeCache.InstallResult.INSTALLED);
            assertThat(cache.release(bindingKey, "test-owner")).isEqualTo(ProcessRuntimeCache.ReleaseResult.INVALIDATED);
        }

        assertThat(cache.bindingCount()).isZero();
        assertThat(cache.size()).isZero();
    }

    @Test
    void retainedRuntimeExhaustsResidentCapacityUntilReleased() {
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(1);
        ClassLoader classLoader = getClass().getClassLoader();
        ProcessRuntimeRequest retainedSource = versioned("default", "order.checkout", "7", "<process id='retained'/>");
        ProcessRuntimeRequest otherSource = versioned("default", "invoice.create", "1", "<process id='other'/>");
        ProcessRuntimeIdentity retainedIdentity = runtimeIdentity(retainedSource, classLoader);
        ProcessRuntimeIdentity otherIdentity = runtimeIdentity(otherSource, classLoader);
        ProcessRuntimeEntry retained = new ProcessRuntimeEntry(TEST_RUNTIME, retainedIdentity);
        ProcessRuntimeEntry other = new ProcessRuntimeEntry(TEST_RUNTIME, otherIdentity);
        String retainedKey = bindingKey(retainedSource);

        assertThat(cache.installAndRetainBatch(List.of(new Installation(retainedKey, retained)), "test-owner"))
            .isEqualTo(ProcessRuntimeCache.InstallResult.INSTALLED);
        assertThatThrownBy(() -> cache.installAndRetainBatch(List.of(new Installation(bindingKey(otherSource), other)),
                "test-owner"))
            .isInstanceOfSatisfying(CompileFlowException.class, failure -> {
                assertThat(failure.getErrorCode()).isEqualTo(ErrorCode.CF_RUNTIME_001);
                assertThat(failure.getContext()).containsEntry("cause", "CAPACITY").containsEntry("maxResidentRuntimes",
                        1);
            });

        assertThat(cache.getIfPresent(retainedKey)).isSameAs(retained);
        assertThat(cache.getIfPresent(retainedIdentity)).isSameAs(retained);
        assertThat(cache.getIfPresent(otherIdentity)).isNull();
        assertThat(cache.size()).isEqualTo(1);

        assertThat(cache.release(retainedKey, "test-owner")).isEqualTo(ProcessRuntimeCache.ReleaseResult.INVALIDATED);
        assertThat(cache.installAndRetainBatch(List.of(new Installation(bindingKey(otherSource), other)), "test-owner"))
            .isEqualTo(ProcessRuntimeCache.InstallResult.INSTALLED);

        assertThat(cache.getIfPresent(retainedKey)).isNull();
        assertThat(cache.getIfPresent(retainedIdentity)).isNull();
        assertThat(cache.getIfPresent(otherIdentity)).isSameAs(other);
        assertThat(cache.size()).isEqualTo(1);
    }

    @Test
    void retainReportsAnAbsentBinding() {
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(2048);

        assertThat(cache.retain("default#missing", "test-owner")).isFalse();
    }

    @Test
    void ownerReleaseKeepsRuntimeUntilTheLastOwnerReleasesIt() {
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(2048);
        ProcessRuntimeRequest source = versioned("default", "order.checkout", "7", "<process/>");
        ProcessRuntimeIdentity identity = runtimeIdentity(source, getClass().getClassLoader());
        ProcessRuntimeEntry runtime = new ProcessRuntimeEntry(TEST_RUNTIME, identity);
        String key = bindingKey(source);
        assertThat(cache.installAndRetainBatch(List.of(new Installation(key, runtime)), "admin"))
            .isEqualTo(ProcessRuntimeCache.InstallResult.INSTALLED);

        assertThat(cache.retain(key, "published-alias")).isTrue();

        assertThat(cache.release(key, "published-alias")).isEqualTo(ProcessRuntimeCache.ReleaseResult.RETAINED);
        assertThat(cache.getIfPresent(key)).isSameAs(runtime);
        assertThat(cache.release(key, "published-alias")).isEqualTo(ProcessRuntimeCache.ReleaseResult.NOT_RETAINED);
        assertThat(cache.getIfPresent(key)).isSameAs(runtime);

        assertThat(cache.release(key, "admin")).isEqualTo(ProcessRuntimeCache.ReleaseResult.INVALIDATED);
        assertThat(cache.getIfPresent(key)).isNull();
        assertThat(cache.getIfPresent(identity)).isNull();
    }

    @Test
    void oneOwnerRetainIsIdempotent() {
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(2048);
        ProcessRuntimeRequest source = versioned("default", "order.checkout", "7", "<process/>");
        ProcessRuntimeIdentity identity = runtimeIdentity(source, getClass().getClassLoader());
        ProcessRuntimeEntry runtime = new ProcessRuntimeEntry(TEST_RUNTIME, identity);
        String key = bindingKey(source);
        assertThat(cache.installAndRetainBatch(List.of(new Installation(key, runtime)), "published-alias"))
            .isEqualTo(ProcessRuntimeCache.InstallResult.INSTALLED);

        assertThat(cache.retain(key, "published-alias")).isTrue();
        assertThat(cache.retain(key, "published-alias")).isTrue();

        assertThat(cache.release(key, "published-alias")).isEqualTo(ProcessRuntimeCache.ReleaseResult.INVALIDATED);
        assertThat(cache.getIfPresent(key)).isNull();
    }

    @Test
    void sharedRuntimeSurvivesOwnerReleaseOfOneBinding() {
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(2048);
        ProcessRuntimeRequest firstSource = versioned("first", "order.checkout", "7", "<process/>");
        ProcessRuntimeRequest secondSource = versioned("second", "order.checkout", "7", "<process/>");
        ProcessRuntimeIdentity runtimeIdentity = runtimeIdentity(firstSource, getClass().getClassLoader());
        ProcessRuntimeEntry runtime = new ProcessRuntimeEntry(TEST_RUNTIME, runtimeIdentity);
        String firstKey = bindingKey(firstSource);
        String secondKey = bindingKey(secondSource);

        assertThat(cache.installAndRetainBatch(List.of(new Installation(firstKey, runtime)), "test-owner"))
            .isEqualTo(ProcessRuntimeCache.InstallResult.INSTALLED);
        assertThat(cache.installAndRetainBatch(List.of(new Installation(secondKey, runtime)), "test-owner"))
            .isEqualTo(ProcessRuntimeCache.InstallResult.INSTALLED);

        assertThat(cache.release(firstKey, "test-owner")).isEqualTo(ProcessRuntimeCache.ReleaseResult.INVALIDATED);
        assertThat(cache.getIfPresent(firstKey)).isNull();
        assertThat(cache.getIfPresent(secondKey)).isSameAs(runtime);
        assertThat(cache.getIfPresent(runtimeIdentity)).isSameAs(runtime);

        assertThat(cache.release(secondKey, "test-owner")).isEqualTo(ProcessRuntimeCache.ReleaseResult.INVALIDATED);
        assertThat(cache.getIfPresent(runtimeIdentity)).isNull();
        assertThat(cache.size()).isZero();
    }

    @Test
    void batchConflictDoesNotInstallOrRetainAnyEarlierItem() {
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(2048);
        ClassLoader classLoader = getClass().getClassLoader();
        ProcessRuntimeRequest newSource = versioned("default", "invoice.create", "1", "<process/>");
        ProcessRuntimeRequest installedSource = versioned("default", "order.checkout", "7", "<process id='installed'/>");
        ProcessRuntimeRequest conflictingSource = versioned("default", "order.checkout", "7", "<process id='changed'/>");
        ProcessRuntimeEntry newRuntime = new ProcessRuntimeEntry(TEST_RUNTIME, runtimeIdentity(newSource, classLoader));
        ProcessRuntimeEntry installedRuntime =
                new ProcessRuntimeEntry(TEST_RUNTIME, runtimeIdentity(installedSource, classLoader));
        ProcessRuntimeEntry conflictingRuntime =
                new ProcessRuntimeEntry(TEST_RUNTIME, runtimeIdentity(conflictingSource, classLoader));

        assertThat(cache.installAndRetainBatch(List.of(new Installation(bindingKey(installedSource), installedRuntime)),
                "installed-owner"))
            .isEqualTo(ProcessRuntimeCache.InstallResult.INSTALLED);

        assertThat(cache.installAndRetainBatch(List.of(new Installation(bindingKey(newSource), newRuntime),
                        new Installation(bindingKey(conflictingSource), conflictingRuntime)), "batch-owner"))
            .isEqualTo(ProcessRuntimeCache.InstallResult.VERSION_CONFLICT);

        assertThat(cache.getIfPresent(bindingKey(newSource))).isNull();
        assertThat(cache.getIfPresent(newRuntime.getRuntimeIdentity())).isNull();
        assertThat(cache.release(bindingKey(newSource), "batch-owner"))
            .isEqualTo(ProcessRuntimeCache.ReleaseResult.NOT_RETAINED);
        assertThat(cache.getIfPresent(bindingKey(installedSource))).isSameAs(installedRuntime);
    }

    @Test
    void batchRejectsResidentCapacityAtomically() {
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(1);
        ClassLoader classLoader = getClass().getClassLoader();
        ProcessRuntimeRequest firstSource = versioned("default", "order.checkout", "1", "<process/>");
        ProcessRuntimeRequest secondSource = versioned("default", "invoice.create", "1", "<process/>");
        ProcessRuntimeEntry first = new ProcessRuntimeEntry(TEST_RUNTIME, runtimeIdentity(firstSource, classLoader));
        ProcessRuntimeEntry second = new ProcessRuntimeEntry(TEST_RUNTIME, runtimeIdentity(secondSource, classLoader));

        List<Installation> batch = List.of(new Installation(bindingKey(firstSource), first),
                new Installation(bindingKey(secondSource), second));

        assertThatThrownBy(() -> cache.installAndRetainBatch(batch, "batch-owner"))
            .isInstanceOfSatisfying(CompileFlowException.class, failure -> assertThat(failure.getContext())
                .containsEntry("cause", "CAPACITY"));

        assertThat(cache.getIfPresent(bindingKey(firstSource))).isNull();
        assertThat(cache.getIfPresent(bindingKey(secondSource))).isNull();
        assertThat(cache.release(bindingKey(firstSource), "batch-owner"))
            .isEqualTo(ProcessRuntimeCache.ReleaseResult.NOT_RETAINED);
        assertThat(cache.release(bindingKey(secondSource), "batch-owner"))
            .isEqualTo(ProcessRuntimeCache.ReleaseResult.NOT_RETAINED);
        assertThat(cache.size()).isZero();
    }

    @Test
    void lockFreeReadsRemainSafeDuringOwnerReleaseAndReinstallation() throws Exception {
        DefaultProcessRuntimeCache cache = new DefaultProcessRuntimeCache(2048);
        ProcessRuntimeRequest source = versioned("default", "order.checkout", "7", "<process/>");
        ProcessRuntimeIdentity identity = runtimeIdentity(source, getClass().getClassLoader());
        ProcessRuntimeEntry runtime = new ProcessRuntimeEntry(TEST_RUNTIME, identity);
        String key = bindingKey(source);
        assertThat(cache.installAndRetainBatch(List.of(new Installation(key, runtime)), "test-owner"))
            .isEqualTo(ProcessRuntimeCache.InstallResult.INSTALLED);

        ExecutorService executor = Executors.newFixedThreadPool(9);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> tasks = new ArrayList<>();
        try {
            for (int reader = 0; reader < 8; reader++) {
                tasks.add(executor.submit(() -> {
                    start.await();
                    for (int iteration = 0; iteration < 10_000; iteration++) {
                        ProcessRuntimeEntry byBinding = cache.getIfPresent(key);
                        ProcessRuntimeEntry byIdentity = cache.getIfPresent(identity);
                        assertThat(byBinding).isIn(runtime, null);
                        assertThat(byIdentity).isIn(runtime, null);
                    }
                    return null;
                }));
            }
            tasks.add(executor.submit(() -> {
                start.await();
                for (int iteration = 0; iteration < 1_000; iteration++) {
                    assertThat(cache.release(key, "test-owner")).isEqualTo(
                            ProcessRuntimeCache.ReleaseResult.INVALIDATED);
                    assertThat(cache.installAndRetainBatch(List.of(new Installation(key, runtime)), "test-owner"))
                        .isEqualTo(ProcessRuntimeCache.InstallResult.INSTALLED);
                }
                return null;
            }));

            start.countDown();
            for (Future<?> task : tasks) {
                task.get(20, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(5, TimeUnit.SECONDS)).isTrue();
        }
    }
}
