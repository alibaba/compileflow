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
package com.alibaba.compileflow.durable.mysql;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.spi.store.ClaimSelector;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.store.ExecutionRequirementRef;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessStopPolicy;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

class MySqlExecutionRequirementsTest {
    @Test
    void unsupportedTaggedPathsRejectBeforeJdbcWhileNoneClaimsNothing() {
        InvocationHandler rejectJdbc =
                (proxy, method, arguments) -> {
            throw new AssertionError("Unsupported requirement must not access JDBC: " + method.getName());
        };
        DataSource source = (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(),
                new Class<?>[] {DataSource.class}, rejectJdbc);
        var store = new MySqlDurableStore(source);
        var ref = new ExecutionRequirementRef("a".repeat(64));
        var exact = ClaimSelector.registered(Set.of(ref));
        UUID process = UUID.randomUUID();
        var command = new DurableStore.NewRun(ProcessRunId.random(),
                new DurableStore.RunProcess(process, "default", "test", null), Set.of(process),
                new DurableStore.Envelope(new byte[] {1}), null, ProcessStopPolicy.waitConfirmed(), Optional.of(ref));
        assertThat(store.supportsExecutionRequirements()).isFalse();
        assertThatThrownBy(() -> store.start(command)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> store.claimRun(new DurableStore.RunClaimRequest("r", Duration.ofSeconds(5), exact)))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> store.claimEffect(
                new DurableStore.EffectClaimRequest("r", DurableStore.EffectOperation.RECONCILE, Duration.ofSeconds(5),
                        exact)))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> store.claimOutbox(
                new DurableStore.OutboxClaimRequest("r", Duration.ofSeconds(5), exact)))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThat(store.claimRun(new DurableStore.RunClaimRequest("r", Duration.ofSeconds(5), ClaimSelector.none())))
            .isEmpty();
        assertThat(store.claimEffect(
                new DurableStore.EffectClaimRequest("r", DurableStore.EffectOperation.DISPATCH, Duration.ofSeconds(5),
                        ClaimSelector.none())))
            .isEmpty();
        assertThat(store.claimOutbox(
                new DurableStore.OutboxClaimRequest("r", Duration.ofSeconds(5), ClaimSelector.none())))
            .isEmpty();
    }
}
