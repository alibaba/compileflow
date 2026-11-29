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
import com.alibaba.compileflow.durable.api.control.ExecutionHoldPolicy;
import com.alibaba.compileflow.durable.api.control.ExternalControlRef;
import com.alibaba.compileflow.durable.api.control.RunHoldCommand;
import com.alibaba.compileflow.durable.api.control.RunHoldRef;
import com.alibaba.compileflow.durable.api.audit.AuditPrincipal;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessStopPolicy;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;

class MySqlRunHoldsTest {
    @Test
    void originalHoldPolicyAndPortRejectBeforeAnyJdbcAccess() {
        InvocationHandler rejectJdbc =
                (proxy, method, args) -> {
            throw new AssertionError("Unsupported hold must not access JDBC");
        };
        DataSource source = (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(),
                new Class<?>[] {DataSource.class}, rejectJdbc);
        var store = new MySqlDurableStore(source);
        UUID process = UUID.randomUUID();
        var run = ProcessRunId.random();
        var command = new DurableStore.NewRun(run, new DurableStore.RunProcess(process, "default", "test", null),
                Set.of(process), new DurableStore.Envelope(new byte[] {1}), null, ProcessStopPolicy.waitConfirmed(),
                Optional.empty(), Optional.of(new ExecutionHoldPolicy("domain", 2)));
        var hold = new RunHoldRef(run, "domain", new ExternalControlRef("scope", "cause"));
        var add = new RunHoldCommand(hold, hold.cause(), RunHoldCommand.Operation.ADD, "sha256:" + "1".repeat(64),
                new AuditPrincipal("actor"), "reason");
        assertThat(store.supportsExecutionHolds()).isFalse();
        assertThatThrownBy(() -> store.start(command)).isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> store.changeExecutionHold("domain", add)).isInstanceOf(
                UnsupportedOperationException.class);
        assertThatThrownBy(() -> store.findExecutionHoldResult("domain", hold, hold.cause()))
            .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> store.executionHoldState("domain", run)).isInstanceOf(
                UnsupportedOperationException.class);
    }
}
