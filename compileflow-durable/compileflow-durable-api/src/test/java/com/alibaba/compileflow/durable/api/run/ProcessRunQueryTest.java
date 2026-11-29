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
package com.alibaba.compileflow.durable.api.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class ProcessRunQueryTest {
    @Test
    void processCodeRequiresItsNamespace() {
        assertThatThrownBy(() -> new ProcessRunQuery(null, "approval", Set.of(), null, 20))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessage("namespace is required when code is specified");

        assertThatCode(() -> new ProcessRunQuery("sales", "approval", Set.of(), null, 20)).doesNotThrowAnyException();
    }

    @Test
    void copiesStatusFiltersWithoutChangingEnumOrder() {
        Set<ProcessRunStatus> statuses = new LinkedHashSet<>();
        statuses.add(ProcessRunStatus.RUNNING);
        statuses.add(ProcessRunStatus.RUNNABLE);
        ProcessRunQuery query = new ProcessRunQuery(null, null, statuses, null, 20);
        statuses.clear();
        assertThat(query.statuses()).containsExactly(ProcessRunStatus.RUNNABLE, ProcessRunStatus.RUNNING);
        assertThatThrownBy(() -> query.statuses().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(new ProcessRunQuery(null, null, null, null, 20).statuses()).isEmpty();
        statuses.add(null);
        assertThatThrownBy(() -> new ProcessRunQuery(null, null, statuses, null, 20)).isInstanceOf(
                NullPointerException.class);
    }
}
