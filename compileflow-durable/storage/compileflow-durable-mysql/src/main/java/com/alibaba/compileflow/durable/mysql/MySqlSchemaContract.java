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

import com.alibaba.compileflow.durable.jdbc.JdbcConnectionScope;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import javax.sql.DataSource;

/**
 * Explicit current MySql storage requirements, independent of Flyway's migration-history validation.
 * Checks required columns, immediate enforced constraints, usable indexes and active authority triggers.
 * Additional application objects are permitted. This is not a schema migration or SQL-equivalence engine.
 */
public final class MySqlSchemaContract {
    private static final Map<String, String> COLUMNS = Map.ofEntries(Map.entry("cf_durable_process.process_id",
                    "char(36) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_process.process_code", "varchar(128) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_process.model_type", "varchar(16) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_process.definition_bytes", "longblob NOT NULL"),
            Map.entry("cf_durable_process.definition_digest", "char(64) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_process.registered_at", "datetime(3) NOT NULL"),
            Map.entry("cf_durable_run.run_id", "char(36) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_run.process_id", "char(36) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_run.process_code", "varchar(128) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_run.namespace", "varchar(128) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_run.process_version", "varchar(64) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_run.status", "varchar(16) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_run.control_state", "varchar(24) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_run.control_revision", "bigint NOT NULL"),
            Map.entry("cf_durable_run.available_at", "datetime(3) NOT NULL"),
            Map.entry("cf_durable_run.continuation_envelope", "longblob NOT NULL"),
            Map.entry("cf_durable_run.occurrence_sequence", "bigint NOT NULL"),
            Map.entry("cf_durable_run.turn_fault_streak", "int NOT NULL"),
            Map.entry("cf_durable_run.retry_code", "varchar(64) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_run.retry_observed_at", "datetime(3) NULL"),
            Map.entry("cf_durable_run.termination_kind", "varchar(16) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_run.termination_requested_at", "datetime(3) NULL"),
            Map.entry("cf_durable_run.lease_owner", "varchar(128) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_run.lease_token", "char(36) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_run.lease_until", "datetime(3) NULL"),
            Map.entry("cf_durable_run.result_envelope", "longblob NULL"),
            Map.entry("cf_durable_run.failure_code", "varchar(128) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_run.failure_message", "varchar(2048) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_run.created_at", "datetime(3) NOT NULL"),
            Map.entry("cf_durable_run.updated_at", "datetime(3) NOT NULL"),
            Map.entry("cf_durable_run.purging_started_at", "datetime(3) NULL"),
            Map.entry("cf_durable_run.completed_at", "datetime(3) NULL"),
            Map.entry("cf_durable_run.emission_required", "tinyint(1) NOT NULL"),
            Map.entry("cf_durable_run.last_emission_seq", "bigint NOT NULL"),
            Map.entry("cf_durable_run.final_emission_seq", "bigint NULL"),
            Map.entry("cf_durable_run.emission_ack_seq", "bigint NULL"),
            Map.entry("cf_durable_run.stop_mode", "varchar(20) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_run.stop_drain_millis", "bigint NULL"),
            Map.entry("cf_durable_run.stop_authorization", "varchar(256) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_run.termination_id", "char(36) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_run.termination_origin", "varchar(32) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_run.termination_deadline", "datetime(3) NULL"),
            Map.entry("cf_durable_run.unresolved_at_seal", "mediumtext NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_emission.run_id", "char(36) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_emission.emission_seq", "bigint NOT NULL"),
            Map.entry("cf_durable_emission.schema_id", "varchar(160) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_emission.payload", "longblob NOT NULL"),
            Map.entry("cf_durable_emission.digest", "char(64) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_run_recovery_process.run_id", "char(36) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_run_recovery_process.process_id", "char(36) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_wait.wait_id", "char(36) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_wait.run_id", "char(36) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_wait.occurrence_sequence", "bigint NOT NULL"),
            Map.entry("cf_durable_wait.process_id", "char(36) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_wait.process_invocation_id", "bigint NOT NULL"),
            Map.entry("cf_durable_wait.frontier_id", "varchar(128) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_wait.element_id", "varchar(128) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_wait.kind", "varchar(8) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_wait.event_name", "varchar(512) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_wait.token_digest", "char(64) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_wait.due_at", "datetime(3) NULL"),
            Map.entry("cf_durable_wait.status", "varchar(12) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_wait.resolution_kind", "varchar(10) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_wait.result_envelope", "longblob NULL"),
            Map.entry("cf_durable_wait.created_at", "datetime(3) NOT NULL"),
            Map.entry("cf_durable_wait.resolved_at", "datetime(3) NULL"),
            Map.entry("cf_durable_wait.consumed_at", "datetime(3) NULL"),
            Map.entry("cf_durable_effect.effect_id", "char(36) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect.run_id", "char(36) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect.occurrence_sequence", "bigint NOT NULL"),
            Map.entry("cf_durable_effect.process_id", "char(36) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect.process_invocation_id", "bigint NOT NULL"),
            Map.entry("cf_durable_effect.frontier_id", "varchar(128) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect.element_id", "varchar(128) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect.recovery_mode", "varchar(12) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect.max_attempts", "int NOT NULL"),
            Map.entry("cf_durable_effect.max_reconcile_attempts", "int NOT NULL"),
            Map.entry("cf_durable_effect.retry_delay_ms", "bigint NULL"),
            Map.entry("cf_durable_effect.recovery_deadline_ms", "bigint NULL"),
            Map.entry("cf_durable_effect.input_envelope", "longblob NOT NULL"),
            Map.entry("cf_durable_effect.result_envelope", "longblob NULL"),
            Map.entry("cf_durable_effect.status", "varchar(12) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect.running_operation", "varchar(12) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect.dispatch_attempts", "int NOT NULL"),
            Map.entry("cf_durable_effect.reconcile_attempts", "int NOT NULL"),
            Map.entry("cf_durable_effect.available_at", "datetime(3) NOT NULL"),
            Map.entry("cf_durable_effect.lease_owner", "varchar(128) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect.lease_token", "char(36) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect.lease_until", "datetime(3) NULL"),
            Map.entry("cf_durable_effect.unknown_since", "datetime(3) NULL"),
            Map.entry("cf_durable_effect.readiness_code", "varchar(64) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect.review_required_at", "datetime(3) NULL"),
            Map.entry("cf_durable_effect.review_reason", "varchar(2048) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect.review_revision", "bigint NOT NULL"),
            Map.entry("cf_durable_effect.resolved_review_revision", "bigint NULL"),
            Map.entry("cf_durable_effect.resolution_decision", "varchar(40) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect.created_at", "datetime(3) NOT NULL"),
            Map.entry("cf_durable_effect.updated_at", "datetime(3) NOT NULL"),
            Map.entry("cf_durable_effect.completed_at", "datetime(3) NULL"),
            Map.entry("cf_durable_effect.consumed_at", "datetime(3) NULL"),
            Map.entry("cf_durable_effect_attempt.attempt_token", "char(36) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect_attempt.run_id", "char(36) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect_attempt.effect_id", "char(36) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect_attempt.process_id", "char(36) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect_attempt.frontier_id", "varchar(128) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect_attempt.element_id", "varchar(128) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect_attempt.operation", "varchar(12) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect_attempt.input_digest", "char(64) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_effect_attempt.result_envelope", "longblob NULL"),
            Map.entry("cf_durable_effect_attempt.conflicting_result", "longblob NULL"),
            Map.entry("cf_durable_effect_attempt.issued_at", "datetime(3) NOT NULL"),
            Map.entry("cf_durable_effect_attempt.started_at", "datetime(3) NULL"),
            Map.entry("cf_durable_effect_attempt.not_executed_at", "datetime(3) NULL"),
            Map.entry("cf_durable_effect_attempt.recorded_at", "datetime(3) NULL"),
            Map.entry("cf_durable_effect_attempt.result_receipt", "varchar(12) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_journal.run_id", "char(36) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_journal.sequence", "bigint NOT NULL"),
            Map.entry("cf_durable_journal.fact_type", "varchar(64) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_journal.fact_envelope", "longblob NULL"),
            Map.entry("cf_durable_journal.occurred_at", "datetime(3) NOT NULL"),
            Map.entry("cf_durable_outbox.event_id", "char(36) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_outbox.run_id", "char(36) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_outbox.event_type", "varchar(32) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_outbox.occurrence_id", "char(36) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_outbox.payload_envelope", "longblob NOT NULL"),
            Map.entry("cf_durable_outbox.status", "varchar(12) NOT NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_outbox.attempt_count", "int NOT NULL"),
            Map.entry("cf_durable_outbox.revision", "bigint NOT NULL"),
            Map.entry("cf_durable_outbox.available_at", "datetime(3) NOT NULL"),
            Map.entry("cf_durable_outbox.lease_owner", "varchar(128) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_outbox.lease_token", "char(36) NULL COLLATE utf8mb4_0900_bin"),
            Map.entry("cf_durable_outbox.lease_until", "datetime(3) NULL"),
            Map.entry("cf_durable_outbox.created_at", "datetime(3) NOT NULL"),
            Map.entry("cf_durable_outbox.completed_at", "datetime(3) NULL"));
    private static final Map<String, String> DEFAULTS = Map.ofEntries(Map.entry("cf_durable_process.registered_at",
                    "CURRENT_TIMESTAMP(3)"), Map.entry("cf_durable_run.status", "RUNNABLE"),
            Map.entry("cf_durable_run.control_state", "ACTIVE"), Map.entry("cf_durable_run.control_revision", "0"),
            Map.entry("cf_durable_run.emission_required", "0"), Map.entry("cf_durable_run.last_emission_seq", "0"),
            Map.entry("cf_durable_run.stop_mode", "WAIT_CONFIRMED"),
            Map.entry("cf_durable_run.stop_authorization", "kernel-default"),
            Map.entry("cf_durable_run.available_at", "CURRENT_TIMESTAMP(3)"),
            Map.entry("cf_durable_run.occurrence_sequence", "0"), Map.entry("cf_durable_run.turn_fault_streak", "0"),
            Map.entry("cf_durable_run.created_at", "CURRENT_TIMESTAMP(3)"),
            Map.entry("cf_durable_run.updated_at", "CURRENT_TIMESTAMP(3)"),
            Map.entry("cf_durable_wait.status", "ACTIVE"),
            Map.entry("cf_durable_wait.created_at", "CURRENT_TIMESTAMP(3)"),
            Map.entry("cf_durable_effect.status", "PENDING"), Map.entry("cf_durable_effect.dispatch_attempts", "0"),
            Map.entry("cf_durable_effect.reconcile_attempts", "0"),
            Map.entry("cf_durable_effect.available_at", "CURRENT_TIMESTAMP(3)"),
            Map.entry("cf_durable_effect.review_revision", "0"),
            Map.entry("cf_durable_effect.created_at", "CURRENT_TIMESTAMP(3)"),
            Map.entry("cf_durable_effect.updated_at", "CURRENT_TIMESTAMP(3)"),
            Map.entry("cf_durable_effect_attempt.issued_at", "CURRENT_TIMESTAMP(3)"),
            Map.entry("cf_durable_journal.occurred_at", "CURRENT_TIMESTAMP(3)"),
            Map.entry("cf_durable_outbox.status", "PENDING"), Map.entry("cf_durable_outbox.attempt_count", "0"),
            Map.entry("cf_durable_outbox.revision", "0"),
            Map.entry("cf_durable_outbox.available_at", "CURRENT_TIMESTAMP(3)"),
            Map.entry("cf_durable_outbox.created_at", "CURRENT_TIMESTAMP(3)"));
    // Compare MySQL's catalog expressions exactly, including literal bytes and Boolean grouping.
    private static final Map<String, String> CONSTRAINTS = Map.ofEntries(Map.entry("cf_durable_process.PRIMARY",
                    "p:process_id"),
            Map.entry("cf_durable_process.ck_cf_durable_process_code",
                    "c:((`process_code` <> _utf8mb4\\'\\') and " + "(trim(`process_code`) = `process_code`))"),
            Map.entry("cf_durable_process.ck_cf_durable_process_model_type",
                    "c:(`model_type` in (_utf8mb4\\'TBBPM\\',_utf8mb4\\'BPMN\\'))"),
            Map.entry("cf_durable_process.ck_cf_durable_process_digest",
                    "c:regexp_like(`definition_digest`,_utf8mb4\\'^[0-9a-f]{6" + "4}$\\',_utf8mb4\\'c\\')"),
            Map.entry("cf_durable_process.ck_cf_durable_process_definition",
                    "c:(length(`definition_bytes`) between 1 and 4194304)"),
            Map.entry("cf_durable_process.uq_cf_durable_process_definition_digest", "u:definition_digest"),
            Map.entry("cf_durable_process.uq_cf_durable_process_identity", "u:process_id,process_code"),
            Map.entry("cf_durable_run.PRIMARY", "p:run_id"),
            Map.entry("cf_durable_run.fk_cf_durable_run_root_process",
                    "f:process_id,process_code->cf_durable_process(process_id,process_code):r:r"),
            Map.entry("cf_durable_run.ck_cf_durable_run_process_identity",
                    "c:((`namespace` <> _utf8mb4\\'\\') and (trim(`namespace`) = `namespace`) and "
                    + "(`process_code` <> _utf8mb4\\'\\') and (trim(`process_code`) = "
                    + "`process_code`) and ((`process_version` is null) or ((`process_version` <> "
                    + "_utf8mb4\\'\\') and (trim(`process_version`) = `process_version`))))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_purging",
                    "c:((`purging_started_at` is null) or (`status` in "
                    + "(_utf8mb4\\'SUCCEEDED\\',_utf8mb4\\'FAILED\\',_utf8mb4\\'CANCELLED\\')))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_status",
                    "c:(`status` in (_utf8mb4\\'RUNNABLE\\',_utf8mb4\\'RUNNING\\',_utf8mb4\\'WAITIN"
                    + "G\\',_utf8mb4\\'SUCCEEDED\\',_utf8mb4\\'FAILED\\',_utf8mb4\\'CANCELLED\\'))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_control",
                    "c:((`control_state` in (_utf8mb4\\'ACTIVE\\',_utf8mb4\\'PAUSE_REQUESTED\\',_ut"
                    + "f8mb4\\'PAUSED\\')) and ((`status` <> _utf8mb4\\'RUNNING\\') or "
                    + "(`control_state` <> _utf8mb4\\'PAUSED\\')) and ((`status` not in "
                    + "(_utf8mb4\\'SUCCEEDED\\',_utf8mb4\\'FAILED\\',_utf8mb4\\'CANCELLED\\')) or "
                    + "(`control_state` = _utf8mb4\\'ACTIVE\\')))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_counters",
                    "c:((`control_revision` >= 0) and (`occurrence_sequence` >= 0) and " + "(`turn_fault_streak` >= 0))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_retry",
                    "c:(((`turn_fault_streak` = 0) and (`retry_code` is null) and "
                    + "(`retry_observed_at` is null)) or ((`status` in "
                    + "(_utf8mb4\\'RUNNABLE\\',_utf8mb4\\'RUNNING\\')) and (`turn_fault_streak` > 0) "
                    + "and (`retry_code` is not null) and (`retry_observed_at` is not null)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_retry_taxonomy",
                    "c:((`retry_code` is null) or (`retry_code` in "
                    + "(_utf8mb4\\'TURN_EXECUTION_FAULT\\',_utf8mb4\\'CONTINUATION_INVALID\\',"
                    + "_utf8mb4\\'OCCURRENCE_RESULT_INVALID\\',"
                    + "_utf8mb4\\'PUBLICATION_SEAL_UNSUPPORTED\\',_utf8mb4\\'PUBLICATION_CLOSED\\')))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_continuation",
                    "c:((length(`continuation_envelope`) between 5 and 4194304) and "
                    + "(substr(`continuation_envelope`,1,3) = 0x434644))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_result",
                    "c:((`result_envelope` is null) or ((length(`result_envelope`) between 5 and "
                    + "4194304) and (substr(`result_envelope`,1,3) = 0x434644)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_lease",
                    "c:(((`status` = _utf8mb4\\'RUNNING\\') and (`lease_owner` is not null) and "
                    + "(`lease_token` is not null) and (`lease_until` is not null)) or ((`status` <> "
                    + "_utf8mb4\\'RUNNING\\') and (`lease_owner` is null) and (`lease_token` is "
                    + "null) and (`lease_until` is null)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_terminal",
                    "c:(((`status` in (_utf8mb4\\'SUCCEEDED\\',_utf8mb4\\'FAILED\\',_utf8mb4\\'CANC"
                    + "ELLED\\')) and (`completed_at` is not null)) or ((`status` not in "
                    + "(_utf8mb4\\'SUCCEEDED\\',_utf8mb4\\'FAILED\\',_utf8mb4\\'CANCELLED\\')) and "
                    + "(`completed_at` is null)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_termination",
                    "c:(((`termination_kind` is null) and (`termination_requested_at` is null)) or "
                    + "((`termination_kind` is not null) and (`termination_kind` in "
                    + "(_utf8mb4\\'CANCELLED\\',_utf8mb4\\'FAILED\\')) and "
                    + "(`termination_requested_at` is not null)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_terminal_intent",
                    "c:((`status` not in (_utf8mb4\\'SUCCEEDED\\',_utf8mb4\\'CANCELLED\\',_utf8mb4"
                    + "\\'FAILED\\')) or ((`status` = _utf8mb4\\'SUCCEEDED\\') and "
                    + "(`termination_kind` is null)) or ((`status` in "
                    + "(_utf8mb4\\'CANCELLED\\',_utf8mb4\\'FAILED\\')) and (`termination_kind` is "
                    + "not null) and (`termination_kind` = `status`)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_failure",
                    "c:(((`termination_kind` is not null) and (`termination_kind` = "
                    + "_utf8mb4\\'FAILED\\') and (`failure_code` is not null) and (`failure_code` <> "
                    + "_utf8mb4\\'\\') and (`failure_message` is not null) and (`failure_message` <> "
                    + "_utf8mb4\\'\\')) or (((`termination_kind` is null) or (`termination_kind` = "
                    + "_utf8mb4\\'CANCELLED\\')) and (`failure_code` is null) and " + "(`failure_message` is null)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_emission",
                    "c:((`last_emission_seq` >= 0) and ((`final_emission_seq` is null) or "
                    + "((`final_emission_seq` = `last_emission_seq`) and (`status` in "
                    + "(_utf8mb4\\'SUCCEEDED\\',_utf8mb4\\'FAILED\\',_utf8mb4\\'CANCELLED\\')))) and "
                    + "((`emission_ack_seq` is null) or ((`final_emission_seq` is not null) and "
                    + "(`emission_ack_seq` = `final_emission_seq`))))"),
            Map.entry("cf_durable_run.ck_cf_durable_stop_policy",
                    "c:(((`stop_mode` = _utf8mb4\\'WAIT_CONFIRMED\\') and (`stop_drain_millis` is "
                    + "null) and (`termination_deadline` is null) and (`unresolved_at_seal` is "
                    + "null)) or ((`stop_mode` = _utf8mb4\\'BOUNDED_DRAIN\\') and "
                    + "(`stop_drain_millis` between 1 and 86400000) and (`stop_drain_millis` is not "
                    + "null) and (((`termination_kind` is null) and (`termination_deadline` is "
                    + "null)) or ((`termination_kind` is not null) and " + "(`termination_deadline` is not null)))))"),
            Map.entry("cf_durable_run.ck_cf_durable_stop_identity",
                    "c:(((`termination_kind` is null) and (`termination_id` is null) and "
                    + "(`termination_origin` is null)) or ((`termination_kind` is not null) and "
                    + "(`termination_id` is not null) and (`termination_origin` is not null)))"),
            Map.entry("cf_durable_emission.PRIMARY", "p:run_id,emission_seq"),
            Map.entry("cf_durable_emission.fk_cf_durable_emission_run", "f:run_id->cf_durable_run(run_id):r:r"),
            Map.entry("cf_durable_emission.ck_cf_durable_emission_sequence", "c:(`emission_seq` > 0)"),
            Map.entry("cf_durable_emission.ck_cf_durable_emission_payload",
                    "c:(length(`payload`) between 5 and 4194304)"),
            Map.entry("cf_durable_emission.ck_cf_durable_emission_digest",
                    "c:regexp_like(`digest`,_utf8mb4\\'^[0-9a-f]{64}$\\',_utf8mb4\\'c\\')"),
            Map.entry("cf_durable_run_recovery_process.PRIMARY", "p:run_id,process_id"),
            Map.entry("cf_durable_run_recovery_process.fk_cf_durable_recovery_run",
                    "f:run_id->cf_durable_run(run_id):r:r"),
            Map.entry("cf_durable_run_recovery_process.fk_cf_durable_recovery_process",
                    "f:process_id->cf_durable_process(process_id):r:r"),
            Map.entry("cf_durable_wait.PRIMARY", "p:wait_id"),
            Map.entry("cf_durable_wait.uq_cf_durable_wait_position", "u:run_id,occurrence_sequence"),
            Map.entry("cf_durable_wait.fk_cf_durable_wait_run", "f:run_id->cf_durable_run(run_id):r:r"),
            Map.entry("cf_durable_wait.fk_cf_durable_wait_process", "f:process_id->cf_durable_process(process_id):r:r"),
            Map.entry("cf_durable_wait.fk_cf_durable_wait_recovery_process",
                    "f:run_id,process_id->cf_durable_run_recovery_process(run_id,process_id):r:r"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_sequence", "c:(`occurrence_sequence` > 0)"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_invocation", "c:(`process_invocation_id` >= 0)"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_frontier", "c:(`frontier_id` <> _utf8mb4\\'\\')"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_kind",
                    "c:(`kind` in (_utf8mb4\\'EXTERNAL\\',_utf8mb4\\'TIMER\\'))"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_status",
                    "c:(`status` in (_utf8mb4\\'ACTIVE\\',_utf8mb4\\'RESOLVED\\',_ut" + "f8mb4\\'CANCELLED\\'))"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_shape",
                    "c:(((`kind` = _utf8mb4\\'EXTERNAL\\') and ((`event_name` is null) or "
                    + "(`event_name` <> _utf8mb4\\'\\')) and (`token_digest` is not null) and "
                    + "regexp_like(`token_digest`,_utf8mb4\\'^[0-9a-f]{64}$\\',_utf8mb4\\'c\\')) or "
                    + "((`kind` = _utf8mb4\\'TIMER\\') and (`event_name` is null) and "
                    + "(`token_digest` is null) and (`due_at` is not null)))"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_result",
                    "c:(((`status` = _utf8mb4\\'ACTIVE\\') and (`resolution_kind` is null) and "
                    + "(`result_envelope` is null) and (`resolved_at` is null)) or ((`status` = "
                    + "_utf8mb4\\'RESOLVED\\') and (`resolution_kind` is not null) and "
                    + "(`result_envelope` is not null) and (`resolved_at` is not null) and (((`kind` "
                    + "= _utf8mb4\\'EXTERNAL\\') and (`resolution_kind` in "
                    + "(_utf8mb4\\'COMPLETED\\',_utf8mb4\\'TIMED_OUT\\'))) or ((`kind` = "
                    + "_utf8mb4\\'TIMER\\') and (`resolution_kind` = _utf8mb4\\'FIRED\\')))) or "
                    + "((`status` = _utf8mb4\\'CANCELLED\\') and (`resolution_kind` is null) and "
                    + "(`result_envelope` is null) and (`resolved_at` is not null)))"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_payload",
                    "c:((`result_envelope` is null) or ((length(`result_envelope`) between 5 and "
                    + "4194304) and (substr(`result_envelope`,1,3) = 0x434644)))"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_lifetime",
                    "c:(((`resolution_kind` <> _utf8mb4\\'TIMED_OUT\\') or ((`due_at` is not null) and "
                    + "(`resolved_at` >= `due_at`))) and ((`resolution_kind` <> _utf8mb4\\'FIRED\\') "
                    + "or ((`due_at` is not null) and (`resolved_at` >= `due_at`))) and "
                    + "((`consumed_at` is null) or (`status` = _utf8mb4\\'RESOLVED\\')))"),
            Map.entry("cf_durable_effect.PRIMARY", "p:effect_id"),
            Map.entry("cf_durable_effect.uq_cf_durable_effect_position", "u:run_id,occurrence_sequence"),
            Map.entry("cf_durable_effect.fk_cf_durable_effect_run", "f:run_id->cf_durable_run(run_id):r:r"),
            Map.entry("cf_durable_effect.fk_cf_durable_effect_process",
                    "f:process_id->cf_durable_process(process_id):r:r"),
            Map.entry("cf_durable_effect.fk_cf_durable_effect_recovery_process",
                    "f:run_id,process_id->cf_durable_run_recovery_process(run_id,process_id):r:r"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_sequence", "c:(`occurrence_sequence` > 0)"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_invocation", "c:(`process_invocation_id` >= 0)"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_frontier", "c:(`frontier_id` <> _utf8mb4\\'\\')"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_status",
                    "c:(`status` in (_utf8mb4\\'PENDING\\',_utf8mb4\\'RUNNING\\',_utf8mb4\\'UNKNOWN"
                    + "\\',_utf8mb4\\'COMPLETED\\',_utf8mb4\\'CANCELLED\\'))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_operation",
                    "c:((`running_operation` is null) or (`running_operation` in " + "(_utf8mb4\\'DISPATCH\\',_utf8mb4\\'RECONCILE\\')))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_resolution",
                    "c:(((`resolved_review_revision` is null) and (`resolution_decision` is null)) "
                    + "or ((`resolved_review_revision` is not null) and (`resolved_review_revision` "
                    + ">= 0) and (`resolved_review_revision` <= `review_revision`) and "
                    + "(`resolution_decision` is not null) and (`resolution_decision` in "
                    + "(_utf8mb4\\'CONFIRM_SUCCEEDED\\',_utf8mb4\\'CONFIRM_NOT_EXECUTED_RETRY\\',_utf"
                    + "8mb4\\'FAIL_RUN\\'))))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_counters",
                    "c:((`dispatch_attempts` >= 0) and (`reconcile_attempts` >= 0) and " + "(`review_revision` >= 0))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_recovery",
                    "c:((`max_attempts` between 1 and 100) and (`max_reconcile_attempts` between 0 "
                    + "and 1000) and ((`retry_delay_ms` is null) or (`retry_delay_ms` between 1 and "
                    + "86400000)) and ((`recovery_deadline_ms` is null) or (`recovery_deadline_ms` "
                    + "between 1 and 2592000000)) and (((`recovery_mode` = _utf8mb4\\'MANUAL\\') and "
                    + "(`max_attempts` = 1) and (`max_reconcile_attempts` = 0) and (`retry_delay_ms` "
                    + "is null) and (`recovery_deadline_ms` is null)) or ((`recovery_mode` = "
                    + "_utf8mb4\\'RETRY\\') and (`max_attempts` >= 2) and (`max_reconcile_attempts` "
                    + "= 0) and (`retry_delay_ms` is not null)) or ((`recovery_mode` = "
                    + "_utf8mb4\\'RECONCILE\\') and (`max_reconcile_attempts` > 0) and "
                    + "(`retry_delay_ms` is not null))))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_payload",
                    "c:((length(`input_envelope`) between 5 and 4194304) and "
                    + "(substr(`input_envelope`,1,3) = 0x434644) and ((`result_envelope` is null) or "
                    + "((length(`result_envelope`) between 5 and 4194304) and "
                    + "(substr(`result_envelope`,1,3) = 0x434644))))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_lease",
                    "c:(((`status` = _utf8mb4\\'RUNNING\\') and (`running_operation` is not null) "
                    + "and (`lease_owner` is not null) and (`lease_token` is not null) and "
                    + "(`lease_until` is not null)) or ((`status` <> _utf8mb4\\'RUNNING\\') and "
                    + "(`running_operation` is null) and (`lease_owner` is null) and (`lease_token` "
                    + "is null) and (`lease_until` is null)))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_unknown",
                    "c:(((`status` = _utf8mb4\\'UNKNOWN\\') and (`unknown_since` is not null)) or "
                    + "((`status` = _utf8mb4\\'RUNNING\\') and (`running_operation` = "
                    + "_utf8mb4\\'RECONCILE\\') and (`unknown_since` is not null)) or (((`status` = "
                    + "_utf8mb4\\'PENDING\\') or ((`status` = _utf8mb4\\'RUNNING\\') and "
                    + "(`running_operation` = _utf8mb4\\'DISPATCH\\'))) and ((`unknown_since` is "
                    + "null) or (`recovery_mode` = _utf8mb4\\'RETRY\\'))) or ((`status` in "
                    + "(_utf8mb4\\'COMPLETED\\',_utf8mb4\\'CANCELLED\\')) and " + "(`unknown_since` is null)))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_review",
                    "c:(((`review_required_at` is null) and (`review_reason` is null)) or "
                    + "(((`status` = _utf8mb4\\'UNKNOWN\\') or ((`status` = _utf8mb4\\'PENDING\\') "
                    + "and (`unknown_since` is null))) and (`review_required_at` is not null) and "
                    + "(`review_reason` is not null) and (`review_revision` > 0)))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_readiness",
                    "c:(((`readiness_code` is null) or (`status` in "
                    + "(_utf8mb4\\'PENDING\\',_utf8mb4\\'UNKNOWN\\'))) and ((`readiness_code` is "
                    + "null) or (`readiness_code` in (_utf8mb4\\'PROCESS_RUNTIME_NOT_READY\\',_utf8mb"
                    + "4\\'ACTION_NOT_READY\\',_utf8mb4\\'RECONCILE_ACTION_NOT_READY\\'))))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_terminal",
                    "c:(((`status` = _utf8mb4\\'COMPLETED\\') and (`result_envelope` is not null) "
                    + "and (`completed_at` is not null)) or ((`status` = _utf8mb4\\'CANCELLED\\') "
                    + "and (`result_envelope` is null) and (`completed_at` is not null)) or "
                    + "((`status` not in (_utf8mb4\\'COMPLETED\\',_utf8mb4\\'CANCELLED\\')) and "
                    + "(`result_envelope` is null) and (`completed_at` is null)))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_lifetime",
                    "c:((`consumed_at` is null) or (`status` = _utf8mb4\\'COMPLETED\\'))"),
            Map.entry("cf_durable_journal.PRIMARY", "p:run_id,sequence"),
            Map.entry("cf_durable_effect_attempt.PRIMARY", "p:attempt_token"),
            Map.entry("cf_durable_effect_attempt.fk_cf_durable_effect_attempt_run",
                    "f:run_id->cf_durable_run(run_id):r:r"),
            Map.entry("cf_durable_effect_attempt.ck_cf_durable_effect_attempt_operation",
                    "c:(`operation` in (_utf8mb4\\'DISPATCH\\',_utf8mb4\\'RECONCILE\\'))"),
            Map.entry("cf_durable_effect_attempt.ck_cf_durable_effect_attempt_result",
                    "c:(((`result_envelope` is null) and (`result_receipt` is null) and "
                    + "(`recorded_at` is null) and (`conflicting_result` is null)) or "
                    + "((`result_envelope` is not null) and (`result_receipt` in "
                    + "(_utf8mb4\\'ACCEPTED\\',_utf8mb4\\'RETAINED\\',_utf8mb4\\'DIFFERENT\\')) and "
                    + "(`result_receipt` is not null) and (`recorded_at` is not null) and "
                    + "(`started_at` is not null)))"),
            Map.entry("cf_durable_effect_attempt.ck_cf_durable_effect_attempt_payload",
                    "c:(regexp_like(`input_digest`,_utf8mb4\\'^[0-9a-f]{64}$\\',_utf8mb4\\'c\\') "
                    + "and ((`result_envelope` is null) or (length(`result_envelope`) between 5 and "
                    + "4194304)) and ((`conflicting_result` is null) or "
                    + "(length(`conflicting_result`) between 5 and 4194304)))"),
            Map.entry("cf_durable_journal.fk_cf_durable_journal_run", "f:run_id->cf_durable_run(run_id):r:r"),
            Map.entry("cf_durable_journal.ck_cf_durable_journal_sequence", "c:(`sequence` > 0)"),
            Map.entry("cf_durable_journal.ck_cf_durable_journal_type",
                    "c:regexp_like(`fact_type`,_utf8mb4\\'^[A-Z][A-Z0-9_]*$\\',_utf8mb4\\'c\\')"),
            Map.entry("cf_durable_journal.ck_cf_durable_journal_payload",
                    "c:((`fact_envelope` is null) or ((length(`fact_envelope`) between 5 and "
                    + "4194304) and (substr(`fact_envelope`,1,3) = 0x434644)))"),
            Map.entry("cf_durable_outbox.PRIMARY", "p:event_id"),
            Map.entry("cf_durable_outbox.fk_cf_durable_outbox_run", "f:run_id->cf_durable_run(run_id):r:r"),
            Map.entry("cf_durable_outbox.ck_cf_durable_outbox_type",
                    "c:(`event_type` in (_utf8mb4\\'WAIT_COMMITTED\\',_utf8mb4\\'EFFECT_REVIEW_REQU"
                    + "IRED\\',_utf8mb4\\'RUN_SUCCEEDED\\',_utf8mb4\\'RUN_FAILED\\',_utf8mb" + "4\\'RUN_CANCELLED\\'))"),
            Map.entry("cf_durable_outbox.ck_cf_durable_outbox_occurrence",
                    "c:(((`event_type` in (_utf8mb4\\'WAIT_COMMITTED\\',_utf8mb4\\'EFFECT_REVIEW_RE"
                    + "QUIRED\\')) and (`occurrence_id` is not null)) or ((`event_type` in "
                    + "(_utf8mb4\\'RUN_SUCCEEDED\\',_utf8mb4\\'RUN_FAILED\\',_utf8mb4\\'RUN_CANCELLED"
                    + "\\')) and (`occurrence_id` is null)))"),
            Map.entry("cf_durable_outbox.ck_cf_durable_outbox_status",
                    "c:(`status` in (_utf8mb4\\'PENDING\\',_utf8mb4\\'DELIVERING\\',_utf8mb4\\'DELI"
                    + "VERED\\',_utf8mb4\\'ABANDONED\\'))"),
            Map.entry("cf_durable_outbox.ck_cf_durable_outbox_attempts",
                    "c:((`attempt_count` >= 0) and (`revision` >= 0))"),
            Map.entry("cf_durable_outbox.ck_cf_durable_outbox_payload",
                    "c:((length(`payload_envelope`) between 5 and 4194304) and " + "(substr(`payload_envelope`,1,3) = 0x434644))"),
            Map.entry("cf_durable_outbox.ck_cf_durable_outbox_lease",
                    "c:(((`status` = _utf8mb4\\'DELIVERING\\') and (`lease_owner` is not null) and "
                    + "(`lease_token` is not null) and (`lease_until` is not null)) or ((`status` <> "
                    + "_utf8mb4\\'DELIVERING\\') and (`lease_owner` is null) and (`lease_token` is "
                    + "null) and (`lease_until` is null)))"),
            Map.entry("cf_durable_outbox.ck_cf_durable_outbox_terminal",
                    "c:(((`status` in (_utf8mb4\\'DELIVERED\\',_utf8mb4\\'ABANDONED\\')) and "
                    + "(`completed_at` is not null)) or ((`status` not in "
                    + "(_utf8mb4\\'DELIVERED\\',_utf8mb4\\'ABANDONED\\')) and " + "(`completed_at` is null)))"));
    private static final Map<String, String> INDEXES = Map.ofEntries(Map.entry("cf_durable_run.idx_cf_durable_run_"
                    + "purging", "n:purging_started_at,run_id"),
            Map.entry("cf_durable_run.idx_cf_durable_run_dispatch",
                    "n:status,control_state,termination_requested_at,available_at,created_at,run_id"),
            Map.entry("cf_durable_run.idx_cf_durable_run_expired_lease", "n:status,lease_until,run_id"),
            Map.entry("cf_durable_run.idx_cf_durable_run_recent", "n:created_at,run_id"),
            Map.entry("cf_durable_run.idx_cf_durable_run_namespace_recent", "n:namespace,created_at,run_id"),
            Map.entry("cf_durable_run.idx_cf_durable_run_process_recent", "n:namespace,process_code,created_at,run_id"),
            Map.entry("cf_durable_run.idx_cf_durable_run_retention", "n:status,completed_at,run_id"),
            Map.entry("cf_durable_run_recovery_process.idx_cf_durable_run_recovery_process_process_id",
                    "n:process_id,run_id"), Map.entry("cf_durable_wait.uq_cf_durable_wait_token", "u:token_digest"),
            Map.entry("cf_durable_wait.idx_cf_durable_wait_active_run",
                    "n:status,run_id,frontier_id,occurrence_sequence"),
            Map.entry("cf_durable_wait.idx_cf_durable_wait_due", "n:status,due_at,wait_id"),
            Map.entry("cf_durable_wait.idx_cf_durable_wait_resolved_unconsumed",
                    "n:status,consumed_at,run_id,frontier_id,occurrence_sequence"),
            Map.entry("cf_durable_wait.idx_cf_durable_wait_consumed_retention", "n:consumed_at,wait_id"),
            Map.entry("cf_durable_effect.idx_cf_durable_effect_active_run",
                    "n:status,run_id,frontier_id,occurrence_sequence"),
            Map.entry("cf_durable_effect.idx_cf_durable_effect_pending", "n:status,available_at,created_at,effect_id"),
            Map.entry("cf_durable_effect.idx_cf_durable_effect_unknown",
                    "n:status,review_required_at,available_at,created_at,effect_id"),
            Map.entry("cf_durable_effect.idx_cf_durable_effect_expired_lease", "n:status,lease_until,effect_id"),
            Map.entry("cf_durable_effect.idx_cf_durable_effect_review", "n:status,review_required_at,effect_id"),
            Map.entry("cf_durable_effect.idx_cf_durable_effect_completed_unconsumed",
                    "n:status,consumed_at,run_id,frontier_id,occurrence_sequence"),
            Map.entry("cf_durable_effect.idx_cf_durable_effect_consumed_retention", "n:consumed_at,effect_id"),
            Map.entry("cf_durable_effect_attempt.idx_cf_durable_effect_attempt_run", "n:run_id,effect_id,attempt_token"),
            Map.entry("cf_durable_journal.idx_cf_durable_journal_time", "n:occurred_at,run_id,sequence"),
            Map.entry("cf_durable_outbox.idx_cf_durable_outbox_dispatch", "n:status,available_at,created_at,event_id"),
            Map.entry("cf_durable_outbox.idx_cf_durable_outbox_expired_lease", "n:status,lease_until,event_id"),
            Map.entry("cf_durable_outbox.idx_cf_durable_outbox_operator", "n:status,created_at,event_id"),
            Map.entry("cf_durable_outbox.idx_cf_durable_outbox_recent", "n:created_at,event_id"),
            Map.entry("cf_durable_outbox.idx_cf_durable_outbox_occurrence", "n:run_id,event_type,occurrence_id"));
    private static final Map<String, String> TRIGGERS = Map.ofEntries(Map.entry("cf_durable_process.trg_cf_durable_"
                    + "process_immutable", "BEFORE UPDATE"),
            Map.entry("cf_durable_effect_attempt.trg_cf_durable_effect_attempt_guard", "BEFORE UPDATE"),
            Map.entry("cf_durable_emission.trg_cf_durable_emission_immutable", "BEFORE UPDATE"),
            Map.entry("cf_durable_run.trg_cf_durable_stop_guard", "BEFORE UPDATE"),
            Map.entry("cf_durable_journal.trg_cf_durable_journal_append_only", "BEFORE UPDATE"));

