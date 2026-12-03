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

import com.alibaba.compileflow.durable.jdbc.JdbcConnectionScope;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.sql.DataSource;

/**
 * Explicit current Postgres storage requirements, independent of Flyway's migration-history validation.
 * Requires permanent logged tables, columns, immediate enforced constraints, usable indexes and active authority triggers.
 * Additional application objects are permitted. This is not a schema migration or SQL-equivalence engine.
 */
public final class PostgresSchemaContract {
    private static final Map<String, String> COLUMNS = Map.ofEntries(Map.entry("cf_durable_process.process_id",
                    "uuid NOT NULL"),
            Map.entry("cf_durable_process.process_code", "character varying(128) NOT NULL COLLATE C"),
            Map.entry("cf_durable_process.model_type", "character varying(16) NOT NULL COLLATE C"),
            Map.entry("cf_durable_process.definition_bytes", "bytea NOT NULL"),
            Map.entry("cf_durable_process.definition_digest", "character(64) NOT NULL COLLATE C"),
            Map.entry("cf_durable_process.registered_at", "timestamp with time zone NOT NULL"),
            Map.entry("cf_durable_run.run_id", "uuid NOT NULL"), Map.entry("cf_durable_run.process_id", "uuid NOT NULL"),
            Map.entry("cf_durable_run.process_code", "character varying(128) NOT NULL COLLATE C"),
            Map.entry("cf_durable_run.namespace", "character varying(128) NOT NULL COLLATE C"),
            Map.entry("cf_durable_run.process_version", "character varying(64) NULL COLLATE C"),
            Map.entry("cf_durable_run.status", "character varying(16) NOT NULL COLLATE C"),
            Map.entry("cf_durable_run.control_state", "character varying(24) NOT NULL COLLATE C"),
            Map.entry("cf_durable_run.control_revision", "bigint NOT NULL"),
            Map.entry("cf_durable_run.available_at", "timestamp with time zone NOT NULL"),
            Map.entry("cf_durable_run.continuation_envelope", "bytea NOT NULL"),
            Map.entry("cf_durable_run.occurrence_sequence", "bigint NOT NULL"),
            Map.entry("cf_durable_run.turn_fault_streak", "integer NOT NULL"),
            Map.entry("cf_durable_run.retry_code", "character varying(64) NULL COLLATE C"),
            Map.entry("cf_durable_run.retry_observed_at", "timestamp with time zone NULL"),
            Map.entry("cf_durable_run.termination_kind", "character varying(16) NULL"),
            Map.entry("cf_durable_run.termination_requested_at", "timestamp with time zone NULL"),
            Map.entry("cf_durable_run.lease_owner", "character varying(128) NULL COLLATE C"),
            Map.entry("cf_durable_run.lease_token", "uuid NULL"),
            Map.entry("cf_durable_run.lease_until", "timestamp with time zone NULL"),
            Map.entry("cf_durable_run.result_envelope", "bytea NULL"),
            Map.entry("cf_durable_run.failure_code", "character varying(128) NULL COLLATE C"),
            Map.entry("cf_durable_run.failure_message", "character varying(2048) NULL COLLATE C"),
            Map.entry("cf_durable_run.created_at", "timestamp with time zone NOT NULL"),
            Map.entry("cf_durable_run.updated_at", "timestamp with time zone NOT NULL"),
            Map.entry("cf_durable_run.purging_started_at", "timestamp with time zone NULL"),
            Map.entry("cf_durable_run.completed_at", "timestamp with time zone NULL"),
            Map.entry("cf_durable_run.emission_required", "boolean NOT NULL"),
            Map.entry("cf_durable_run.last_emission_seq", "bigint NOT NULL"),
            Map.entry("cf_durable_run.final_emission_seq", "bigint NULL"),
            Map.entry("cf_durable_run.emission_sealed_seq", "bigint NULL"),
            Map.entry("cf_durable_run.emission_sealed_at", "timestamp with time zone NULL"),
            Map.entry("cf_durable_run.emission_ack_seq", "bigint NULL"),
            Map.entry("cf_durable_run.stop_mode", "character varying(20) NOT NULL"),
            Map.entry("cf_durable_run.stop_drain_millis", "bigint NULL"),
            Map.entry("cf_durable_run.stop_authorization", "character varying(256) NOT NULL"),
            Map.entry("cf_durable_run.termination_id", "uuid NULL"),
            Map.entry("cf_durable_run.termination_origin", "character varying(32) NULL"),
            Map.entry("cf_durable_run.termination_deadline", "timestamp with time zone NULL"),
            Map.entry("cf_durable_run.unresolved_at_seal", "text NULL"),
            Map.entry("cf_durable_emission.run_id", "uuid NOT NULL"),
            Map.entry("cf_durable_emission.emission_seq", "bigint NOT NULL"),
            Map.entry("cf_durable_emission.schema_id", "character varying(160) NOT NULL COLLATE C"),
            Map.entry("cf_durable_emission.payload", "bytea NOT NULL"),
            Map.entry("cf_durable_emission.digest", "character(64) NOT NULL COLLATE C"),
            Map.entry("cf_durable_run_recovery_process.run_id", "uuid NOT NULL"),
            Map.entry("cf_durable_run_recovery_process.process_id", "uuid NOT NULL"),
            Map.entry("cf_durable_wait.wait_id", "uuid NOT NULL"), Map.entry("cf_durable_wait.run_id", "uuid NOT NULL"),
            Map.entry("cf_durable_wait.occurrence_sequence", "bigint NOT NULL"),
            Map.entry("cf_durable_wait.process_id", "uuid NOT NULL"),
            Map.entry("cf_durable_wait.process_invocation_id", "bigint NOT NULL"),
            Map.entry("cf_durable_wait.frontier_id", "character varying(128) NOT NULL COLLATE C"),
            Map.entry("cf_durable_wait.element_id", "character varying(128) NOT NULL COLLATE C"),
            Map.entry("cf_durable_wait.kind", "character varying(8) NOT NULL COLLATE C"),
            Map.entry("cf_durable_wait.event_name", "character varying(512) NULL COLLATE C"),
            Map.entry("cf_durable_wait.token_digest", "character(64) NULL COLLATE C"),
            Map.entry("cf_durable_wait.due_at", "timestamp with time zone NULL"),
            Map.entry("cf_durable_wait.status", "character varying(12) NOT NULL COLLATE C"),
            Map.entry("cf_durable_wait.resolution_kind", "character varying(10) NULL COLLATE C"),
            Map.entry("cf_durable_wait.result_envelope", "bytea NULL"),
            Map.entry("cf_durable_wait.created_at", "timestamp with time zone NOT NULL"),
            Map.entry("cf_durable_wait.resolved_at", "timestamp with time zone NULL"),
            Map.entry("cf_durable_wait.consumed_at", "timestamp with time zone NULL"),
            Map.entry("cf_durable_effect.effect_id", "uuid NOT NULL"),
            Map.entry("cf_durable_effect.run_id", "uuid NOT NULL"),
            Map.entry("cf_durable_effect.occurrence_sequence", "bigint NOT NULL"),
            Map.entry("cf_durable_effect.process_id", "uuid NOT NULL"),
            Map.entry("cf_durable_effect.process_invocation_id", "bigint NOT NULL"),
            Map.entry("cf_durable_effect.frontier_id", "character varying(128) NOT NULL COLLATE C"),
            Map.entry("cf_durable_effect.element_id", "character varying(128) NOT NULL COLLATE C"),
            Map.entry("cf_durable_effect.recovery_mode", "character varying(12) NOT NULL COLLATE C"),
            Map.entry("cf_durable_effect.max_attempts", "integer NOT NULL"),
            Map.entry("cf_durable_effect.max_reconcile_attempts", "integer NOT NULL"),
            Map.entry("cf_durable_effect.retry_delay_ms", "bigint NULL"),
            Map.entry("cf_durable_effect.recovery_deadline_ms", "bigint NULL"),
            Map.entry("cf_durable_effect.input_envelope", "bytea NOT NULL"),
            Map.entry("cf_durable_effect.result_envelope", "bytea NULL"),
            Map.entry("cf_durable_effect.status", "character varying(12) NOT NULL COLLATE C"),
            Map.entry("cf_durable_effect.running_operation", "character varying(12) NULL COLLATE C"),
            Map.entry("cf_durable_effect.dispatch_attempts", "integer NOT NULL"),
            Map.entry("cf_durable_effect.reconcile_attempts", "integer NOT NULL"),
            Map.entry("cf_durable_effect.available_at", "timestamp with time zone NOT NULL"),
            Map.entry("cf_durable_effect.lease_owner", "character varying(128) NULL COLLATE C"),
            Map.entry("cf_durable_effect.lease_token", "uuid NULL"),
            Map.entry("cf_durable_effect.lease_until", "timestamp with time zone NULL"),
            Map.entry("cf_durable_effect.unknown_since", "timestamp with time zone NULL"),
            Map.entry("cf_durable_effect.readiness_code", "character varying(64) NULL COLLATE C"),
            Map.entry("cf_durable_effect.review_required_at", "timestamp with time zone NULL"),
            Map.entry("cf_durable_effect.review_reason", "character varying(2048) NULL COLLATE C"),
            Map.entry("cf_durable_effect.review_revision", "bigint NOT NULL"),
            Map.entry("cf_durable_effect.resolved_review_revision", "bigint NULL"),
            Map.entry("cf_durable_effect.resolution_decision", "character varying(40) NULL"),
            Map.entry("cf_durable_effect.created_at", "timestamp with time zone NOT NULL"),
            Map.entry("cf_durable_effect.updated_at", "timestamp with time zone NOT NULL"),
            Map.entry("cf_durable_effect.completed_at", "timestamp with time zone NULL"),
            Map.entry("cf_durable_effect.consumed_at", "timestamp with time zone NULL"),
            Map.entry("cf_durable_effect_attempt.attempt_token", "uuid NOT NULL"),
            Map.entry("cf_durable_effect_attempt.run_id", "uuid NOT NULL"),
            Map.entry("cf_durable_effect_attempt.effect_id", "uuid NOT NULL"),
            Map.entry("cf_durable_effect_attempt.process_id", "uuid NOT NULL"),
            Map.entry("cf_durable_effect_attempt.frontier_id", "character varying(128) NOT NULL COLLATE C"),
            Map.entry("cf_durable_effect_attempt.element_id", "character varying(128) NOT NULL COLLATE C"),
            Map.entry("cf_durable_effect_attempt.operation", "character varying(12) NOT NULL COLLATE C"),
            Map.entry("cf_durable_effect_attempt.input_digest", "character(64) NOT NULL COLLATE C"),
            Map.entry("cf_durable_effect_attempt.result_envelope", "bytea NULL"),
            Map.entry("cf_durable_effect_attempt.conflicting_result", "bytea NULL"),
            Map.entry("cf_durable_effect_attempt.issued_at", "timestamp with time zone NOT NULL"),
            Map.entry("cf_durable_effect_attempt.started_at", "timestamp with time zone NULL"),
            Map.entry("cf_durable_effect_attempt.not_executed_at", "timestamp with time zone NULL"),
            Map.entry("cf_durable_effect_attempt.recorded_at", "timestamp with time zone NULL"),
            Map.entry("cf_durable_effect_attempt.result_receipt", "character varying(12) NULL COLLATE C"),
            Map.entry("cf_durable_journal.run_id", "uuid NOT NULL"),
            Map.entry("cf_durable_journal.sequence", "bigint NOT NULL"),
            Map.entry("cf_durable_journal.fact_type", "character varying(64) NOT NULL COLLATE C"),
            Map.entry("cf_durable_journal.fact_envelope", "bytea NULL"),
            Map.entry("cf_durable_journal.occurred_at", "timestamp with time zone NOT NULL"),
            Map.entry("cf_durable_outbox.event_id", "uuid NOT NULL"),
            Map.entry("cf_durable_outbox.run_id", "uuid NOT NULL"),
            Map.entry("cf_durable_outbox.event_type", "character varying(32) NOT NULL COLLATE C"),
            Map.entry("cf_durable_outbox.occurrence_id", "uuid NULL"),
            Map.entry("cf_durable_outbox.payload_envelope", "bytea NOT NULL"),
            Map.entry("cf_durable_outbox.status", "character varying(12) NOT NULL COLLATE C"),
            Map.entry("cf_durable_outbox.attempt_count", "integer NOT NULL"),
            Map.entry("cf_durable_outbox.revision", "bigint NOT NULL"),
            Map.entry("cf_durable_outbox.available_at", "timestamp with time zone NOT NULL"),
            Map.entry("cf_durable_outbox.lease_owner", "character varying(128) NULL COLLATE C"),
            Map.entry("cf_durable_outbox.lease_token", "uuid NULL"),
            Map.entry("cf_durable_outbox.lease_until", "timestamp with time zone NULL"),
            Map.entry("cf_durable_outbox.created_at", "timestamp with time zone NOT NULL"),
            Map.entry("cf_durable_outbox.completed_at", "timestamp with time zone NULL"));
    private static final Map<String, String> DEFAULTS = Map.ofEntries(Map.entry("cf_durable_process.registered_at",
                    "clock_timestamp()"), Map.entry("cf_durable_run.status", "'RUNNABLE'::character varying"),
            Map.entry("cf_durable_run.control_state", "'ACTIVE'::character varying"),
            Map.entry("cf_durable_run.control_revision", "0"), Map.entry("cf_durable_run.emission_required", "false"),
            Map.entry("cf_durable_run.last_emission_seq", "0"),
            Map.entry("cf_durable_run.stop_mode", "'WAIT_CONFIRMED'::character varying"),
            Map.entry("cf_durable_run.stop_authorization", "'kernel-default'::character varying"),
            Map.entry("cf_durable_run.available_at", "clock_timestamp()"),
            Map.entry("cf_durable_run.occurrence_sequence", "0"), Map.entry("cf_durable_run.turn_fault_streak", "0"),
            Map.entry("cf_durable_run.created_at", "clock_timestamp()"),
            Map.entry("cf_durable_run.updated_at", "clock_timestamp()"),
            Map.entry("cf_durable_wait.status", "'ACTIVE'::character varying"),
            Map.entry("cf_durable_wait.created_at", "clock_timestamp()"),
            Map.entry("cf_durable_effect.status", "'PENDING'::character varying"),
            Map.entry("cf_durable_effect.dispatch_attempts", "0"),
            Map.entry("cf_durable_effect.reconcile_attempts", "0"),
            Map.entry("cf_durable_effect.available_at", "clock_timestamp()"),
            Map.entry("cf_durable_effect.review_revision", "0"),
            Map.entry("cf_durable_effect.created_at", "clock_timestamp()"),
            Map.entry("cf_durable_effect.updated_at", "clock_timestamp()"),
            Map.entry("cf_durable_effect_attempt.issued_at", "clock_timestamp()"),
            Map.entry("cf_durable_journal.occurred_at", "clock_timestamp()"),
            Map.entry("cf_durable_outbox.status", "'PENDING'::character varying"),
            Map.entry("cf_durable_outbox.attempt_count", "0"), Map.entry("cf_durable_outbox.revision", "0"),
            Map.entry("cf_durable_outbox.available_at", "clock_timestamp()"),
            Map.entry("cf_durable_outbox.created_at", "clock_timestamp()"));
    private static final Map<String, String> CONSTRAINTS = Map.ofEntries(Map.entry("cf_durable_process.cf_durable_"
                    + "process_pkey", "p:process_id"),
            Map.entry("cf_durable_process.ck_cf_durable_process_code",
                    "c:(((process_code)::text <> ''::text) AND (btrim((process_code)::text) = (process_code)::text))"),
            Map.entry("cf_durable_process.ck_cf_durable_process_model_type",
                    "c:((model_type)::text = ANY ((ARRAY['TBBPM'::character varying, 'BPMN'::character " + "varying])::text[]))"),
            Map.entry("cf_durable_process.ck_cf_durable_process_digest",
                    "c:(definition_digest ~ '^[0-9a-f]{64}$'::text)"),
            Map.entry("cf_durable_process.ck_cf_durable_process_definition",
                    "c:((octet_length(definition_bytes) >= 1) AND (octet_length(definition_bytes) <= 4194304))"),
            Map.entry("cf_durable_process.uq_cf_durable_process_definition_digest", "u:definition_digest"),
            Map.entry("cf_durable_run.cf_durable_run_pkey", "p:run_id"),
            Map.entry("cf_durable_run.fk_cf_durable_run_root_process",
                    "f:process_id->cf_durable_process(process_id):r:r"),
            Map.entry("cf_durable_run.ck_cf_durable_run_process_identity",
                    "c:(((namespace)::text <> ''::text) AND (btrim((namespace)::text) = (namespace)::text) AND "
                    + "((process_code)::text <> ''::text) AND (btrim((process_code)::text) = (process_code)::text) AND "
                    + "((process_version IS NULL) OR (((process_version)::text <> ''::text) AND "
                    + "(btrim((process_version)::text) = (process_version)::text))))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_purging",
                    "c:((purging_started_at IS NULL) OR ((status)::text = ANY ((ARRAY['SUCCEEDED'::character varying, "
                    + "'FAILED'::character varying, 'CANCELLED'::character varying])::text[])))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_status",
                    "c:((status)::text = ANY ((ARRAY['RUNNABLE'::character varying, 'RUNNING'::character varying, "
                    + "'WAITING'::character varying, 'SUCCEEDED'::character varying, 'FAILED'::character varying, "
                    + "'CANCELLED'::character varying])::text[]))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_control",
                    "c:(((control_state)::text = ANY ((ARRAY['ACTIVE'::character varying, 'PAUSE_REQUESTED'::character "
                    + "varying, 'PAUSED'::character varying])::text[])) AND (((status)::text <> 'RUNNING'::text) OR "
                    + "((control_state)::text <> 'PAUSED'::text)) AND (((status)::text <> ALL "
                    + "((ARRAY['SUCCEEDED'::character varying, 'FAILED'::character varying, 'CANCELLED'::character "
                    + "varying])::text[])) OR ((control_state)::text = 'ACTIVE'::text)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_counters",
                    "c:((control_revision >= 0) AND (occurrence_sequence >= 0) AND (turn_fault_streak >= 0))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_retry",
                    "c:(((turn_fault_streak = 0) AND (retry_code IS NULL) AND (retry_observed_at IS NULL)) OR "
                    + "(((status)::text = ANY ((ARRAY['RUNNABLE'::character varying, 'RUNNING'::character "
                    + "varying])::text[])) AND (turn_fault_streak > 0) AND (retry_code IS NOT NULL) AND (retry_observed_at "
                    + "IS NOT NULL)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_retry_taxonomy",
                    "c:((retry_code IS NULL) OR ((retry_code)::text = ANY ((ARRAY['TURN_EXECUTION_FAULT'::character "
                    + "varying, 'CONTINUATION_INVALID'::character varying, "
                    + "'OCCURRENCE_RESULT_INVALID'::character varying, 'PUBLICATION_SEAL_UNSUPPORTED'::character "
                    + "varying, 'PUBLICATION_CLOSED'::character varying])::text[])))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_continuation",
                    "c:(((octet_length(continuation_envelope) >= 5) AND (octet_length(continuation_envelope) <= 4194304)) "
                    + "AND (SUBSTRING(continuation_envelope FROM 1 FOR 3) = decode('434644'::text, 'hex'::text)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_result",
                    "c:((result_envelope IS NULL) OR (((octet_length(result_envelope) >= 5) AND "
                    + "(octet_length(result_envelope) <= 4194304)) AND (SUBSTRING(result_envelope FROM 1 FOR 3) = "
                    + "decode('434644'::text, 'hex'::text))))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_lease",
                    "c:((((status)::text = 'RUNNING'::text) AND (lease_owner IS NOT NULL) AND (lease_token IS NOT NULL) "
                    + "AND (lease_until IS NOT NULL)) OR (((status)::text <> 'RUNNING'::text) AND (lease_owner IS NULL) AND "
                    + "(lease_token IS NULL) AND (lease_until IS NULL)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_terminal",
                    "c:((((status)::text = ANY ((ARRAY['SUCCEEDED'::character varying, 'FAILED'::character varying, "
                    + "'CANCELLED'::character varying])::text[])) AND (completed_at IS NOT NULL)) OR (((status)::text <> "
                    + "ALL ((ARRAY['SUCCEEDED'::character varying, 'FAILED'::character varying, 'CANCELLED'::character "
                    + "varying])::text[])) AND (completed_at IS NULL)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_termination",
                    "c:(((termination_kind IS NULL) AND (termination_requested_at IS NULL)) OR ((termination_kind IS NOT "
                    + "NULL) AND ((termination_kind)::text = ANY ((ARRAY['CANCELLED'::character varying, "
                    + "'FAILED'::character varying])::text[])) AND (termination_requested_at IS NOT NULL)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_terminal_intent",
                    "c:(((status)::text <> ALL ((ARRAY['SUCCEEDED'::character varying, 'CANCELLED'::character varying, "
                    + "'FAILED'::character varying])::text[])) OR (((status)::text = 'SUCCEEDED'::text) AND "
                    + "(termination_kind IS NULL)) OR (((status)::text = ANY ((ARRAY['CANCELLED'::character varying, "
                    + "'FAILED'::character varying])::text[])) AND (termination_kind IS NOT NULL) AND "
                    + "((termination_kind)::text = (status)::text)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_failure",
                    "c:(((termination_kind IS NOT NULL) AND ((termination_kind)::text = 'FAILED'::text) AND (failure_code "
                    + "IS NOT NULL) AND ((failure_code)::text <> ''::text) AND (failure_message IS NOT NULL) AND "
                    + "((failure_message)::text <> ''::text)) OR (((termination_kind IS NULL) OR ((termination_kind)::text "
                    + "= 'CANCELLED'::text)) AND (failure_code IS NULL) AND (failure_message IS NULL)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_emission_seal_shape",
                    "c:((emission_sealed_seq IS NULL) = (emission_sealed_at IS NULL))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_emission_seal_boundary",
                    "c:((emission_sealed_seq IS NULL) OR ((emission_sealed_seq >= 0) AND "
                    + "(emission_sealed_seq = last_emission_seq)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_emission_final_seal",
                    "c:((final_emission_seq IS NULL) OR ((emission_sealed_seq IS NOT NULL) AND "
                    + "(final_emission_seq = emission_sealed_seq)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_emission",
                    "c:((last_emission_seq >= 0) AND ((final_emission_seq IS NULL) OR ((final_emission_seq = "
                    + "last_emission_seq) AND ((status)::text = ANY ((ARRAY['SUCCEEDED'::character varying, "
                    + "'FAILED'::character varying, 'CANCELLED'::character varying])::text[])))) AND ((emission_ack_seq IS "
                    + "NULL) OR ((final_emission_seq IS NOT NULL) AND (emission_ack_seq = final_emission_seq))))"),
            Map.entry("cf_durable_run.ck_cf_durable_stop_policy",
                    "c:((((stop_mode)::text = 'WAIT_CONFIRMED'::text) AND (stop_drain_millis IS NULL) AND "
                    + "(termination_deadline IS NULL) AND (unresolved_at_seal IS NULL)) OR (((stop_mode)::text = "
                    + "'BOUNDED_DRAIN'::text) AND ((stop_drain_millis >= 1) AND (stop_drain_millis <= 86400000)) AND "
                    + "(stop_drain_millis IS NOT NULL) AND (((termination_kind IS NULL) AND (termination_deadline IS NULL)) "
                    + "OR ((termination_kind IS NOT NULL) AND (termination_deadline IS NOT NULL)))))"),
            Map.entry("cf_durable_run.ck_cf_durable_stop_identity",
                    "c:(((termination_kind IS NULL) AND (termination_id IS NULL) AND (termination_origin IS NULL)) OR "
                    + "((termination_kind IS NOT NULL) AND (termination_id IS NOT NULL) AND (termination_origin IS NOT "
                    + "NULL)))"), Map.entry("cf_durable_emission.cf_durable_emission_pkey", "p:run_id,emission_seq"),
            Map.entry("cf_durable_emission.fk_cf_durable_emission_run", "f:run_id->cf_durable_run(run_id):r:r"),
            Map.entry("cf_durable_emission.ck_cf_durable_emission_sequence", "c:(emission_seq > 0)"),
            Map.entry("cf_durable_emission.ck_cf_durable_emission_payload",
                    "c:((octet_length(payload) >= 5) AND (octet_length(payload) <= 4194304))"),
            Map.entry("cf_durable_emission.ck_cf_durable_emission_digest", "c:(digest ~ '^[0-9a-f]{64}$'::text)"),
            Map.entry("cf_durable_run_recovery_process.cf_durable_run_recovery_process_run_id_fkey",
                    "f:run_id->cf_durable_run(run_id):r:r"),
            Map.entry("cf_durable_run_recovery_process.cf_durable_run_recovery_process_process_id_fkey",
                    "f:process_id->cf_durable_process(process_id):r:r"),
            Map.entry("cf_durable_run_recovery_process.cf_durable_run_recovery_process_pkey", "p:run_id,process_id"),
            Map.entry("cf_durable_wait.cf_durable_wait_pkey", "p:wait_id"),
            Map.entry("cf_durable_wait.cf_durable_wait_run_id_fkey", "f:run_id->cf_durable_run(run_id):r:r"),
            Map.entry("cf_durable_wait.cf_durable_wait_process_id_fkey",
                    "f:process_id->cf_durable_process(process_id):r:r"),
            Map.entry("cf_durable_wait.uq_cf_durable_wait_position", "u:run_id,occurrence_sequence"),
            Map.entry("cf_durable_wait.fk_cf_durable_wait_recovery_process",
                    "f:run_id,process_id->cf_durable_run_recovery_process(run_id,process_id):r:r"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_sequence", "c:(occurrence_sequence > 0)"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_invocation", "c:(process_invocation_id >= 0)"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_frontier", "c:((frontier_id)::text <> ''::text)"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_kind",
                    "c:((kind)::text = ANY ((ARRAY['EXTERNAL'::character varying, 'TIMER'::character varying])::text[]))"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_status",
                    "c:((status)::text = ANY ((ARRAY['ACTIVE'::character varying, 'RESOLVED'::character varying, "
                    + "'CANCELLED'::character varying])::text[]))"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_shape",
                    "c:((((kind)::text = 'EXTERNAL'::text) AND ((event_name IS NULL) OR ((event_name)::text <> ''::text)) "
                    + "AND (token_digest IS NOT NULL) AND (token_digest ~ '^[0-9a-f]{64}$'::text)) OR (((kind)::text = "
                    + "'TIMER'::text) AND (event_name IS NULL) AND (token_digest IS NULL) AND (due_at IS NOT NULL)))"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_result",
                    "c:((((status)::text = 'ACTIVE'::text) AND (resolution_kind IS NULL) AND (result_envelope IS NULL) "
                    + "AND (resolved_at IS NULL)) OR (((status)::text = 'RESOLVED'::text) AND (resolution_kind IS NOT NULL) "
                    + "AND (result_envelope IS NOT NULL) AND (resolved_at IS NOT NULL) AND ((((kind)::text = "
                    + "'EXTERNAL'::text) AND ((resolution_kind)::text = ANY ((ARRAY['COMPLETED'::character varying, "
                    + "'TIMED_OUT'::character varying])::text[]))) OR (((kind)::text = 'TIMER'::text) AND "
                    + "((resolution_kind)::text = 'FIRED'::text)))) OR (((status)::text = 'CANCELLED'::text) AND "
                    + "(resolution_kind IS NULL) AND (result_envelope IS NULL) AND (resolved_at IS NOT NULL)))"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_payload",
                    "c:((result_envelope IS NULL) OR (((octet_length(result_envelope) >= 5) AND "
                    + "(octet_length(result_envelope) <= 4194304)) AND (SUBSTRING(result_envelope FROM 1 FOR 3) = "
                    + "decode('434644'::text, 'hex'::text))))"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_lifetime",
                    "c:((((resolution_kind)::text <> 'TIMED_OUT'::text) OR ((due_at IS NOT NULL) AND (resolved_at >= due_at))) "
                    + "AND (((resolution_kind)::text <> 'FIRED'::text) OR ((due_at IS NOT NULL) AND (resolved_at >= due_at))) "
                    + "AND ((consumed_at IS NULL) OR ((status)::text = 'RESOLVED'::text)))"),
            Map.entry("cf_durable_effect.cf_durable_effect_pkey", "p:effect_id"),
            Map.entry("cf_durable_effect.cf_durable_effect_run_id_fkey", "f:run_id->cf_durable_run(run_id):r:r"),
            Map.entry("cf_durable_effect.cf_durable_effect_process_id_fkey",
                    "f:process_id->cf_durable_process(process_id):r:r"),
            Map.entry("cf_durable_effect.uq_cf_durable_effect_position", "u:run_id,occurrence_sequence"),
            Map.entry("cf_durable_effect.fk_cf_durable_effect_recovery_process",
                    "f:run_id,process_id->cf_durable_run_recovery_process(run_id,process_id):r:r"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_sequence", "c:(occurrence_sequence > 0)"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_invocation", "c:(process_invocation_id >= 0)"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_frontier", "c:((frontier_id)::text <> ''::text)"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_status",
                    "c:((status)::text = ANY ((ARRAY['PENDING'::character varying, 'RUNNING'::character varying, "
                    + "'UNKNOWN'::character varying, 'COMPLETED'::character varying, 'CANCELLED'::character "
                    + "varying])::text[]))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_operation",
                    "c:((running_operation IS NULL) OR ((running_operation)::text = ANY ((ARRAY['DISPATCH'::character "
                    + "varying, 'RECONCILE'::character varying])::text[])))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_resolution",
                    "c:(((resolved_review_revision IS NULL) AND (resolution_decision IS NULL)) OR "
                    + "((resolved_review_revision IS NOT NULL) AND (resolved_review_revision >= 0) AND "
                    + "(resolved_review_revision <= review_revision) AND (resolution_decision IS NOT NULL) AND "
                    + "((resolution_decision)::text = ANY ((ARRAY['CONFIRM_SUCCEEDED'::character varying, "
                    + "'CONFIRM_NOT_EXECUTED_RETRY'::character varying, 'FAIL_RUN'::character varying])::text[]))))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_counters",
                    "c:((dispatch_attempts >= 0) AND (reconcile_attempts >= 0) AND (review_revision >= 0))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_recovery",
                    "c:(((max_attempts >= 1) AND (max_attempts <= 100)) AND ((max_reconcile_attempts >= 0) AND "
                    + "(max_reconcile_attempts <= 1000)) AND ((retry_delay_ms IS NULL) OR ((retry_delay_ms >= 1) AND "
                    + "(retry_delay_ms <= 86400000))) AND ((recovery_deadline_ms IS NULL) OR ((recovery_deadline_ms >= 1) "
                    + "AND (recovery_deadline_ms <= '2592000000'::bigint))) AND ((((recovery_mode)::text = 'MANUAL'::text) "
                    + "AND (max_attempts = 1) AND (max_reconcile_attempts = 0) AND (retry_delay_ms IS NULL) AND "
                    + "(recovery_deadline_ms IS NULL)) OR (((recovery_mode)::text = 'RETRY'::text) AND (max_attempts >= 2) "
                    + "AND (max_reconcile_attempts = 0) AND (retry_delay_ms IS NOT NULL)) OR (((recovery_mode)::text = "
                    + "'RECONCILE'::text) AND (max_reconcile_attempts > 0) AND (retry_delay_ms IS NOT NULL))))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_payload",
                    "c:(((octet_length(input_envelope) >= 5) AND (octet_length(input_envelope) <= 4194304)) AND "
                    + "(SUBSTRING(input_envelope FROM 1 FOR 3) = decode('434644'::text, 'hex'::text)) AND ((result_envelope "
                    + "IS NULL) OR (((octet_length(result_envelope) >= 5) AND (octet_length(result_envelope) <= 4194304)) "
                    + "AND (SUBSTRING(result_envelope FROM 1 FOR 3) = decode('434644'::text, 'hex'::text)))))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_lease",
                    "c:((((status)::text = 'RUNNING'::text) AND (running_operation IS NOT NULL) AND (lease_owner IS NOT "
                    + "NULL) AND (lease_token IS NOT NULL) AND (lease_until IS NOT NULL)) OR (((status)::text <> "
                    + "'RUNNING'::text) AND (running_operation IS NULL) AND (lease_owner IS NULL) AND (lease_token IS NULL) "
                    + "AND (lease_until IS NULL)))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_unknown",
                    "c:((((status)::text = 'UNKNOWN'::text) AND (unknown_since IS NOT NULL)) OR (((status)::text = "
                    + "'RUNNING'::text) AND ((running_operation)::text = 'RECONCILE'::text) AND (unknown_since IS NOT "
                    + "NULL)) OR ((((status)::text = 'PENDING'::text) OR (((status)::text = 'RUNNING'::text) AND "
                    + "((running_operation)::text = 'DISPATCH'::text))) AND ((unknown_since IS NULL) OR "
                    + "((recovery_mode)::text = 'RETRY'::text))) OR (((status)::text = ANY ((ARRAY['COMPLETED'::character "
                    + "varying, 'CANCELLED'::character varying])::text[])) AND (unknown_since IS NULL)))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_review",
                    "c:(((review_required_at IS NULL) AND (review_reason IS NULL)) OR ((((status)::text = "
                    + "'UNKNOWN'::text) OR (((status)::text = 'PENDING'::text) AND (unknown_since IS NULL))) AND "
                    + "(review_required_at IS NOT NULL) AND (review_reason IS NOT NULL) AND (review_revision > 0)))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_readiness",
                    "c:(((readiness_code IS NULL) OR ((status)::text = ANY ((ARRAY['PENDING'::character varying, "
                    + "'UNKNOWN'::character varying])::text[]))) AND ((readiness_code IS NULL) OR ((readiness_code)::text = "
                    + "ANY ((ARRAY['PROCESS_RUNTIME_NOT_READY'::character varying, 'ACTION_NOT_READY'::character varying, "
                    + "'RECONCILE_ACTION_NOT_READY'::character varying])::text[]))))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_terminal",
                    "c:((((status)::text = 'COMPLETED'::text) AND (result_envelope IS NOT NULL) AND (completed_at IS NOT "
                    + "NULL)) OR (((status)::text = 'CANCELLED'::text) AND (result_envelope IS NULL) AND (completed_at IS "
                    + "NOT NULL)) OR (((status)::text <> ALL ((ARRAY['COMPLETED'::character varying, 'CANCELLED'::character "
                    + "varying])::text[])) AND (result_envelope IS NULL) AND (completed_at IS NULL)))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_lifetime",
                    "c:((consumed_at IS NULL) OR ((status)::text = 'COMPLETED'::text))"),
            Map.entry("cf_durable_effect_attempt.pk_cf_durable_effect_attempt", "p:attempt_token"),
            Map.entry("cf_durable_effect_attempt.fk_cf_durable_effect_attempt_run",
                    "f:run_id->cf_durable_run(run_id):r:r"),
            Map.entry("cf_durable_effect_attempt.ck_cf_durable_effect_attempt_operation",
                    "c:((operation)::text = ANY ((ARRAY['DISPATCH'::character varying, 'RECONCILE'::character " + "varying])::text[]))"),
            Map.entry("cf_durable_effect_attempt.ck_cf_durable_effect_attempt_result",
                    "c:(((result_envelope IS NULL) AND (result_receipt IS NULL) AND (recorded_at IS NULL) AND "
                    + "(conflicting_result IS NULL)) OR ((result_envelope IS NOT NULL) AND ((result_receipt)::text = ANY "
                    + "((ARRAY['ACCEPTED'::character varying, 'RETAINED'::character varying, 'DIFFERENT'::character "
                    + "varying])::text[])) AND (result_receipt IS NOT NULL) AND (recorded_at IS NOT NULL) AND (started_at "
                    + "IS NOT NULL)))"),
            Map.entry("cf_durable_effect_attempt.ck_cf_durable_effect_attempt_payload",
                    "c:((input_digest ~ '^[0-9a-f]{64}$'::text) AND ((result_envelope IS NULL) OR "
                    + "((octet_length(result_envelope) >= 5) AND (octet_length(result_envelope) <= 4194304))) AND "
                    + "((conflicting_result IS NULL) OR ((octet_length(conflicting_result) >= 5) AND "
                    + "(octet_length(conflicting_result) <= 4194304))))"),
            Map.entry("cf_durable_journal.cf_durable_journal_run_id_fkey", "f:run_id->cf_durable_run(run_id):r:r"),
            Map.entry("cf_durable_journal.pk_cf_durable_journal", "p:run_id,sequence"),
            Map.entry("cf_durable_journal.ck_cf_durable_journal_sequence", "c:(sequence > 0)"),
            Map.entry("cf_durable_journal.ck_cf_durable_journal_type",
                    "c:((fact_type)::text ~ '^[A-Z][A-Z0-9_]*$'::text)"),
            Map.entry("cf_durable_journal.ck_cf_durable_journal_payload",
                    "c:((fact_envelope IS NULL) OR (((octet_length(fact_envelope) >= 5) AND (octet_length(fact_envelope) "
                    + "<= 4194304)) AND (SUBSTRING(fact_envelope FROM 1 FOR 3) = decode('434644'::text, 'hex'::text))))"),
            Map.entry("cf_durable_outbox.cf_durable_outbox_pkey", "p:event_id"),
            Map.entry("cf_durable_outbox.cf_durable_outbox_run_id_fkey", "f:run_id->cf_durable_run(run_id):r:r"),
            Map.entry("cf_durable_outbox.ck_cf_durable_outbox_type",
                    "c:((event_type)::text = ANY ((ARRAY['WAIT_COMMITTED'::character varying, "
                    + "'EFFECT_REVIEW_REQUIRED'::character varying, 'RUN_SUCCEEDED'::character varying, "
                    + "'RUN_FAILED'::character varying, 'RUN_CANCELLED'::character varying])::text[]))"),
            Map.entry("cf_durable_outbox.ck_cf_durable_outbox_occurrence",
                    "c:((((event_type)::text = ANY ((ARRAY['WAIT_COMMITTED'::character varying, "
                    + "'EFFECT_REVIEW_REQUIRED'::character varying])::text[])) AND (occurrence_id IS NOT NULL)) OR "
                    + "(((event_type)::text = ANY ((ARRAY['RUN_SUCCEEDED'::character varying, 'RUN_FAILED'::character "
                    + "varying, 'RUN_CANCELLED'::character varying])::text[])) AND (occurrence_id IS NULL)))"),
            Map.entry("cf_durable_outbox.ck_cf_durable_outbox_status",
                    "c:((status)::text = ANY ((ARRAY['PENDING'::character varying, 'DELIVERING'::character varying, "
                    + "'DELIVERED'::character varying, 'ABANDONED'::character varying])::text[]))"),
            Map.entry("cf_durable_outbox.ck_cf_durable_outbox_attempts", "c:((attempt_count >= 0) AND (revision >= 0))"),
            Map.entry("cf_durable_outbox.ck_cf_durable_outbox_payload",
                    "c:(((octet_length(payload_envelope) >= 5) AND (octet_length(payload_envelope) <= 4194304)) AND "
                    + "(SUBSTRING(payload_envelope FROM 1 FOR 3) = decode('434644'::text, 'hex'::text)))"),
            Map.entry("cf_durable_outbox.ck_cf_durable_outbox_lease",
                    "c:((((status)::text = 'DELIVERING'::text) AND (lease_owner IS NOT NULL) AND (lease_token IS NOT "
                    + "NULL) AND (lease_until IS NOT NULL)) OR (((status)::text <> 'DELIVERING'::text) AND (lease_owner IS "
                    + "NULL) AND (lease_token IS NULL) AND (lease_until IS NULL)))"),
            Map.entry("cf_durable_outbox.ck_cf_durable_outbox_terminal",
                    "c:((((status)::text = ANY ((ARRAY['DELIVERED'::character varying, 'ABANDONED'::character "
                    + "varying])::text[])) AND (completed_at IS NOT NULL)) OR (((status)::text <> ALL "
                    + "((ARRAY['DELIVERED'::character varying, 'ABANDONED'::character varying])::text[])) AND (completed_at "
                    + "IS NULL)))"));
    // Official pg_dump/restore rewrites these fixed expressions in PostgreSQL 16-18.
    // Keep the exact observed forms; literal content and Boolean grouping remain significant.
    private static final Map<String, String> RESTORED_EXPRESSIONS = Map.ofEntries(Map.entry("cf_durable_effect.ck_cf_"
                    + "durable_effect_operation",
                    "c:((running_operation IS NULL) OR ((running_operation)::text = ANY (ARRAY[('DISPATCH'::character "
                    + "varying)::text, ('RECONCILE'::character varying)::text])))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_payload",
                    "c:((octet_length(input_envelope) >= 5) AND (octet_length(input_envelope) <= 4194304) AND "
                    + "(SUBSTRING(input_envelope FROM 1 FOR 3) = decode('434644'::text, 'hex'::text)) AND ((result_envelope "
                    + "IS NULL) OR ((octet_length(result_envelope) >= 5) AND (octet_length(result_envelope) <= 4194304) AND "
                    + "(SUBSTRING(result_envelope FROM 1 FOR 3) = decode('434644'::text, 'hex'::text)))))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_readiness",
                    "c:(((readiness_code IS NULL) OR ((status)::text = ANY (ARRAY[('PENDING'::character varying)::text, "
                    + "('UNKNOWN'::character varying)::text]))) AND ((readiness_code IS NULL) OR ((readiness_code)::text = "
                    + "ANY (ARRAY[('PROCESS_RUNTIME_NOT_READY'::character varying)::text, ('ACTION_NOT_READY'::character "
                    + "varying)::text, ('RECONCILE_ACTION_NOT_READY'::character varying)::text]))))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_recovery",
                    "c:((max_attempts >= 1) AND (max_attempts <= 100) AND ((max_reconcile_attempts >= 0) AND "
                    + "(max_reconcile_attempts <= 1000)) AND ((retry_delay_ms IS NULL) OR ((retry_delay_ms >= 1) AND "
                    + "(retry_delay_ms <= 86400000))) AND ((recovery_deadline_ms IS NULL) OR ((recovery_deadline_ms >= 1) "
                    + "AND (recovery_deadline_ms <= '2592000000'::bigint))) AND ((((recovery_mode)::text = 'MANUAL'::text) "
                    + "AND (max_attempts = 1) AND (max_reconcile_attempts = 0) AND (retry_delay_ms IS NULL) AND "
                    + "(recovery_deadline_ms IS NULL)) OR (((recovery_mode)::text = 'RETRY'::text) AND (max_attempts >= 2) "
                    + "AND (max_reconcile_attempts = 0) AND (retry_delay_ms IS NOT NULL)) OR (((recovery_mode)::text = "
                    + "'RECONCILE'::text) AND (max_reconcile_attempts > 0) AND (retry_delay_ms IS NOT NULL))))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_resolution",
                    "c:(((resolved_review_revision IS NULL) AND (resolution_decision IS NULL)) OR "
                    + "((resolved_review_revision IS NOT NULL) AND (resolved_review_revision >= 0) AND "
                    + "(resolved_review_revision <= review_revision) AND (resolution_decision IS NOT NULL) AND "
                    + "((resolution_decision)::text = ANY (ARRAY[('CONFIRM_SUCCEEDED'::character varying)::text, "
                    + "('CONFIRM_NOT_EXECUTED_RETRY'::character varying)::text, ('FAIL_RUN'::character varying)::text]))))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_status",
                    "c:((status)::text = ANY (ARRAY[('PENDING'::character varying)::text, ('RUNNING'::character "
                    + "varying)::text, ('UNKNOWN'::character varying)::text, ('COMPLETED'::character varying)::text, "
                    + "('CANCELLED'::character varying)::text]))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_terminal",
                    "c:((((status)::text = 'COMPLETED'::text) AND (result_envelope IS NOT NULL) AND (completed_at IS NOT "
                    + "NULL)) OR (((status)::text = 'CANCELLED'::text) AND (result_envelope IS NULL) AND (completed_at IS "
                    + "NOT NULL)) OR (((status)::text <> ALL (ARRAY[('COMPLETED'::character varying)::text, "
                    + "('CANCELLED'::character varying)::text])) AND (result_envelope IS NULL) AND (completed_at IS NULL)))"),
            Map.entry("cf_durable_effect.ck_cf_durable_effect_unknown",
                    "c:((((status)::text = 'UNKNOWN'::text) AND (unknown_since IS NOT NULL)) OR (((status)::text = "
                    + "'RUNNING'::text) AND ((running_operation)::text = 'RECONCILE'::text) AND (unknown_since IS NOT "
                    + "NULL)) OR ((((status)::text = 'PENDING'::text) OR (((status)::text = 'RUNNING'::text) AND "
                    + "((running_operation)::text = 'DISPATCH'::text))) AND ((unknown_since IS NULL) OR "
                    + "((recovery_mode)::text = 'RETRY'::text))) OR (((status)::text = ANY (ARRAY[('COMPLETED'::character "
                    + "varying)::text, ('CANCELLED'::character varying)::text])) AND (unknown_since IS NULL)))"),
            Map.entry("cf_durable_effect_attempt.ck_cf_durable_effect_attempt_operation",
                    "c:((operation)::text = ANY (ARRAY[('DISPATCH'::character varying)::text, ('RECONCILE'::character "
                    + "varying)::text]))"),
            Map.entry("cf_durable_effect_attempt.ck_cf_durable_effect_attempt_result",
                    "c:(((result_envelope IS NULL) AND (result_receipt IS NULL) AND (recorded_at IS NULL) AND "
                    + "(conflicting_result IS NULL)) OR ((result_envelope IS NOT NULL) AND ((result_receipt)::text = ANY "
                    + "(ARRAY[('ACCEPTED'::character varying)::text, ('RETAINED'::character varying)::text, "
                    + "('DIFFERENT'::character varying)::text])) AND (result_receipt IS NOT NULL) AND (recorded_at IS NOT "
                    + "NULL) AND (started_at IS NOT NULL)))"),
            Map.entry("cf_durable_journal.ck_cf_durable_journal_payload",
                    "c:((fact_envelope IS NULL) OR ((octet_length(fact_envelope) >= 5) AND (octet_length(fact_envelope) "
                    + "<= 4194304) AND (SUBSTRING(fact_envelope FROM 1 FOR 3) = decode('434644'::text, 'hex'::text))))"),
            Map.entry("cf_durable_outbox.ck_cf_durable_outbox_occurrence",
                    "c:((((event_type)::text = ANY (ARRAY[('WAIT_COMMITTED'::character varying)::text, "
                    + "('EFFECT_REVIEW_REQUIRED'::character varying)::text])) AND (occurrence_id IS NOT NULL)) OR "
                    + "(((event_type)::text = ANY (ARRAY[('RUN_SUCCEEDED'::character varying)::text, "
                    + "('RUN_FAILED'::character varying)::text, ('RUN_CANCELLED'::character varying)::text])) AND "
                    + "(occurrence_id IS NULL)))"),
            Map.entry("cf_durable_outbox.ck_cf_durable_outbox_payload",
                    "c:((octet_length(payload_envelope) >= 5) AND (octet_length(payload_envelope) <= 4194304) AND "
                    + "(SUBSTRING(payload_envelope FROM 1 FOR 3) = decode('434644'::text, 'hex'::text)))"),
            Map.entry("cf_durable_outbox.ck_cf_durable_outbox_status",
                    "c:((status)::text = ANY (ARRAY[('PENDING'::character varying)::text, ('DELIVERING'::character "
                    + "varying)::text, ('DELIVERED'::character varying)::text, ('ABANDONED'::character varying)::text]))"),
            Map.entry("cf_durable_outbox.ck_cf_durable_outbox_terminal",
                    "c:((((status)::text = ANY (ARRAY[('DELIVERED'::character varying)::text, ('ABANDONED'::character "
                    + "varying)::text])) AND (completed_at IS NOT NULL)) OR (((status)::text <> ALL "
                    + "(ARRAY[('DELIVERED'::character varying)::text, ('ABANDONED'::character varying)::text])) AND "
                    + "(completed_at IS NULL)))"),
            Map.entry("cf_durable_outbox.ck_cf_durable_outbox_type",
                    "c:((event_type)::text = ANY (ARRAY[('WAIT_COMMITTED'::character varying)::text, "
                    + "('EFFECT_REVIEW_REQUIRED'::character varying)::text, ('RUN_SUCCEEDED'::character varying)::text, "
                    + "('RUN_FAILED'::character varying)::text, ('RUN_CANCELLED'::character varying)::text]))"),
            Map.entry("cf_durable_process.ck_cf_durable_process_model_type",
                    "c:((model_type)::text = ANY (ARRAY[('TBBPM'::character varying)::text, ('BPMN'::character " + "varying)::text]))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_continuation",
                    "c:((octet_length(continuation_envelope) >= 5) AND (octet_length(continuation_envelope) <= 4194304) "
                    + "AND (SUBSTRING(continuation_envelope FROM 1 FOR 3) = decode('434644'::text, 'hex'::text)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_control",
                    "c:(((control_state)::text = ANY (ARRAY[('ACTIVE'::character varying)::text, "
                    + "('PAUSE_REQUESTED'::character varying)::text, ('PAUSED'::character varying)::text])) AND "
                    + "(((status)::text <> 'RUNNING'::text) OR ((control_state)::text <> 'PAUSED'::text)) AND "
                    + "(((status)::text <> ALL (ARRAY[('SUCCEEDED'::character varying)::text, ('FAILED'::character "
                    + "varying)::text, ('CANCELLED'::character varying)::text])) OR ((control_state)::text = "
                    + "'ACTIVE'::text)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_emission",
                    "c:((last_emission_seq >= 0) AND ((final_emission_seq IS NULL) OR ((final_emission_seq = "
                    + "last_emission_seq) AND ((status)::text = ANY (ARRAY[('SUCCEEDED'::character varying)::text, "
                    + "('FAILED'::character varying)::text, ('CANCELLED'::character varying)::text])))) AND "
                    + "((emission_ack_seq IS NULL) OR ((final_emission_seq IS NOT NULL) AND (emission_ack_seq = "
                    + "final_emission_seq))))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_purging",
                    "c:((purging_started_at IS NULL) OR ((status)::text = ANY (ARRAY[('SUCCEEDED'::character "
                    + "varying)::text, ('FAILED'::character varying)::text, ('CANCELLED'::character varying)::text])))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_result",
                    "c:((result_envelope IS NULL) OR ((octet_length(result_envelope) >= 5) AND "
                    + "(octet_length(result_envelope) <= 4194304) AND (SUBSTRING(result_envelope FROM 1 FOR 3) = "
                    + "decode('434644'::text, 'hex'::text))))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_retry",
                    "c:(((turn_fault_streak = 0) AND (retry_code IS NULL) AND (retry_observed_at IS NULL)) OR "
                    + "(((status)::text = ANY (ARRAY[('RUNNABLE'::character varying)::text, ('RUNNING'::character "
                    + "varying)::text])) AND (turn_fault_streak > 0) AND (retry_code IS NOT NULL) AND (retry_observed_at IS "
                    + "NOT NULL)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_retry_taxonomy",
                    "c:((retry_code IS NULL) OR ((retry_code)::text = ANY (ARRAY[('TURN_EXECUTION_FAULT'::character "
                    + "varying)::text, ('CONTINUATION_INVALID'::character varying)::text, "
                    + "('OCCURRENCE_RESULT_INVALID'::character varying)::text, "
                    + "('PUBLICATION_SEAL_UNSUPPORTED'::character varying)::text, "
                    + "('PUBLICATION_CLOSED'::character varying)::text])))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_status",
                    "c:((status)::text = ANY (ARRAY[('RUNNABLE'::character varying)::text, ('RUNNING'::character "
                    + "varying)::text, ('WAITING'::character varying)::text, ('SUCCEEDED'::character varying)::text, "
                    + "('FAILED'::character varying)::text, ('CANCELLED'::character varying)::text]))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_terminal",
                    "c:((((status)::text = ANY (ARRAY[('SUCCEEDED'::character varying)::text, ('FAILED'::character "
                    + "varying)::text, ('CANCELLED'::character varying)::text])) AND (completed_at IS NOT NULL)) OR "
                    + "(((status)::text <> ALL (ARRAY[('SUCCEEDED'::character varying)::text, ('FAILED'::character "
                    + "varying)::text, ('CANCELLED'::character varying)::text])) AND (completed_at IS NULL)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_terminal_intent",
                    "c:(((status)::text <> ALL (ARRAY[('SUCCEEDED'::character varying)::text, ('CANCELLED'::character "
                    + "varying)::text, ('FAILED'::character varying)::text])) OR (((status)::text = 'SUCCEEDED'::text) AND "
                    + "(termination_kind IS NULL)) OR (((status)::text = ANY (ARRAY[('CANCELLED'::character varying)::text, "
                    + "('FAILED'::character varying)::text])) AND (termination_kind IS NOT NULL) AND "
                    + "((termination_kind)::text = (status)::text)))"),
            Map.entry("cf_durable_run.ck_cf_durable_run_termination",
                    "c:(((termination_kind IS NULL) AND (termination_requested_at IS NULL)) OR ((termination_kind IS NOT "
                    + "NULL) AND ((termination_kind)::text = ANY (ARRAY[('CANCELLED'::character varying)::text, "
                    + "('FAILED'::character varying)::text])) AND (termination_requested_at IS NOT NULL)))"),
            Map.entry("cf_durable_run_hold.ck_cf_hold_state",
                    "c:(((state)::text = ANY (ARRAY[('ACTIVE'::character varying)::text, ('CLOSED'::character "
                    + "varying)::text])) AND (((state)::text <> 'ACTIVE'::text) OR ((add_command_id IS NOT NULL) AND "
                    + "(release_command_id IS NULL))))"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_kind",
                    "c:((kind)::text = ANY (ARRAY[('EXTERNAL'::character varying)::text, ('TIMER'::character " + "varying)::text]))"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_payload",
                    "c:((result_envelope IS NULL) OR ((octet_length(result_envelope) >= 5) AND "
                    + "(octet_length(result_envelope) <= 4194304) AND (SUBSTRING(result_envelope FROM 1 FOR 3) = "
                    + "decode('434644'::text, 'hex'::text))))"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_result",
                    "c:((((status)::text = 'ACTIVE'::text) AND (resolution_kind IS NULL) AND (result_envelope IS NULL) "
                    + "AND (resolved_at IS NULL)) OR (((status)::text = 'RESOLVED'::text) AND (resolution_kind IS NOT NULL) "
                    + "AND (result_envelope IS NOT NULL) AND (resolved_at IS NOT NULL) AND ((((kind)::text = "
                    + "'EXTERNAL'::text) AND ((resolution_kind)::text = ANY (ARRAY[('COMPLETED'::character varying)::text, "
                    + "('TIMED_OUT'::character varying)::text]))) OR (((kind)::text = 'TIMER'::text) AND "
                    + "((resolution_kind)::text = 'FIRED'::text)))) OR (((status)::text = 'CANCELLED'::text) AND "
                    + "(resolution_kind IS NULL) AND (result_envelope IS NULL) AND (resolved_at IS NOT NULL)))"),
            Map.entry("cf_durable_wait.ck_cf_durable_wait_status",
                    "c:((status)::text = ANY (ARRAY[('ACTIVE'::character varying)::text, ('RESOLVED'::character "
                    + "varying)::text, ('CANCELLED'::character varying)::text]))"),
            Map.entry("cf_durable_run.idx_cf_durable_run_retention",
                    "n:completed_at,run_id:((status)::text = ANY (ARRAY[('SUCCEEDED'::character varying)::text, "
                    + "('FAILED'::character varying)::text, ('CANCELLED'::character varying)::text]))"),
            Map.entry("cf_durable_effect.idx_cf_durable_effect_active_run",
                    "n:run_id,frontier_id,occurrence_sequence:((status)::text = ANY (ARRAY[('PENDING'::character "
                    + "varying)::text, ('RUNNING'::character varying)::text, ('UNKNOWN'::character varying)::text]))"));
    private static final Map<String, String> INDEXES = Map.ofEntries(Map.entry("cf_durable_run.idx_cf_durable_run_"
                    + "purging", "n:purging_started_at,run_id:(purging_started_at IS NOT NULL)"),
            Map.entry("cf_durable_run.idx_cf_durable_run_dispatch",
                    "n:available_at,created_at,run_id:(((status)::text = 'RUNNABLE'::text) AND ((control_state)::text "
                    + "= 'ACTIVE'::text) AND (termination_requested_at IS NULL))"),
            Map.entry("cf_durable_run.idx_cf_durable_run_expired_lease",
                    "n:lease_until,run_id:((status)::text = 'RUNNING'::text)"),
            Map.entry("cf_durable_run.idx_cf_durable_run_recent", "n:created_at,run_id:"),
            Map.entry("cf_durable_run.idx_cf_durable_run_namespace_recent", "n:namespace,created_at,run_id:"),
            Map.entry("cf_durable_run.idx_cf_durable_run_process_recent", "n:namespace,process_code,created_at,run_id:"),
            Map.entry("cf_durable_run.idx_cf_durable_run_retention",
                    "n:completed_at,run_id:((status)::text = ANY ((ARRAY['SUCCEEDED'::character varying, "
                    + "'FAILED'::character varying, 'CANCELLED'::character varying])::text[]))"),
            Map.entry("cf_durable_run_recovery_process.idx_cf_durable_run_recovery_process_process_id",
                    "n:process_id,run_id:"),
            Map.entry("cf_durable_wait.uq_cf_durable_wait_token", "u:token_digest:((kind)::text = 'EXTERNAL'::text)"),
            Map.entry("cf_durable_wait.idx_cf_durable_wait_active_run",
                    "n:run_id,frontier_id,occurrence_sequence:((status)::text = 'ACTIVE'::text)"),
            Map.entry("cf_durable_wait.idx_cf_durable_wait_due",
                    "n:due_at,wait_id:(((status)::text = 'ACTIVE'::text) AND (due_at IS NOT NULL))"),
            Map.entry("cf_durable_wait.idx_cf_durable_wait_resolved_unconsumed",
                    "n:run_id,frontier_id,occurrence_sequence:(((status)::text = 'RESOLVED'::text) AND (consumed_at " + "IS NULL))"),
            Map.entry("cf_durable_wait.idx_cf_durable_wait_consumed_retention",
                    "n:consumed_at,wait_id:(consumed_at IS NOT NULL)"),
            Map.entry("cf_durable_effect.idx_cf_durable_effect_active_run",
                    "n:run_id,frontier_id,occurrence_sequence:((status)::text = ANY ((ARRAY['PENDING'::character "
                    + "varying, 'RUNNING'::character varying, 'UNKNOWN'::character varying])::text[]))"),
            Map.entry("cf_durable_effect.idx_cf_durable_effect_pending",
                    "n:available_at,created_at,effect_id:(((status)::text = 'PENDING'::text) AND (review_required_at " + "IS NULL))"),
            Map.entry("cf_durable_effect.idx_cf_durable_effect_unknown",
                    "n:available_at,created_at,effect_id:(((status)::text = 'UNKNOWN'::text) AND (review_required_at " + "IS NULL))"),
            Map.entry("cf_durable_effect.idx_cf_durable_effect_expired_lease",
                    "n:lease_until,effect_id:((status)::text = 'RUNNING'::text)"),
            Map.entry("cf_durable_effect.idx_cf_durable_effect_review",
                    "n:review_required_at,effect_id:(review_required_at IS NOT NULL)"),
            Map.entry("cf_durable_effect.idx_cf_durable_effect_completed_unconsumed",
                    "n:run_id,frontier_id,occurrence_sequence:(((status)::text = 'COMPLETED'::text) AND (consumed_at " + "IS NULL))"),
            Map.entry("cf_durable_effect.idx_cf_durable_effect_consumed_retention",
                    "n:consumed_at,effect_id:(consumed_at IS NOT NULL)"),
            Map.entry("cf_durable_effect_attempt.idx_cf_durable_effect_attempt_run", "n:run_id,effect_id,attempt_token:"),
            Map.entry("cf_durable_journal.idx_cf_durable_journal_time", "n:occurred_at,run_id,sequence:"),
            Map.entry("cf_durable_outbox.idx_cf_durable_outbox_dispatch",
                    "n:available_at,created_at,event_id:((status)::text = 'PENDING'::text)"),
            Map.entry("cf_durable_outbox.idx_cf_durable_outbox_expired_lease",
                    "n:lease_until,event_id:((status)::text = 'DELIVERING'::text)"),
            Map.entry("cf_durable_outbox.idx_cf_durable_outbox_operator", "n:status,created_at,event_id:"),
            Map.entry("cf_durable_outbox.idx_cf_durable_outbox_recent", "n:created_at,event_id:"),
            Map.entry("cf_durable_outbox.idx_cf_durable_outbox_occurrence", "n:run_id,event_type,occurrence_id:"));
    private static final Map<String, String> TRIGGERS = Map.ofEntries(Map.entry("cf_durable_process.trg_cf_durable_"
                    + "process_immutable", "cf_durable_process_reject_update:19:"),
            Map.entry("cf_durable_effect_attempt.trg_cf_durable_effect_attempt_guard",
                    "cf_durable_effect_attempt_guard:19:"),
            Map.entry("cf_durable_emission.trg_cf_durable_emission_immutable", "cf_durable_emission_immutable:19:"),
            Map.entry("cf_durable_run.trg_cf_durable_stop_guard", "cf_durable_stop_guard:19:"),
            Map.entry("cf_durable_journal.trg_cf_durable_journal_append_only", "cf_durable_journal_reject_update:19:"),
            Map.entry("cf_durable_run.trg_cf_durable_run_root_process",
                    "cf_durable_run_validate_root_process:23:process_code,process_id"));
    private static final Map<String, String> PUBLICATION_TRIGGERS = Map.of("cf_durable_emission.trg_cf_durable_"
            + "emission_insert_guard", "cf_durable_emission_require_open:7:A:false:false");
    private static final Map<String, String> ADMISSION_COLUMNS = Map.ofEntries(Map.entry("cf_durable_run.execution_"
                    + "requirement_ref", "character(64) NULL COLLATE C"),
            Map.entry("cf_durable_run.hold_authority_id", "character varying(256) NULL COLLATE C"),
            Map.entry("cf_durable_run.hold_max_causes", "integer NULL"),
            Map.entry("cf_durable_run.hold_policy_ref", "character(64) NULL COLLATE C"),
            Map.entry("cf_durable_run.hold_cause_count", "integer NOT NULL"),
            Map.entry("cf_durable_run.hold_revision", "bigint NOT NULL"),
            Map.entry("cf_durable_run_hold.run_id", "uuid NOT NULL"),
            Map.entry("cf_durable_run_hold.cause_scope", "character varying(256) NOT NULL COLLATE C"),
            Map.entry("cf_durable_run_hold.cause_id", "character varying(256) NOT NULL COLLATE C"),
            Map.entry("cf_durable_run_hold.cause_origin_ref", "character(64) NOT NULL COLLATE C"),
            Map.entry("cf_durable_run_hold.state", "character varying(16) NOT NULL COLLATE C"),
            Map.entry("cf_durable_run_hold.add_command_id", "character varying(256) NULL COLLATE C"),
            Map.entry("cf_durable_run_hold.add_intent_digest", "character(64) NULL COLLATE C"),
            Map.entry("cf_durable_run_hold.add_result_bytes", "bytea NULL"),
            Map.entry("cf_durable_run_hold.add_result_digest", "character(64) NULL COLLATE C"),
            Map.entry("cf_durable_run_hold.release_command_id", "character varying(256) NULL COLLATE C"),
            Map.entry("cf_durable_run_hold.release_intent_digest", "character(64) NULL COLLATE C"),
            Map.entry("cf_durable_run_hold.release_result_bytes", "bytea NULL"),
            Map.entry("cf_durable_run_hold.release_result_digest", "character(64) NULL COLLATE C"));
    private static final Map<String, String> ADMISSION_DEFAULTS =
            Map.of("cf_durable_run.hold_cause_count", "0", "cf_durable_run.hold_revision", "0");
    private static final Map<String, String> ADMISSION_CONSTRAINTS = Map.ofEntries(Map.entry("cf_durable_run.ck_cf_"
                    + "execution_requirement",
                    "c:((execution_requirement_ref IS NULL) OR (execution_requirement_ref ~ '^[0-9a-f]{64}$'::text))"),
            Map.entry("cf_durable_run.ck_cf_run_hold_policy",
                    "c:((((hold_authority_id IS NULL) AND (hold_max_causes IS NULL) AND (hold_policy_ref IS NULL) AND "
                    + "(hold_cause_count = 0) AND (hold_revision = 0)) OR (((hold_authority_id)::text ~ "
                    + "'^[A-Za-z0-9._~-]+$'::text) AND ((hold_max_causes >= 1) AND (hold_max_causes <= 1024)) AND "
                    + "(hold_policy_ref ~ '^[0-9a-f]{64}$'::text) AND ((hold_cause_count >= 0) AND (hold_cause_count <= "
                    + "hold_max_causes)) AND ((hold_revision >= hold_cause_count) AND (hold_revision <= ((2)::bigint * "
                    + "hold_cause_count))))) IS TRUE)"),
            Map.entry("cf_durable_run_hold.cf_durable_run_hold_pkey", "p:run_id,cause_scope,cause_id"),
            Map.entry("cf_durable_run_hold.cf_durable_run_hold_run_id_fkey", "f:run_id->cf_durable_run(run_id):r:r"),
            Map.entry("cf_durable_run_hold.ck_cf_hold_identity",
                    "c:(((cause_scope)::text ~ '^[A-Za-z0-9._~-]+$'::text) AND ((cause_id)::text ~ "
                    + "'^[A-Za-z0-9._~-]+$'::text) AND (cause_origin_ref ~ '^[0-9a-f]{64}$'::text))"),
            Map.entry("cf_durable_run_hold.ck_cf_hold_state",
                    "c:(((state)::text = ANY ((ARRAY['ACTIVE'::character varying, 'CLOSED'::character varying])::text[])) "
                    + "AND (((state)::text <> 'ACTIVE'::text) OR ((add_command_id IS NOT NULL) AND (release_command_id IS "
                    + "NULL))))"),
            Map.entry("cf_durable_run_hold.ck_cf_hold_add",
                    "c:((((add_command_id IS NULL) AND (add_intent_digest IS NULL) AND (add_result_bytes IS NULL) AND "
                    + "(add_result_digest IS NULL)) OR (((add_command_id)::text = (cause_id)::text) AND (add_intent_digest "
                    + "~ '^[0-9a-f]{64}$'::text) AND (add_result_digest ~ '^[0-9a-f]{64}$'::text) AND "
                    + "((octet_length(add_result_bytes) >= 1) AND (octet_length(add_result_bytes) <= 16384)))) IS TRUE)"),
            Map.entry("cf_durable_run_hold.ck_cf_hold_release",
                    "c:((((release_command_id IS NULL) AND (release_intent_digest IS NULL) AND (release_result_bytes IS "
                    + "NULL) AND (release_result_digest IS NULL)) OR (((release_command_id)::text ~ "
                    + "'^[A-Za-z0-9._~-]+$'::text) AND ((release_command_id)::text <> (cause_id)::text) AND "
                    + "(release_intent_digest ~ '^[0-9a-f]{64}$'::text) AND (release_result_digest ~ "
                    + "'^[0-9a-f]{64}$'::text) AND ((octet_length(release_result_bytes) >= 1) AND "
                    + "(octet_length(release_result_bytes) <= 16384)))) IS TRUE)"),
            Map.entry("cf_durable_run_hold.ck_cf_hold_result",
                    "c:((add_command_id IS NOT NULL) OR (release_command_id IS NOT NULL))"));
    private static final Map<String, String> ADMISSION_INDEXES = Map.ofEntries(Map.entry("cf_durable_run.idx_cf_"
                    + "durable_run_execution_requirement",
                    "n:execution_requirement_ref,run_id:(execution_requirement_ref IS NOT NULL)"),
            Map.entry("cf_durable_run.idx_cf_durable_run_execution_runnable",
                    "n:execution_requirement_ref,available_at,created_at,run_id:((status)::text = 'RUNNABLE'::text)"),
            Map.entry("cf_durable_run_hold.idx_cf_hold_release_command",
                    "u:run_id,cause_scope,release_command_id:(release_command_id IS NOT NULL)"),
            Map.entry("cf_durable_run_hold.idx_cf_hold_active", "n:run_id:((state)::text = 'ACTIVE'::text)"));
    private static final Map<String, String> EXECUTION_FUNCTIONS = Map.of("cf_durable_execution_contract_version", "1");
    private static final Map<String, String> HOLD_FUNCTIONS = Map.of("cf_durable_hold_contract_version", "1");
    private static final Map<String, String> EXECUTION_TRIGGERS = Map.ofEntries(Map.entry("cf_durable_run.trg_cf_"
                    + "execution_protocol_cf_durable_run", "cf_durable_require_execution_protocol:31:A:false:false"),
            Map.entry("cf_durable_run_recovery_process.trg_cf_execution_protocol_cf_durable_run_recovery_process",
                    "cf_durable_require_execution_protocol:31:A:false:false"),
            Map.entry("cf_durable_wait.trg_cf_execution_protocol_cf_durable_wait",
                    "cf_durable_require_execution_protocol:31:A:false:false"),
            Map.entry("cf_durable_effect.trg_cf_execution_protocol_cf_durable_effect",
                    "cf_durable_require_execution_protocol:31:A:false:false"),
            Map.entry("cf_durable_journal.trg_cf_execution_protocol_cf_durable_journal",
                    "cf_durable_require_execution_protocol:31:A:false:false"),
            Map.entry("cf_durable_outbox.trg_cf_execution_protocol_cf_durable_outbox",
                    "cf_durable_require_execution_protocol:31:A:false:false"),
            Map.entry("cf_durable_effect_attempt.trg_cf_execution_protocol_cf_durable_effect_attempt",
                    "cf_durable_require_execution_protocol:31:A:false:false"),
            Map.entry("cf_durable_emission.trg_cf_execution_protocol_cf_durable_emission",
                    "cf_durable_require_execution_protocol:31:A:false:false"));
    private static final Map<String, String> HOLD_TRIGGERS = Map.ofEntries(Map.entry("cf_durable_run.trg_cf_hold_"
                    + "protocol_cf_durable_run", "cf_durable_require_hold_protocol:31:A:false:false"),
            Map.entry("cf_durable_run_recovery_process.trg_cf_hold_protocol_cf_durable_run_recovery_process",
                    "cf_durable_require_hold_protocol:31:A:false:false"),
            Map.entry("cf_durable_wait.trg_cf_hold_protocol_cf_durable_wait",
                    "cf_durable_require_hold_protocol:31:A:false:false"),
            Map.entry("cf_durable_effect.trg_cf_hold_protocol_cf_durable_effect",
                    "cf_durable_require_hold_protocol:31:A:false:false"),
            Map.entry("cf_durable_journal.trg_cf_hold_protocol_cf_durable_journal",
                    "cf_durable_require_hold_protocol:31:A:false:false"),
            Map.entry("cf_durable_outbox.trg_cf_hold_protocol_cf_durable_outbox",
                    "cf_durable_require_hold_protocol:31:A:false:false"),
            Map.entry("cf_durable_effect_attempt.trg_cf_hold_protocol_cf_durable_effect_attempt",
                    "cf_durable_require_hold_protocol:31:A:false:false"),
            Map.entry("cf_durable_emission.trg_cf_hold_protocol_cf_durable_emission",
                    "cf_durable_require_hold_protocol:31:A:false:false"),
            Map.entry("cf_durable_run_hold.trg_cf_hold_protocol_cf_durable_run_hold",
                    "cf_durable_require_hold_protocol:31:A:false:false"),
            Map.entry("cf_durable_run.trg_cf_hold_shape_run", "cf_durable_verify_hold_shape:29:A:true:true"),
            Map.entry("cf_durable_run_hold.trg_cf_hold_shape_cause", "cf_durable_verify_hold_shape:29:A:true:true"));
    // PostgreSQL 18 can set attnotnull before a NOT VALID constraint has checked existing rows.
    private static final String COLUMNS_QUERY =
            """
                SELECT t.relname || '.' || a.attname,
                format_type(a.atttypid, a.atttypmod)
                || CASE WHEN a.attnotnull THEN ' NOT NULL' ELSE ' NULL' END
                || CASE WHEN a.attcollation = 'pg_catalog."C"'::regcollation THEN ' COLLATE C' ELSE '' END
                FROM pg_catalog.pg_attribute a
                JOIN pg_catalog.pg_class t ON t.oid = a.attrelid
                JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace
                WHERE n.nspname = 'public' AND t.relkind = 'r' AND t.relpersistence = 'p'
                AND a.attnum > 0 AND NOT a.attisdropped
                AND NOT EXISTS (
                    SELECT 1 FROM pg_catalog.pg_constraint c
                    WHERE c.conrelid = a.attrelid AND c.contype = 'n'
                    AND NOT c.convalidated AND a.attnum = ANY(c.conkey)
                )
                """;
    private static final String DEFAULTS_QUERY =
            """
                SELECT t.relname || '.' || a.attname, pg_get_expr(d.adbin, d.adrelid)
                FROM pg_catalog.pg_attribute a
                JOIN pg_catalog.pg_class t ON t.oid = a.attrelid
                JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace
                JOIN pg_catalog.pg_attrdef d ON d.adrelid = a.attrelid AND d.adnum = a.attnum
                WHERE n.nspname = 'public' AND t.relkind = 'r'
                """;
    private static final String CONSTRAINTS_QUERY =
            """
                SELECT t.relname || '.' || c.conname,
                c.contype::text || CASE WHEN c.contype IN ('p', 'u', 'f') THEN ':' ||
                (SELECT string_agg(a.attname, ',' ORDER BY k.ordinality)
                FROM unnest(c.conkey) WITH ORDINALITY k(attnum, ordinality)
                JOIN pg_catalog.pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = k.attnum)
                WHEN c.contype = 'c' THEN ':' || pg_get_expr(c.conbin, c.conrelid)
                ELSE '' END || CASE WHEN c.contype = 'f' THEN '->' || rt.relname || '(' ||
                (SELECT string_agg(a.attname, ',' ORDER BY k.ordinality)
                FROM unnest(c.confkey) WITH ORDINALITY k(attnum, ordinality)
                JOIN pg_catalog.pg_attribute a ON a.attrelid = c.confrelid AND a.attnum = k.attnum)
                || '):' || c.confdeltype::text || ':' || c.confupdtype::text ELSE '' END
                FROM pg_catalog.pg_constraint c
                JOIN pg_catalog.pg_class t ON t.oid = c.conrelid
                JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace
                LEFT JOIN pg_catalog.pg_class rt ON rt.oid = c.confrelid
                LEFT JOIN pg_catalog.pg_index i ON i.indexrelid = c.conindid
                WHERE n.nspname = 'public' AND c.convalidated AND NOT c.condeferrable
                AND (c.contype <> 'f' OR rt.relnamespace = t.relnamespace)
                AND (c.contype NOT IN ('p', 'u') OR (i.indisvalid AND i.indisready AND i.indisunique))
                """;
    private static final String INDEXES_QUERY =
            """
                SELECT t.relname || '.' || x.relname,
                CASE WHEN i.indisunique THEN 'u:' ELSE 'n:' END ||
                string_agg(a.attname, ',' ORDER BY k.ordinality)
                || ':' || COALESCE(pg_get_expr(i.indpred, i.indrelid), '')
                FROM pg_catalog.pg_index i
                JOIN pg_catalog.pg_class t ON t.oid = i.indrelid
                JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace
                JOIN pg_catalog.pg_class x ON x.oid = i.indexrelid
                CROSS JOIN LATERAL unnest(i.indkey) WITH ORDINALITY k(attnum, ordinality)
                JOIN pg_catalog.pg_attribute a ON a.attrelid = t.oid AND a.attnum = k.attnum
                WHERE n.nspname = 'public' AND i.indisvalid AND i.indisready
                AND k.ordinality <= i.indnkeyatts AND NOT (0 = ANY(i.indkey::smallint[]))
                GROUP BY t.relname, x.relname, i.indisunique, pg_get_expr(i.indpred, i.indrelid)
                HAVING bool_and(i.indcollation[(k.ordinality - 1)::integer] = a.attcollation)
                """;
    private static final String TRIGGERS_QUERY =
            """
                SELECT t.relname || '.' || g.tgname, p.proname || ':' || g.tgtype || ':' ||
                COALESCE((SELECT string_agg(a.attname, ',' ORDER BY a.attname)
                          FROM unnest(g.tgattr) k(attnum)
                          JOIN pg_catalog.pg_attribute a ON a.attrelid = g.tgrelid AND a.attnum = k.attnum), '')
                FROM pg_catalog.pg_trigger g
                JOIN pg_catalog.pg_class t ON t.oid = g.tgrelid
                JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace
                JOIN pg_catalog.pg_proc p ON p.oid = g.tgfoid
                WHERE n.nspname = 'public' AND p.pronamespace = t.relnamespace AND NOT g.tgisinternal AND g.tgenabled IN ('O', 'A')
                AND g.tgqual IS NULL AND g.tgnargs = 0
                """;
    private static final String PROTOCOL_TRIGGERS_QUERY =
            """
            SELECT t.relname || '.' || g.tgname,
                   p.proname || ':' || g.tgtype || ':' || g.tgenabled::text || ':'
                   || g.tgdeferrable::text || ':' || g.tginitdeferred::text
            FROM pg_catalog.pg_trigger g
            JOIN pg_catalog.pg_class t ON t.oid = g.tgrelid
            JOIN pg_catalog.pg_namespace n ON n.oid = t.relnamespace
            JOIN pg_catalog.pg_proc p ON p.oid = g.tgfoid
            WHERE n.nspname = 'public' AND p.pronamespace = t.relnamespace
              AND NOT g.tgisinternal AND g.tgqual IS NULL AND g.tgnargs = 0
              AND g.tgattr = ''::pg_catalog.int2vector
            """;
    private static final Map<String, String> EXECUTION_PROTOCOL = protocol(EXECUTION_FUNCTIONS, EXECUTION_TRIGGERS);
    private static final Map<String, String> HOLD_PROTOCOL = protocol(HOLD_FUNCTIONS, HOLD_TRIGGERS);
    private static final Map<String, String> ADMISSION_CONTRACT = admissionContract();
    private static final String EXECUTION_PROTOCOL_QUERY = protocolQuery(EXECUTION_FUNCTIONS, EXECUTION_TRIGGERS);
    private static final String HOLD_PROTOCOL_QUERY = protocolQuery(HOLD_FUNCTIONS, HOLD_TRIGGERS);
    private static final String ADMISSION_QUERY = String.join(" UNION ALL ",
            catalogQuery("column", ADMISSION_COLUMNS, COLUMNS_QUERY),
            catalogQuery("default", ADMISSION_DEFAULTS, DEFAULTS_QUERY),
            catalogQuery("constraint", ADMISSION_CONSTRAINTS, CONSTRAINTS_QUERY),
            catalogQuery("index", ADMISSION_INDEXES, INDEXES_QUERY), EXECUTION_PROTOCOL_QUERY, HOLD_PROTOCOL_QUERY);

