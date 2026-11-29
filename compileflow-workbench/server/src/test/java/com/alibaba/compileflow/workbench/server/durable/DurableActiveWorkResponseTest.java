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
package com.alibaba.compileflow.workbench.server.durable;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import com.alibaba.compileflow.durable.api.work.ActiveEffect;
import com.alibaba.compileflow.durable.api.work.ActiveTimer;
import com.alibaba.compileflow.durable.api.work.ActiveWait;
import com.alibaba.compileflow.durable.api.work.ActiveWork;
import com.alibaba.compileflow.durable.api.effect.EffectExecutionStatus;
import com.alibaba.compileflow.durable.api.effect.EffectReadinessCode;
import com.alibaba.compileflow.workbench.server.config.ServerJacksonConfiguration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.JacksonJsonHttpMessageConverter;
import org.springframework.mock.http.MockHttpOutputMessage;
import tools.jackson.databind.json.JsonMapper;

class DurableActiveWorkResponseTest {
    private static final Instant NOW = Instant.parse("2026-10-17T00:00:00Z");
    private static final Instant LATER = NOW.plusSeconds(30);
    private final JsonMapper mapper = serverMapper();

    @ParameterizedTest
    @ValueSource(strings = {"{\"kind\":\"WAIT\"}", "{\"kind\":\"TIMER\"}", "{\"kind\":\"EFFECT\"}",
            """
            {"kind":"WAIT","timer":{"frontierId":"f","elementId":"delay","occurrenceSequence":"1",
            "createdAt":"2026-10-17T00:00:00Z","dueAt":"2026-10-17T00:00:30Z"}}
            """,
            """
            {"kind":"WAIT","waitOccurrence":{"frontierId":"f","elementId":"approval","occurrenceSequence":"1",
            "createdAt":"2026-10-17T00:00:00Z"},"timer":{"frontierId":"f","elementId":"delay",
            "occurrenceSequence":"2","createdAt":"2026-10-17T00:00:00Z","dueAt":"2026-10-17T00:00:30Z"}}
            """})
    void rejectsMissingOrContradictoryOccurrences(String json) {
        assertThatThrownBy(() -> mapper.readValue(json, DurableActiveWorkResponse.class)).isInstanceOf(
                RuntimeException.class);
    }

    @Test
    void pendingEffectOmitsUnknownEpisodeAndOtherAbsentOptionalFields() throws Exception {
        assertWire(new ActiveEffect("00000000-0000-4000-8000-000000000010", "frontier-1", "charge",
                        EffectExecutionStatus.PENDING, 3, 0, 0, null, null, null, null, null, 0),
                """
                {"kind":"EFFECT","effect":{
                  "effectId":"00000000-0000-4000-8000-000000000010","frontierId":"frontier-1","elementId":"charge",
                  "status":"PENDING","occurrenceSequence":"3","dispatchAttempts":0,
                  "reconcileAttempts":0,"reviewRevision":"0"
                }}
                """);
    }

    @Test
    void pendingRetryRetainsItsUnresolvedUnknownEpisode() throws Exception {
        assertWire(new ActiveEffect("00000000-0000-4000-8000-000000000011", "frontier-retry", "charge",
                        EffectExecutionStatus.PENDING, 9, 2, 0, NOW, null, LATER, null, null, 0),
                """
                {"kind":"EFFECT","effect":{
                  "effectId":"00000000-0000-4000-8000-000000000011","frontierId":"frontier-retry","elementId":"charge",
                  "status":"PENDING","occurrenceSequence":"9","dispatchAttempts":2,
                  "reconcileAttempts":0,"unknownSince":"2026-10-17T00:00:00Z",
                  "nextAttemptAt":"2026-10-17T00:00:30Z","reviewRevision":"0"
                }}
                """);
    }

