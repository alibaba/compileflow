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
package com.alibaba.compileflow.examples.durable;

import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Prepares and publishes drafts for the example approval workflow.
 *
 * <p>The sample stores results under their Effect IDs in a separate application transaction.</p>
 *
 * @author yusu
 */
public class PublicationService {
    private final JdbcTemplate jdbc;

    public PublicationService(DataSource dataSource) {
        jdbc = new JdbcTemplate(Objects.requireNonNull(dataSource, "dataSource"));
    }

    /**
     * Saves a draft under the Effect ID and returns the saved text on retry.
     */
    public String draft(String submittedText, String effectId) {
        String input = requireText(submittedText, "submittedText");
        return remember(effectId, "draft", input, "Draft: " + input);
    }

    /**
     * Publishes one approved draft with the stable Effect identity as its idempotency key.
     */
    public String publish(String draft, String effectId) {
        String input = requireText(draft, "draft");
        return remember(effectId, "publish", input, "publication-" + effectId);
    }

    private String remember(String effectId, String operation, String payload, String result) {
        UUID key = UUID.fromString(Objects.requireNonNull(effectId, "effectId"));
        jdbc.update("""
                INSERT INTO cf_example_publication_result (effect_id, operation, request_payload, result_payload)
                VALUES (?, ?, ?, ?) ON CONFLICT (effect_id) DO NOTHING
                """,
                key, operation, payload, result);
        StoredResult stored = jdbc.queryForObject("""
                SELECT operation, request_payload, result_payload
                FROM cf_example_publication_result WHERE effect_id = ?
                """,
                (row, number) -> new StoredResult(row.getString("operation"), row.getString("request_payload"),
                        row.getString("result_payload")), key);
        if (stored == null || !stored.operation().equals(operation) || !stored.payload().equals(payload)) {
            throw new IllegalArgumentException("An Effect idempotency key cannot be reused for a different request");
        }
        return stored.result();
    }

    private static String requireText(String value, String name) {
        String text = Objects.requireNonNull(value, name);
        if (text.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return text;
    }

    private record StoredResult(String operation, String payload, String result) {}
}