    private PostgresSchemaContract() {
    }

    /**
     * Validates the current provider's physical storage contract without applying DDL.
     * Migration-history validation remains the deployment adapter's responsibility.
     *
     * @param dataSource PostgreSQL storage to validate
     */
    public static void validate(DataSource dataSource) {
        try {
            new JdbcConnectionScope(dataSource.getConnection()).execute(connection -> {
                require(connection, COLUMNS, COLUMNS_QUERY);
                require(connection, DEFAULTS, DEFAULTS_QUERY);
                require(connection, CONSTRAINTS, CONSTRAINTS_QUERY);
                require(connection, INDEXES, INDEXES_QUERY);
                require(connection, TRIGGERS, TRIGGERS_QUERY);
                require(connection, PUBLICATION_TRIGGERS, PROTOCOL_TRIGGERS_QUERY);
                requireAdmissionContract(connection);
                return null;
            });
        } catch (SQLException failure) {
            throw new IllegalStateException("Cannot validate the CompileFlow Durable Postgres physical schema", failure);
        }
    }

    // Both claim paths read execution requirements and hold policy. Validate these admission facts
    // in one catalog snapshot and one round trip, without caching a possibly stale capability.
    static void requireAdmissionContract(Connection connection) throws SQLException {
        require(connection, ADMISSION_CONTRACT, ADMISSION_QUERY);
    }

