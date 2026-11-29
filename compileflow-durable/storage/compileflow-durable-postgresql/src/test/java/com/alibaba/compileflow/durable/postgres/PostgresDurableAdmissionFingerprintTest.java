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
package com.alibaba.compileflow.durable.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import com.alibaba.compileflow.durable.api.DurableProcessEngine;
import com.alibaba.compileflow.durable.api.control.ExecutionHoldPolicy;
import com.alibaba.compileflow.durable.api.run.ProcessRunId;
import com.alibaba.compileflow.durable.api.run.ProcessStopPolicy;
import com.alibaba.compileflow.durable.spi.admission.DurableAdmissionSupport;
import com.alibaba.compileflow.durable.spi.store.DurableStore;
import com.alibaba.compileflow.durable.spi.store.ExecutionRequirementRef;
import com.alibaba.compileflow.engine.ProcessDefinition;
import com.alibaba.compileflow.engine.ProcessModelType;
import com.alibaba.compileflow.engine.ProcessRef;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Prepared binding comparison through the public facade. Fixed immutable preparation outputs
 * isolate the fingerprint contract; these tests do not certify runtime input encoding or SQL staging.
 */
class PostgresDurableAdmissionFingerprintTest {
    private static final ProcessRunId RUN = new ProcessRunId("00000000-0000-0000-0000-000000000001");
    private static final UUID ROOT = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID CHILD = UUID.fromString("00000000-0000-0000-0000-000000000003");
    private static final DurableStore.RunProcess PROCESS =
            new DurableStore.RunProcess(ROOT, "default", "prepared", ProcessRef.version("default", "prepared", "v1"));
    private static final ProcessDefinition DEFINITION = ProcessDefinition.inline(ProcessModelType.TBBPM, "prepared",
            "<bpm code=\"prepared\"><start id=\"start\" g=\"0,0,32,32\"><transition to=\"end\"/></start>"
            + "<end id=\"end\" g=\"80,0,32,32\"/></bpm>");

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void identicalPreparedBindingsRemainEqualRegardlessOfRecoverySetOrder(boolean forwarding) {
        var first = command("input", ProcessStopPolicy.waitConfirmed(), Optional.empty(), Optional.empty());
        var reordered = new DurableStore.NewRun(first.runId(), first.rootProcess(),
                new LinkedHashSet<>(List.of(CHILD, ROOT)), new DurableStore.Envelope(first.continuation().payload()),
                first.admissionFact(), first.stopPolicy(), first.executionRequirement(), first.executionHoldPolicy());

        assertThat(fingerprint(first, forwarding)).isEqualTo(fingerprint(first, forwarding));
        assertThat(fingerprint(first, forwarding)).isEqualTo(fingerprint(reordered, forwarding));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void requirementsAndHoldPoliciesEachDistinguishPreparedBindings(boolean forwarding) {
        var stop = ProcessStopPolicy.waitConfirmed();
        var requirement = Optional.of(new ExecutionRequirementRef("1".repeat(64)));
        var otherRequirement = Optional.of(new ExecutionRequirementRef("2".repeat(64)));
        var hold = Optional.of(new ExecutionHoldPolicy("host", 2));
        String plain = fingerprint(command("input", stop, Optional.empty(), Optional.empty()), forwarding);
        String required = fingerprint(command("input", stop, requirement, Optional.empty()), forwarding);
        String held = fingerprint(command("input", stop, requirement, hold), forwarding);

        assertThat(required).isNotEqualTo(plain);
        assertThat(required).isNotEqualTo(
                fingerprint(command("input", stop, otherRequirement, Optional.empty()), forwarding));
        assertThat(held).isNotEqualTo(required);
        assertThat(held).isEqualTo(fingerprint(command("input", stop, requirement, hold), forwarding));
        assertThat(held)
            .isNotEqualTo(
                    fingerprint(command("input", stop, requirement, Optional.of(new ExecutionHoldPolicy("host", 3))),
                            forwarding));
        assertThat(held)
            .isNotEqualTo(
                    fingerprint(command("input", stop, requirement,
                                    Optional.of(new ExecutionHoldPolicy("another-host", 2))), forwarding));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void inputStopModeDrainDurationAndAuthorizationEachParticipate(boolean forwarding) {
        var waiting = new ProcessStopPolicy(ProcessStopPolicy.Mode.WAIT_CONFIRMED, null, "audit-a");
        var bounded = ProcessStopPolicy.boundedDrain(Duration.ofSeconds(1), "audit-a");
        String original = fingerprint(command("input", waiting, Optional.empty(), Optional.empty()), forwarding);
        String draining = fingerprint(command("input", bounded, Optional.empty(), Optional.empty()), forwarding);

        assertThat(original)
            .isNotEqualTo(
                    fingerprint(command("different-input", waiting, Optional.empty(), Optional.empty()), forwarding));
        assertThat(original)
            .isNotEqualTo(
                    fingerprint(command("input",
                                    new ProcessStopPolicy(ProcessStopPolicy.Mode.WAIT_CONFIRMED, null, "audit-b"),
                                    Optional.empty(), Optional.empty()), forwarding));
        assertThat(draining).isNotEqualTo(original);
        assertThat(draining)
            .isNotEqualTo(
                    fingerprint(command("input", ProcessStopPolicy.boundedDrain(Duration.ofSeconds(2), "audit-a"),
                                    Optional.empty(), Optional.empty()), forwarding));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void exactRunProcessAndRecoveryClosureIdentitiesParticipate(boolean forwarding) {
        var original = command("input", ProcessStopPolicy.waitConfirmed(), Optional.empty(), Optional.empty());
        String expected = fingerprint(original, forwarding);
        var changedRun = new DurableStore.NewRun(new ProcessRunId("00000000-0000-0000-0000-000000000004"), PROCESS,
                original.recoveryProcessIds(), original.continuation(), original.admissionFact(), original.stopPolicy(),
                original.executionRequirement(), original.executionHoldPolicy());
        var changedVersion = new DurableStore.NewRun(RUN,
                new DurableStore.RunProcess(ROOT, "default", "prepared", ProcessRef.version("default", "prepared", "v2")),
                original.recoveryProcessIds(), original.continuation(), original.admissionFact(), original.stopPolicy(),
                original.executionRequirement(), original.executionHoldPolicy());
        var changedClosure = new DurableStore.NewRun(RUN, PROCESS, Set.of(ROOT), original.continuation(),
                original.admissionFact(), original.stopPolicy(), original.executionRequirement(),
                original.executionHoldPolicy());

        assertThat(expected).isNotEqualTo(fingerprint(changedRun, forwarding));
        assertThat(expected).isNotEqualTo(fingerprint(changedVersion, forwarding));
        assertThat(expected).isNotEqualTo(fingerprint(changedClosure, forwarding));
    }

    private static DurableStore.NewRun command(String input, ProcessStopPolicy stop,
            Optional<ExecutionRequirementRef> requirement, Optional<ExecutionHoldPolicy> hold) {
        return new DurableStore.NewRun(RUN, PROCESS, new LinkedHashSet<>(List.of(ROOT, CHILD)),
                new DurableStore.Envelope(input.getBytes(StandardCharsets.UTF_8)), null, stop, requirement, hold);
    }

    private static String fingerprint(DurableStore.NewRun command, boolean forwarding) {
        InvocationHandler rejectJdbc =
                (proxy, method, arguments) -> {
            throw new AssertionError("Fingerprint must not touch JDBC: " + method.getName());
        };
        DataSource forbidden = (DataSource) Proxy.newProxyInstance(DataSource.class.getClassLoader(),
                new Class<?>[] {DataSource.class}, rejectJdbc);
        var store = new PostgresDurableStore(forbidden);
        InvocationHandler preparedEngine =
                (proxy, method, arguments) -> switch (method.getName()) {
            case "getStore" -> store;
            case "prepareStart" -> command;
            default -> throw new AssertionError("Unexpected engine call: " + method.getName());
        };
        DurableProcessEngine engine = (DurableProcessEngine) Proxy.newProxyInstance(DurableProcessEngine.class
                    .getClassLoader(), new Class<?>[] {DurableProcessEngine.class, DurableAdmissionSupport.class},
                preparedEngine);
        var admission = PostgresDurableAdmission.bind(AdmissionCapabilityTestSupport.engineView(engine, forwarding));
        return admission.prepare(command.runId(), DEFINITION, Map.of()).requestFingerprint();
    }
}
