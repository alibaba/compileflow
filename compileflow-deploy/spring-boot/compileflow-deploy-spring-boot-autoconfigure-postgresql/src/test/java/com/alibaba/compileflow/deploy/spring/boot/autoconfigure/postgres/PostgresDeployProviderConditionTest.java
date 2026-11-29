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
package com.alibaba.compileflow.deploy.spring.boot.autoconfigure.postgres;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.mock.env.MockEnvironment;

class PostgresDeployProviderConditionTest {
    @Test
    void onlyAvailableProviderIsSelectedWithoutAnExplicitValue() {
        assertThat(matches(null)).isTrue();
        assertThat(matches("")).isTrue();
        assertThat(matches("   ")).isTrue();
    }

    @Test
    void selectionUsesTheSameEnumConversionAsConfigurationBinding() {
        for (String selector : new String[] {"POSTGRESQL", " postgresql ", "postgre-sql", "postgre_sql"}) {
            assertThat(matches(selector)).as(selector).isTrue();
        }
        assertThat(matches("MYSQL")).isFalse();
        assertThat(matches(" mysql ")).isFalse();
    }

    @Test
    void unknownProviderNeverFallsBackToAnImplicitSelection() {
        assertThatThrownBy(() -> matches("unsupported")).isInstanceOf(BindException.class);
    }

    private boolean matches(String selector) {
        MockEnvironment environment = new MockEnvironment();
        if (selector != null) {
            environment.setProperty("compileflow.deploy.database.provider", selector);
        }
        ConditionContext context = mock(ConditionContext.class);
        when(context.getEnvironment()).thenReturn(environment);
        when(context.getClassLoader()).thenReturn(getClass().getClassLoader());
        return new PostgresDeployProviderCondition().matches(context, null);
    }
}
