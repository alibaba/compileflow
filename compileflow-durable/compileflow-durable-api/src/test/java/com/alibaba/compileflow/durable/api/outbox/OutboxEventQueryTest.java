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
package com.alibaba.compileflow.durable.api.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import java.util.LinkedHashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class OutboxEventQueryTest {
    @Test
    void copiesStatusFiltersWithoutChangingEnumOrder() {
        Set<OutboxEventStatus> statuses = new LinkedHashSet<>();
        statuses.add(OutboxEventStatus.DELIVERING);
        statuses.add(OutboxEventStatus.PENDING);
        OutboxEventQuery query = new OutboxEventQuery(null, null, statuses, null, 20);
        statuses.clear();
        assertThat(query.statuses()).containsExactly(OutboxEventStatus.PENDING, OutboxEventStatus.DELIVERING);
        assertThatThrownBy(() -> query.statuses().clear()).isInstanceOf(UnsupportedOperationException.class);
        assertThat(new OutboxEventQuery(null, null, null, null, 20).statuses()).isEmpty();
        statuses.add(null);
        assertThatThrownBy(() -> new OutboxEventQuery(null, null, statuses, null, 20)).isInstanceOf(
                NullPointerException.class);
    }
}