    @Test
    void uncertainEffectRetainsUnknownEpisodeAndReadinessBackoff() throws Exception {
        assertWire(new ActiveEffect("00000000-0000-4000-8000-000000000012", "frontier-2", "charge",
                        EffectExecutionStatus.UNKNOWN, 4, 2, 1, NOW, EffectReadinessCode.RECONCILE_ACTION_NOT_READY,
                        LATER, null, null, 0),
                """
                {"kind":"EFFECT","effect":{
                  "effectId":"00000000-0000-4000-8000-000000000012","frontierId":"frontier-2","elementId":"charge",
                  "status":"UNKNOWN","occurrenceSequence":"4","dispatchAttempts":2,
                  "reconcileAttempts":1,"unknownSince":"2026-10-17T00:00:00Z",
                  "readinessCode":"RECONCILE_ACTION_NOT_READY",
                  "nextAttemptAt":"2026-10-17T00:00:30Z","reviewRevision":"0"
                }}
                """);
    }

    @Test
    void reviewEffectRetainsReviewAuthorityWithoutAnAutomaticAttempt() throws Exception {
        assertWire(new ActiveEffect("00000000-0000-4000-8000-000000000013", "frontier-3", "charge",
                        EffectExecutionStatus.UNKNOWN, 5, 3, 2, NOW, null, null, LATER, "RECONCILE_ATTEMPTS_EXHAUSTED",
                        7),
                """
                {"kind":"EFFECT","effect":{
                  "effectId":"00000000-0000-4000-8000-000000000013","frontierId":"frontier-3","elementId":"charge",
                  "status":"UNKNOWN","occurrenceSequence":"5","dispatchAttempts":3,
                  "reconcileAttempts":2,"unknownSince":"2026-10-17T00:00:00Z",
                  "reviewRequiredAt":"2026-10-17T00:00:30Z",
                  "reviewReason":"RECONCILE_ATTEMPTS_EXHAUSTED","reviewRevision":"7"
                }}
                """);
    }

    @Test
    void waitWithoutEventOrDeadlineOmitsBothOptionalFields() throws Exception {
        assertWire(new ActiveWait("frontier-4", "approval", null, 6, NOW, null),
                """
                {"kind":"WAIT","waitOccurrence":{
                  "frontierId":"frontier-4","elementId":"approval","occurrenceSequence":"6",
                  "createdAt":"2026-10-17T00:00:00Z"
                }}
                """);
    }

    @Test
    void waitRetainsEventAndDeadlineWhenPresent() throws Exception {
        assertWire(new ActiveWait("frontier-5", "approval", "approved", 7, NOW, LATER),
                """
                {"kind":"WAIT","waitOccurrence":{
                  "frontierId":"frontier-5","elementId":"approval","event":"approved",
                  "occurrenceSequence":"7","createdAt":"2026-10-17T00:00:00Z",
                  "dueAt":"2026-10-17T00:00:30Z"
                }}
                """);
    }

    @Test
    void timerRetainsItsRequiredDeadline() throws Exception {
        assertWire(new ActiveTimer("frontier-6", "delay", 8, NOW, LATER),
                """
                {"kind":"TIMER","timer":{
                  "frontierId":"frontier-6","elementId":"delay","occurrenceSequence":"8",
                  "createdAt":"2026-10-17T00:00:00Z","dueAt":"2026-10-17T00:00:30Z"
                }}
                """);
    }

    private void assertWire(ActiveWork work, String expectedJson) throws Exception {
        MockHttpOutputMessage output = new MockHttpOutputMessage();
        new JacksonJsonHttpMessageConverter(mapper)
            .write(DurableActiveWorkResponse.from(work), MediaType.APPLICATION_JSON, output);
        // Exact objects allow only the public occurrence metadata: no capability token or business payload.
        assertThat(mapper.readTree(output.getBodyAsString())).isEqualTo(mapper.readTree(expectedJson));
    }

    private static JsonMapper serverMapper() {
        JsonMapper.Builder builder = JsonMapper.builder();
        new ServerJacksonConfiguration().strictJsonMapperBuilderCustomizer().customize(builder);
        return builder.build();
    }
}