    static void requireExecutionProtocol(Connection connection) throws SQLException {
        require(connection, EXECUTION_PROTOCOL, EXECUTION_PROTOCOL_QUERY);
    }

    static void requireHoldProtocol(Connection connection) throws SQLException {
        require(connection, HOLD_PROTOCOL, HOLD_PROTOCOL_QUERY);
    }

    private static Map<String, String> protocol(Map<String, String> functions, Map<String, String> triggers) {
        Map<String, String> expected = new LinkedHashMap<>();
        addRequirements(expected, "function", functions);
        addRequirements(expected, "trigger", triggers);
        return Collections.unmodifiableMap(expected);
    }

    private static Map<String, String> admissionContract() {
        Map<String, String> expected = new LinkedHashMap<>();
        addRequirements(expected, "column", ADMISSION_COLUMNS);
        addRequirements(expected, "default", ADMISSION_DEFAULTS);
        addRequirements(expected, "constraint", ADMISSION_CONSTRAINTS);
        addRequirements(expected, "index", ADMISSION_INDEXES);
        expected.putAll(EXECUTION_PROTOCOL);
        expected.putAll(HOLD_PROTOCOL);
        return Collections.unmodifiableMap(expected);
    }

    private static void addRequirements(Map<String, String> expected, String kind, Map<String, String> requirements) {
        requirements.forEach((name, value) -> expected.put(kind + ":" + name, value));
    }