    private MySqlSchemaContract() {
    }

    /**
     * Validates the current provider's physical storage contract without applying DDL.
     * Migration-history validation remains the deployment adapter's responsibility.
     *
     * @param dataSource MySQL storage to validate
     */
    public static void validate(DataSource dataSource) {
        try {
            new JdbcConnectionScope(dataSource.getConnection()).execute(connection -> {
                require(connection, COLUMNS,
                        """
                    SELECT CONCAT(c.table_name, '.', c.column_name),
                    CONCAT(LOWER(c.column_type), CASE WHEN c.is_nullable = 'NO' THEN ' NOT NULL' ELSE ' NULL' END,
                    CASE WHEN c.collation_name IS NULL THEN '' ELSE CONCAT(' COLLATE ', c.collation_name) END)
                    FROM information_schema.columns c
                    JOIN information_schema.tables t ON t.table_schema = c.table_schema AND t.table_name = c.table_name
                    WHERE c.table_schema = DATABASE() AND t.engine = 'InnoDB'
                    """);
                require(connection, DEFAULTS,
                        """
                    SELECT CONCAT(table_name, '.', column_name), column_default
                    FROM information_schema.columns WHERE table_schema = DATABASE()
                    """);
                require(connection, CONSTRAINTS,
                        """
                    SELECT CONCAT(c.table_name, '.', c.constraint_name),
                    CONCAT(CASE c.constraint_type WHEN 'PRIMARY KEY' THEN 'p' WHEN 'UNIQUE' THEN 'u'
                    WHEN 'FOREIGN KEY' THEN 'f' ELSE 'c' END,
                    CASE WHEN c.constraint_type = 'CHECK' THEN CONCAT(':', MAX(cc.check_clause))
                    ELSE CONCAT(':', GROUP_CONCAT(k.column_name ORDER BY k.ordinal_position SEPARATOR ',')) END,
                    CASE WHEN c.constraint_type = 'FOREIGN KEY' THEN CONCAT('->', MAX(k.referenced_table_name), '(',
                    GROUP_CONCAT(k.referenced_column_name ORDER BY k.ordinal_position SEPARATOR ','), '):',
                    CASE MAX(r.delete_rule) WHEN 'CASCADE' THEN 'c' WHEN 'RESTRICT' THEN 'r' ELSE '?' END, ':',
                    CASE MAX(r.update_rule) WHEN 'RESTRICT' THEN 'r' ELSE '?' END) ELSE '' END)
                    FROM information_schema.table_constraints c
                    LEFT JOIN information_schema.key_column_usage k
                    ON k.constraint_schema = c.constraint_schema AND k.table_name = c.table_name AND k.constraint_name = c.constraint_name
                    LEFT JOIN information_schema.referential_constraints r
                    ON r.constraint_schema = c.constraint_schema AND r.table_name = c.table_name AND r.constraint_name = c.constraint_name
                    LEFT JOIN information_schema.check_constraints cc
                    ON cc.constraint_schema = c.constraint_schema AND cc.constraint_name = c.constraint_name
                    WHERE c.table_schema = DATABASE() AND c.enforced = 'YES'
                    AND (c.constraint_type <> 'FOREIGN KEY' OR k.referenced_table_schema = DATABASE())
                    GROUP BY c.table_name, c.constraint_name, c.constraint_type
                    """);
                require(connection, INDEXES,
                        """
                    SELECT CONCAT(table_name, '.', index_name),
                    CONCAT(CASE MIN(non_unique) WHEN 0 THEN 'u:' ELSE 'n:' END,
                    GROUP_CONCAT(column_name ORDER BY seq_in_index SEPARATOR ','))
                    FROM information_schema.statistics
                    WHERE table_schema = DATABASE()
                    GROUP BY table_name, index_name
                    HAVING MIN(is_visible) = 'YES' AND MAX(sub_part) IS NULL AND COUNT(column_name) = COUNT(*)
                    """);
                try {
                    requireTriggerMetadata(connection);
                } catch (SQLException failure) {
                    throw new IllegalStateException("CompileFlow Durable MySQL schema is missing or cannot read required "
                            + "object cf_durable_schema_triggers", failure);
                }
                return null;
            });
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot validate the CompileFlow Durable MySQL physical schema", failure);
        }
    }

    private static void requireTriggerMetadata(Connection connection) throws SQLException {
        Map<String, String> actual = new HashMap<>();
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("CALL cf_durable_schema_triggers()")) {
            while (rows.next()) {
                actual.put(rows.getString(1) + "." + rows.getString(2), rows.getString(3) + " " + rows.getString(4));
            }
        }
        requireEntries(TRIGGERS, actual);
    }

    private static void require(Connection connection, Map<String, String> expected, String query) throws SQLException {
        Map<String, String> actual = new HashMap<>();
        try (Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery(query)) {
            while (rows.next()) {
                actual.put(rows.getString(1), rows.getString(2));
            }
        }
        requireEntries(expected, actual);
    }

    private static void requireEntries(Map<String, String> expected, Map<String, String> actual) {
        for (Map.Entry<String, String> requirement : expected.entrySet()) {
            if (!requirement.getValue().equals(actual.get(requirement.getKey()))) {
                throw new IllegalStateException(
                        "CompileFlow Durable MySQL schema is missing or mismatches required object " + requirement.getKey());
            }
        }
    }
}
