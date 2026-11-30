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

import static org.assertj.core.api.Assertions.assertThat;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest(properties = {"compileflow.workbench.server.async-invocation.dispatch-interval=1h",
        "compileflow.workbench.server.async-invocation.lease-duration=2h",
        "compileflow.workbench.server.async-invocation.lease-recovery-interval=1h"})
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "COMPILEFLOW_WORKBENCH_SERVER_CONFIG_DATABASE_PROVIDER", matches = "(?i)mysql")
class MySqlAsyncInvocationClockContractTest {
    @Autowired
    private AsyncInvocationStore store;
    @Autowired
    private PlatformTransactionManager transactions;
    @PersistenceContext
    private EntityManager entityManager;

    @Test
    void mysqlAuthorityClockDistinguishesBothInstantsInTheDstOverlap() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            String originalZone =
                    entityManager.createNativeQuery("SELECT @@session.time_zone").getSingleResult().toString();
            try {
                entityManager.createNativeQuery("SET SESSION time_zone = 'America/New_York'").executeUpdate();
                for (long seconds : new long[] {1_793_511_000L, 1_793_514_600L, 1_793_518_200L}) {
                    entityManager.createNativeQuery("SET timestamp = " + seconds + ".123").executeUpdate();
                    assertThat(store.currentTimeMillis()).isEqualTo(seconds * 1_000L + 123L);
                }
            } finally {
                entityManager.createNativeQuery("SET timestamp = DEFAULT").executeUpdate();
                entityManager.createNativeQuery("SET SESSION time_zone = :zone").setParameter("zone", originalZone).executeUpdate();
            }
        });
    }
}