    private static String protocolQuery(Map<String, String> functions, Map<String, String> triggers) {
        String versions = String.join(" UNION ALL ",
                functions
                    .keySet()
                    .stream()
                    .map(name -> "SELECT 'function:" + name + "', public." + name + "()::text")
                    .toList());
        return versions + " UNION ALL " + catalogQuery("trigger", triggers, PROTOCOL_TRIGGERS_QUERY);
    }

    private static String catalogQuery(String kind, Map<String, String> requirements, String query) {
        // All names come from this class's fixed provider contract, never from caller input.
        String names = String.join(",", requirements
            .keySet()
            .stream()
            .map(name -> "'" + name + "'")
            .toList());
        return "SELECT '" + kind + ":' || object_name, object_value FROM (" + query
                + ") facts(object_name, object_value) WHERE object_name IN (" + names + ")";
    }

    private static void require(Connection connection, Map<String, String> expected, String query) throws SQLException {
        Map<String, String> actual = new HashMap<>();
        try (Statement statement = connection.createStatement()) {
            statement.setQueryTimeout(10);
            try (ResultSet rows = statement.executeQuery(query)) {
                while (rows.next()) {
                    actual.put(rows.getString(1), rows.getString(2));
                }
            }
        }
        for (Map.Entry<String, String> requirement : expected.entrySet()) {
            String value = actual.get(requirement.getKey());
            if (requirement.getValue().equals(value)) {
                continue;
            }
            String object = requirement.getKey().replaceFirst("^[^:]+:", "");
            String restored = RESTORED_EXPRESSIONS.get(object);
            if (restored != null && restored.equals(value)) {
                continue;
            }
            throw new IllegalStateException(
                    "CompileFlow Durable Postgres schema is missing or mismatches required object " + object);
        }
    }
}
