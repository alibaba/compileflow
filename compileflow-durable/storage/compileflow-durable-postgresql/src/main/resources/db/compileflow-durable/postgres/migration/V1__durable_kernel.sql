-- CompileFlow 2.0 Durable Kernel -- PostgreSQL schema.
--
-- Stores immutable Process semantics, Run continuation snapshots, committed execution facts,
-- Journal facts, accepted emissions and Kernel integration events.
-- Engine-owned payload bytes carry only the compact CFD + format-version header.
-- All authority timestamps are produced by PostgreSQL.

CREATE TABLE public.cf_durable_process (
    process_id            uuid PRIMARY KEY,
    process_code          varchar(128) COLLATE "C" NOT NULL,
    model_type            varchar(16) COLLATE "C" NOT NULL,
    definition_bytes      bytea NOT NULL,
    definition_digest     char(64) COLLATE "C" NOT NULL,
    registered_at         timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT ck_cf_durable_process_code CHECK (
        process_code <> '' AND btrim(process_code) = process_code),
    CONSTRAINT ck_cf_durable_process_model_type CHECK (model_type IN ('TBBPM', 'BPMN')),
    CONSTRAINT ck_cf_durable_process_digest CHECK (definition_digest ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_cf_durable_process_definition CHECK (
        octet_length(definition_bytes) BETWEEN 1 AND 4194304),
    CONSTRAINT uq_cf_durable_process_definition_digest UNIQUE (definition_digest)
);

CREATE FUNCTION public.cf_durable_process_reject_update() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'CompileFlow Durable Process definitions are immutable and cannot be updated';
END;
$$;

CREATE TRIGGER trg_cf_durable_process_immutable
BEFORE UPDATE ON public.cf_durable_process
FOR EACH ROW EXECUTE FUNCTION public.cf_durable_process_reject_update();

CREATE TABLE public.cf_durable_run (
    run_id                    uuid PRIMARY KEY,
    process_id                uuid NOT NULL,
    process_code              varchar(128) COLLATE "C" NOT NULL,
    namespace                 varchar(128) COLLATE "C" NOT NULL,
    process_version           varchar(64) COLLATE "C",

    status                    varchar(16) COLLATE "C" NOT NULL DEFAULT 'RUNNABLE',
    control_state             varchar(24) COLLATE "C" NOT NULL DEFAULT 'ACTIVE',
    control_revision          bigint NOT NULL DEFAULT 0,
    available_at              timestamptz NOT NULL DEFAULT clock_timestamp(),

    -- Opaque Engine-owned continuation. SQL never interprets model coordinates or frontiers.
    continuation_envelope     bytea NOT NULL,
    occurrence_sequence       bigint NOT NULL DEFAULT 0,
    turn_fault_streak         integer NOT NULL DEFAULT 0,
    retry_code                varchar(64) COLLATE "C",
    retry_observed_at         timestamptz,

    termination_kind          varchar(16),
    termination_requested_at  timestamptz,

    lease_owner               varchar(128) COLLATE "C",
    lease_token               uuid,
    lease_until               timestamptz,

    result_envelope           bytea,
    failure_code              varchar(128) COLLATE "C",
    failure_message           varchar(2048) COLLATE "C",
    created_at                timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at                timestamptz NOT NULL DEFAULT clock_timestamp(),
    completed_at              timestamptz,
    purging_started_at        timestamptz,

    emission_required         boolean NOT NULL DEFAULT false,
    last_emission_seq         bigint NOT NULL DEFAULT 0,
    final_emission_seq        bigint,
    emission_ack_seq          bigint,

    stop_mode                 varchar(20) NOT NULL DEFAULT 'WAIT_CONFIRMED',
    stop_drain_millis         bigint,
    stop_authorization        varchar(256) NOT NULL DEFAULT 'kernel-default',
    termination_id            uuid,
    termination_origin        varchar(32),
    termination_deadline      timestamptz,
    unresolved_at_seal        text,

    execution_requirement_ref char(64) COLLATE "C",

    hold_authority_id         varchar(256) COLLATE "C",
    hold_max_causes           integer,
    hold_policy_ref           char(64) COLLATE "C",
    hold_cause_count          integer NOT NULL DEFAULT 0,
    hold_revision             bigint NOT NULL DEFAULT 0,

    emission_sealed_seq       bigint,
    emission_sealed_at        timestamptz,

    CONSTRAINT fk_cf_durable_run_root_process FOREIGN KEY (process_id)
        REFERENCES public.cf_durable_process(process_id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT ck_cf_durable_run_process_identity CHECK (
        namespace <> '' AND btrim(namespace) = namespace
        AND process_code <> '' AND btrim(process_code) = process_code
        AND (process_version IS NULL
             OR (process_version <> '' AND btrim(process_version) = process_version))),
    CONSTRAINT ck_cf_durable_run_status CHECK (status IN (
        'RUNNABLE', 'RUNNING', 'WAITING', 'SUCCEEDED', 'FAILED', 'CANCELLED')),
    CONSTRAINT ck_cf_durable_run_control CHECK (
        control_state IN ('ACTIVE', 'PAUSE_REQUESTED', 'PAUSED')
        AND (status <> 'RUNNING' OR control_state <> 'PAUSED')
        AND (status NOT IN ('SUCCEEDED', 'FAILED', 'CANCELLED') OR control_state = 'ACTIVE')),
    CONSTRAINT ck_cf_durable_run_counters CHECK (
        control_revision >= 0 AND occurrence_sequence >= 0 AND turn_fault_streak >= 0),
    CONSTRAINT ck_cf_durable_run_retry CHECK (
        (turn_fault_streak = 0 AND retry_code IS NULL AND retry_observed_at IS NULL)
        OR (status IN ('RUNNABLE', 'RUNNING')
            AND turn_fault_streak > 0 AND retry_code IS NOT NULL AND retry_observed_at IS NOT NULL)),
    CONSTRAINT ck_cf_durable_run_retry_taxonomy CHECK (
        retry_code IS NULL OR retry_code IN ('TURN_EXECUTION_FAULT', 'CONTINUATION_INVALID', 'OCCURRENCE_RESULT_INVALID',
            'PUBLICATION_SEAL_UNSUPPORTED', 'PUBLICATION_CLOSED')),
    CONSTRAINT ck_cf_durable_run_continuation CHECK (
        octet_length(continuation_envelope) BETWEEN 5 AND 4194304
        AND substring(continuation_envelope FROM 1 FOR 3) = decode('434644', 'hex')),
    CONSTRAINT ck_cf_durable_run_result CHECK (
        result_envelope IS NULL OR (
            octet_length(result_envelope) BETWEEN 5 AND 4194304
            AND substring(result_envelope FROM 1 FOR 3) = decode('434644', 'hex'))),
    CONSTRAINT ck_cf_durable_run_lease CHECK (
        (status = 'RUNNING' AND lease_owner IS NOT NULL
         AND lease_token IS NOT NULL AND lease_until IS NOT NULL)
        OR (status <> 'RUNNING' AND lease_owner IS NULL
            AND lease_token IS NULL AND lease_until IS NULL)),
    CONSTRAINT ck_cf_durable_run_purging CHECK (
        purging_started_at IS NULL OR status IN ('SUCCEEDED', 'FAILED', 'CANCELLED')),
    CONSTRAINT ck_cf_durable_run_terminal CHECK (
        (status IN ('SUCCEEDED', 'FAILED', 'CANCELLED') AND completed_at IS NOT NULL)
        OR (status NOT IN ('SUCCEEDED', 'FAILED', 'CANCELLED') AND completed_at IS NULL)),
    CONSTRAINT ck_cf_durable_run_termination CHECK (
        (termination_kind IS NULL AND termination_requested_at IS NULL)
        OR (termination_kind IS NOT NULL AND termination_kind IN ('CANCELLED', 'FAILED')
            AND termination_requested_at IS NOT NULL)),
    CONSTRAINT ck_cf_durable_run_terminal_intent CHECK (
        (status NOT IN ('SUCCEEDED', 'CANCELLED', 'FAILED'))
        OR (status = 'SUCCEEDED' AND termination_kind IS NULL)
        OR (status IN ('CANCELLED', 'FAILED') AND termination_kind IS NOT NULL AND termination_kind = status)),
    CONSTRAINT ck_cf_durable_run_failure CHECK (
        (termination_kind IS NOT NULL AND termination_kind = 'FAILED' AND failure_code IS NOT NULL AND failure_code <> ''
         AND failure_message IS NOT NULL AND failure_message <> '')
        OR ((termination_kind IS NULL OR termination_kind = 'CANCELLED')
            AND failure_code IS NULL AND failure_message IS NULL)),
    CONSTRAINT ck_cf_durable_run_emission CHECK (
     last_emission_seq >= 0 AND (final_emission_seq IS NULL OR (final_emission_seq = last_emission_seq AND status IN ('SUCCEEDED','FAILED','CANCELLED')))
     AND (emission_ack_seq IS NULL OR (final_emission_seq IS NOT NULL AND emission_ack_seq = final_emission_seq))),
    CONSTRAINT ck_cf_durable_stop_policy CHECK (
     (stop_mode = 'WAIT_CONFIRMED' AND stop_drain_millis IS NULL AND termination_deadline IS NULL AND unresolved_at_seal IS NULL)
     OR (stop_mode = 'BOUNDED_DRAIN' AND stop_drain_millis BETWEEN 1 AND 86400000 AND stop_drain_millis IS NOT NULL
         AND ((termination_kind IS NULL AND termination_deadline IS NULL) OR (termination_kind IS NOT NULL AND termination_deadline IS NOT NULL)))),
    CONSTRAINT ck_cf_durable_stop_identity CHECK (
     (termination_kind IS NULL AND termination_id IS NULL AND termination_origin IS NULL)
     OR (termination_kind IS NOT NULL AND termination_id IS NOT NULL AND termination_origin IS NOT NULL)),
    CONSTRAINT ck_cf_execution_requirement
     CHECK (execution_requirement_ref IS NULL OR execution_requirement_ref ~ '^[0-9a-f]{64}$'),
    CONSTRAINT ck_cf_run_hold_policy CHECK ((
     (hold_authority_id IS NULL AND hold_max_causes IS NULL AND hold_policy_ref IS NULL AND hold_cause_count=0 AND hold_revision=0)
     OR (hold_authority_id ~ '^[A-Za-z0-9._~-]+$' AND hold_max_causes BETWEEN 1 AND 1024
         AND hold_policy_ref ~ '^[0-9a-f]{64}$' AND hold_cause_count BETWEEN 0 AND hold_max_causes
         AND hold_revision BETWEEN hold_cause_count AND 2::bigint*hold_cause_count)) IS TRUE),
    CONSTRAINT ck_cf_durable_run_emission_seal_shape CHECK
      ((emission_sealed_seq IS NULL)=(emission_sealed_at IS NULL)),
    CONSTRAINT ck_cf_durable_run_emission_seal_boundary CHECK
      (emission_sealed_seq IS NULL OR (emission_sealed_seq>=0 AND emission_sealed_seq=last_emission_seq)),
    CONSTRAINT ck_cf_durable_run_emission_final_seal CHECK
      (final_emission_seq IS NULL OR (emission_sealed_seq IS NOT NULL AND final_emission_seq=emission_sealed_seq))
);

-- Process code is a query projection of the immutable root definition. Namespace and Version are
-- admission attribution owned by the Run and never participate in recovery identity.
CREATE FUNCTION public.cf_durable_run_validate_root_process() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
          FROM public.cf_durable_process p
         WHERE p.process_id = NEW.process_id
           AND p.process_code = NEW.process_code
    ) THEN
        RAISE EXCEPTION 'Durable Run root Process does not match process_id';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER trg_cf_durable_run_root_process
BEFORE INSERT OR UPDATE OF process_id, process_code ON public.cf_durable_run
FOR EACH ROW EXECUTE FUNCTION public.cf_durable_run_validate_root_process();

CREATE INDEX idx_cf_durable_run_dispatch
    ON public.cf_durable_run(available_at, created_at, run_id)
    WHERE status = 'RUNNABLE' AND control_state = 'ACTIVE' AND termination_requested_at IS NULL;
CREATE INDEX idx_cf_durable_run_expired_lease
    ON public.cf_durable_run(lease_until, run_id) WHERE status = 'RUNNING';
CREATE INDEX idx_cf_durable_run_recent
    ON public.cf_durable_run(created_at DESC, run_id DESC);
CREATE INDEX idx_cf_durable_run_namespace_recent
    ON public.cf_durable_run(namespace, created_at DESC, run_id DESC);
CREATE INDEX idx_cf_durable_run_process_recent
    ON public.cf_durable_run(namespace, process_code, created_at DESC, run_id DESC);
CREATE INDEX idx_cf_durable_run_retention
    ON public.cf_durable_run(completed_at, run_id)
    WHERE status IN ('SUCCEEDED', 'FAILED', 'CANCELLED');

CREATE INDEX idx_cf_durable_run_purging
    ON public.cf_durable_run(purging_started_at, run_id) WHERE purging_started_at IS NOT NULL;

-- SQL cannot inspect the opaque continuation, so each Run records the exact stored Processes its
-- continuation may enter.  These rows are reachability references, not a second execution graph.
CREATE TABLE public.cf_durable_run_recovery_process (
    run_id       uuid NOT NULL REFERENCES public.cf_durable_run(run_id)
                 ON UPDATE RESTRICT ON DELETE RESTRICT,
    process_id   uuid NOT NULL REFERENCES public.cf_durable_process(process_id)
                 ON UPDATE RESTRICT ON DELETE RESTRICT,
    PRIMARY KEY (run_id, process_id)
);

CREATE INDEX idx_cf_durable_run_recovery_process_process_id
    ON public.cf_durable_run_recovery_process(process_id, run_id);

-- EXTERNAL and TIMER are one occurrence state machine.  Only their readiness predicate differs;
-- partial indexes preserve the different polling paths without duplicating lifecycle code.
CREATE TABLE public.cf_durable_wait (
    wait_id               uuid PRIMARY KEY,
    run_id                uuid NOT NULL REFERENCES public.cf_durable_run(run_id)
                          ON UPDATE RESTRICT ON DELETE RESTRICT,
    occurrence_sequence   bigint NOT NULL,
    process_id            uuid NOT NULL REFERENCES public.cf_durable_process(process_id)
                          ON UPDATE RESTRICT ON DELETE RESTRICT,
    process_invocation_id bigint NOT NULL,
    frontier_id           varchar(128) COLLATE "C" NOT NULL,
    element_id            varchar(128) COLLATE "C" NOT NULL,
    kind                  varchar(8) COLLATE "C" NOT NULL,
    event_name            varchar(512) COLLATE "C",
    token_digest          char(64) COLLATE "C",
    due_at                timestamptz,
    status                varchar(12) COLLATE "C" NOT NULL DEFAULT 'ACTIVE',
    resolution_kind       varchar(10) COLLATE "C",
    result_envelope       bytea,
    created_at            timestamptz NOT NULL DEFAULT clock_timestamp(),
    resolved_at           timestamptz,
    consumed_at           timestamptz,
    CONSTRAINT uq_cf_durable_wait_position UNIQUE (run_id, occurrence_sequence),
    CONSTRAINT fk_cf_durable_wait_recovery_process FOREIGN KEY (run_id, process_id)
        REFERENCES public.cf_durable_run_recovery_process(run_id, process_id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT ck_cf_durable_wait_sequence CHECK (occurrence_sequence > 0),
    CONSTRAINT ck_cf_durable_wait_invocation CHECK (process_invocation_id >= 0),
    CONSTRAINT ck_cf_durable_wait_frontier CHECK (frontier_id <> ''),
    CONSTRAINT ck_cf_durable_wait_kind CHECK (kind IN ('EXTERNAL', 'TIMER')),
    CONSTRAINT ck_cf_durable_wait_status CHECK (status IN ('ACTIVE', 'RESOLVED', 'CANCELLED')),
    CONSTRAINT ck_cf_durable_wait_shape CHECK (
        (kind = 'EXTERNAL' AND (event_name IS NULL OR event_name <> '')
         AND token_digest IS NOT NULL
         AND token_digest ~ '^[0-9a-f]{64}$')
        OR (kind = 'TIMER' AND event_name IS NULL AND token_digest IS NULL
            AND due_at IS NOT NULL)),
    CONSTRAINT ck_cf_durable_wait_result CHECK (
        (status = 'ACTIVE' AND resolution_kind IS NULL
         AND result_envelope IS NULL AND resolved_at IS NULL)
        OR (status = 'RESOLVED' AND resolution_kind IS NOT NULL
            AND result_envelope IS NOT NULL AND resolved_at IS NOT NULL
            AND ((kind = 'EXTERNAL' AND resolution_kind IN ('COMPLETED', 'TIMED_OUT'))
                 OR (kind = 'TIMER' AND resolution_kind = 'FIRED')))
        OR (status = 'CANCELLED' AND resolution_kind IS NULL
            AND result_envelope IS NULL AND resolved_at IS NOT NULL)),
    CONSTRAINT ck_cf_durable_wait_payload CHECK (
        result_envelope IS NULL OR (
            octet_length(result_envelope) BETWEEN 5 AND 4194304
            AND substring(result_envelope FROM 1 FOR 3) = decode('434644', 'hex'))),
    -- Wall-clock observations may regress; due times still gate timeout and firing.
    CONSTRAINT ck_cf_durable_wait_lifetime CHECK (
        (resolution_kind <> 'TIMED_OUT' OR (due_at IS NOT NULL AND resolved_at >= due_at))
        AND (resolution_kind <> 'FIRED' OR (due_at IS NOT NULL AND resolved_at >= due_at))
        AND (consumed_at IS NULL OR status = 'RESOLVED'))
);

CREATE UNIQUE INDEX uq_cf_durable_wait_token
    ON public.cf_durable_wait(token_digest) WHERE kind = 'EXTERNAL';
CREATE INDEX idx_cf_durable_wait_active_run
    ON public.cf_durable_wait(run_id, frontier_id, occurrence_sequence) WHERE status = 'ACTIVE';
CREATE INDEX idx_cf_durable_wait_due
    ON public.cf_durable_wait(due_at, wait_id)
    WHERE status = 'ACTIVE' AND due_at IS NOT NULL;
CREATE INDEX idx_cf_durable_wait_resolved_unconsumed
    ON public.cf_durable_wait(run_id, frontier_id, occurrence_sequence)
    WHERE status = 'RESOLVED' AND consumed_at IS NULL;
CREATE INDEX idx_cf_durable_wait_consumed_retention
    ON public.cf_durable_wait(consumed_at, wait_id) WHERE consumed_at IS NOT NULL;

CREATE TABLE public.cf_durable_effect (
    effect_id              uuid PRIMARY KEY,
    run_id                 uuid NOT NULL REFERENCES public.cf_durable_run(run_id)
                           ON UPDATE RESTRICT ON DELETE RESTRICT,
    occurrence_sequence    bigint NOT NULL,
    process_id             uuid NOT NULL REFERENCES public.cf_durable_process(process_id)
                           ON UPDATE RESTRICT ON DELETE RESTRICT,
    process_invocation_id  bigint NOT NULL,
    frontier_id            varchar(128) COLLATE "C" NOT NULL,
    element_id             varchar(128) COLLATE "C" NOT NULL,
    recovery_mode          varchar(12) COLLATE "C" NOT NULL,
    max_attempts           integer NOT NULL,
    max_reconcile_attempts integer NOT NULL,
    retry_delay_ms         bigint,
    recovery_deadline_ms   bigint,
    input_envelope         bytea NOT NULL,
    result_envelope        bytea,
    status                 varchar(12) COLLATE "C" NOT NULL DEFAULT 'PENDING',
    running_operation      varchar(12) COLLATE "C",
    dispatch_attempts      integer NOT NULL DEFAULT 0,
    reconcile_attempts     integer NOT NULL DEFAULT 0,
    available_at           timestamptz NOT NULL DEFAULT clock_timestamp(),
    lease_owner            varchar(128) COLLATE "C",
    lease_token            uuid,
    lease_until            timestamptz,
    unknown_since          timestamptz,
    readiness_code         varchar(64) COLLATE "C",
    review_required_at     timestamptz,
    review_reason          varchar(2048) COLLATE "C",
    review_revision        bigint NOT NULL DEFAULT 0,
    resolved_review_revision bigint,
    resolution_decision      varchar(40),
    created_at             timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at             timestamptz NOT NULL DEFAULT clock_timestamp(),
    completed_at           timestamptz,
    consumed_at            timestamptz,
    CONSTRAINT uq_cf_durable_effect_position UNIQUE (run_id, occurrence_sequence),
    CONSTRAINT fk_cf_durable_effect_recovery_process FOREIGN KEY (run_id, process_id)
        REFERENCES public.cf_durable_run_recovery_process(run_id, process_id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT ck_cf_durable_effect_sequence CHECK (occurrence_sequence > 0),
    CONSTRAINT ck_cf_durable_effect_invocation CHECK (process_invocation_id >= 0),
    CONSTRAINT ck_cf_durable_effect_frontier CHECK (frontier_id <> ''),
    CONSTRAINT ck_cf_durable_effect_status CHECK (status IN (
        'PENDING', 'RUNNING', 'UNKNOWN', 'COMPLETED', 'CANCELLED')),
    CONSTRAINT ck_cf_durable_effect_operation CHECK (
        running_operation IS NULL OR running_operation IN ('DISPATCH', 'RECONCILE')),
    CONSTRAINT ck_cf_durable_effect_resolution CHECK (
        (resolved_review_revision IS NULL AND resolution_decision IS NULL)
        OR (resolved_review_revision IS NOT NULL AND resolved_review_revision >= 0
            AND resolved_review_revision <= review_revision
            AND resolution_decision IS NOT NULL AND resolution_decision IN
                ('CONFIRM_SUCCEEDED', 'CONFIRM_NOT_EXECUTED_RETRY', 'FAIL_RUN'))),
    CONSTRAINT ck_cf_durable_effect_counters CHECK (
        dispatch_attempts >= 0 AND reconcile_attempts >= 0 AND review_revision >= 0),
    CONSTRAINT ck_cf_durable_effect_recovery CHECK (
        max_attempts BETWEEN 1 AND 100
        AND max_reconcile_attempts BETWEEN 0 AND 1000
        AND (retry_delay_ms IS NULL OR retry_delay_ms BETWEEN 1 AND 86400000)
        AND (recovery_deadline_ms IS NULL OR recovery_deadline_ms BETWEEN 1 AND 2592000000)
        AND (
            (recovery_mode = 'MANUAL' AND max_attempts = 1
             AND max_reconcile_attempts = 0 AND retry_delay_ms IS NULL
             AND recovery_deadline_ms IS NULL)
            OR (recovery_mode = 'RETRY' AND max_attempts >= 2
                AND max_reconcile_attempts = 0
                AND retry_delay_ms IS NOT NULL)
            OR (recovery_mode = 'RECONCILE' AND max_reconcile_attempts > 0
                AND retry_delay_ms IS NOT NULL))),
    CONSTRAINT ck_cf_durable_effect_payload CHECK (
        octet_length(input_envelope) BETWEEN 5 AND 4194304
        AND substring(input_envelope FROM 1 FOR 3) = decode('434644', 'hex')
        AND (result_envelope IS NULL OR (
            octet_length(result_envelope) BETWEEN 5 AND 4194304
            AND substring(result_envelope FROM 1 FOR 3) = decode('434644', 'hex')))),
    CONSTRAINT ck_cf_durable_effect_lease CHECK (
        (status = 'RUNNING' AND running_operation IS NOT NULL
         AND lease_owner IS NOT NULL AND lease_token IS NOT NULL AND lease_until IS NOT NULL)
        OR (status <> 'RUNNING' AND running_operation IS NULL
            AND lease_owner IS NULL AND lease_token IS NULL AND lease_until IS NULL)),
    -- Queue readiness does not settle an earlier external invocation.
    CONSTRAINT ck_cf_durable_effect_unknown CHECK (
        (status = 'UNKNOWN' AND unknown_since IS NOT NULL)
        OR (status = 'RUNNING' AND running_operation = 'RECONCILE' AND unknown_since IS NOT NULL)
        OR ((status = 'PENDING' OR (status = 'RUNNING' AND running_operation = 'DISPATCH'))
            AND (unknown_since IS NULL OR recovery_mode = 'RETRY'))
        OR (status IN ('COMPLETED', 'CANCELLED') AND unknown_since IS NULL)),
    CONSTRAINT ck_cf_durable_effect_review CHECK (
        (review_required_at IS NULL AND review_reason IS NULL)
        OR ((status = 'UNKNOWN' OR (status = 'PENDING' AND unknown_since IS NULL))
            AND review_required_at IS NOT NULL AND review_reason IS NOT NULL AND review_revision > 0)),
    CONSTRAINT ck_cf_durable_effect_readiness CHECK (
        (readiness_code IS NULL OR status IN ('PENDING', 'UNKNOWN'))
        AND (readiness_code IS NULL OR readiness_code IN (
            'PROCESS_RUNTIME_NOT_READY', 'ACTION_NOT_READY',
            'RECONCILE_ACTION_NOT_READY'))),
    CONSTRAINT ck_cf_durable_effect_terminal CHECK (
        (status = 'COMPLETED' AND result_envelope IS NOT NULL AND completed_at IS NOT NULL)
        OR (status = 'CANCELLED' AND result_envelope IS NULL AND completed_at IS NOT NULL)
        OR (status NOT IN ('COMPLETED', 'CANCELLED')
            AND result_envelope IS NULL AND completed_at IS NULL)),
    CONSTRAINT ck_cf_durable_effect_lifetime CHECK (
        consumed_at IS NULL OR status = 'COMPLETED')
);

CREATE INDEX idx_cf_durable_effect_active_run
    ON public.cf_durable_effect(run_id, frontier_id, occurrence_sequence)
    WHERE status IN ('PENDING', 'RUNNING', 'UNKNOWN');
CREATE INDEX idx_cf_durable_effect_pending
    ON public.cf_durable_effect(available_at, created_at, effect_id)
    WHERE status = 'PENDING' AND review_required_at IS NULL;
CREATE INDEX idx_cf_durable_effect_unknown
    ON public.cf_durable_effect(available_at, created_at, effect_id)
    WHERE status = 'UNKNOWN' AND review_required_at IS NULL;
CREATE INDEX idx_cf_durable_effect_expired_lease
    ON public.cf_durable_effect(lease_until, effect_id) WHERE status = 'RUNNING';
CREATE INDEX idx_cf_durable_effect_review
    ON public.cf_durable_effect(review_required_at, effect_id)
    WHERE review_required_at IS NOT NULL;
CREATE INDEX idx_cf_durable_effect_completed_unconsumed
    ON public.cf_durable_effect(run_id, frontier_id, occurrence_sequence)
    WHERE status = 'COMPLETED' AND consumed_at IS NULL;
CREATE INDEX idx_cf_durable_effect_consumed_retention
    ON public.cf_durable_effect(consumed_at, effect_id) WHERE consumed_at IS NOT NULL;

-- Audit/diagnostic facts only.  Journal is not a recovery source and is not mirrored 1:1 to Outbox.
CREATE TABLE public.cf_durable_journal (
    run_id                 uuid NOT NULL REFERENCES public.cf_durable_run(run_id)
                           ON UPDATE RESTRICT ON DELETE RESTRICT,
    sequence               bigint NOT NULL,
    fact_type              varchar(64) COLLATE "C" NOT NULL,
    fact_envelope          bytea,
    occurred_at            timestamptz NOT NULL DEFAULT clock_timestamp(),
    CONSTRAINT pk_cf_durable_journal PRIMARY KEY (run_id, sequence),
    CONSTRAINT ck_cf_durable_journal_sequence CHECK (sequence > 0),
    CONSTRAINT ck_cf_durable_journal_type CHECK (fact_type ~ '^[A-Z][A-Z0-9_]*$'),
    CONSTRAINT ck_cf_durable_journal_payload CHECK (
        fact_envelope IS NULL OR (
            octet_length(fact_envelope) BETWEEN 5 AND 4194304
            AND substring(fact_envelope FROM 1 FOR 3) = decode('434644', 'hex')))
);

CREATE INDEX idx_cf_durable_journal_time
    ON public.cf_durable_journal(occurred_at, run_id, sequence);

CREATE FUNCTION public.cf_durable_journal_reject_update() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    RAISE EXCEPTION 'CompileFlow Journal facts are append-only';
END;
$$;

CREATE TRIGGER trg_cf_durable_journal_append_only
BEFORE UPDATE ON public.cf_durable_journal
FOR EACH ROW EXECUTE FUNCTION public.cf_durable_journal_reject_update();

-- Closed Kernel Integration Event set.  event_id is both the row identity and the sink idempotency
-- identity.  There is deliberately no foreign key to Journal, because their retention differs.
CREATE TABLE public.cf_durable_outbox (
    event_id               uuid PRIMARY KEY,
    run_id                 uuid NOT NULL REFERENCES public.cf_durable_run(run_id)
                           ON UPDATE RESTRICT ON DELETE RESTRICT,
    event_type             varchar(32) COLLATE "C" NOT NULL,
    occurrence_id          uuid,
    payload_envelope       bytea NOT NULL,
    status                 varchar(12) COLLATE "C" NOT NULL DEFAULT 'PENDING',
    attempt_count          integer NOT NULL DEFAULT 0,
    revision               bigint NOT NULL DEFAULT 0,
    available_at           timestamptz NOT NULL DEFAULT clock_timestamp(),
    lease_owner            varchar(128) COLLATE "C",
    lease_token            uuid,
    lease_until            timestamptz,
    created_at             timestamptz NOT NULL DEFAULT clock_timestamp(),
    completed_at           timestamptz,
    CONSTRAINT ck_cf_durable_outbox_type CHECK (event_type IN (
        'WAIT_COMMITTED', 'EFFECT_REVIEW_REQUIRED',
        'RUN_SUCCEEDED', 'RUN_FAILED', 'RUN_CANCELLED')),
    CONSTRAINT ck_cf_durable_outbox_occurrence CHECK (
        (event_type IN ('WAIT_COMMITTED', 'EFFECT_REVIEW_REQUIRED') AND occurrence_id IS NOT NULL)
        OR (event_type IN ('RUN_SUCCEEDED', 'RUN_FAILED', 'RUN_CANCELLED') AND occurrence_id IS NULL)),
    CONSTRAINT ck_cf_durable_outbox_status CHECK (status IN (
        'PENDING', 'DELIVERING', 'DELIVERED', 'ABANDONED')),
    CONSTRAINT ck_cf_durable_outbox_attempts CHECK (attempt_count >= 0 AND revision >= 0),
    CONSTRAINT ck_cf_durable_outbox_payload CHECK (
        octet_length(payload_envelope) BETWEEN 5 AND 4194304
        AND substring(payload_envelope FROM 1 FOR 3) = decode('434644', 'hex')),
    CONSTRAINT ck_cf_durable_outbox_lease CHECK (
        (status = 'DELIVERING' AND lease_owner IS NOT NULL
         AND lease_token IS NOT NULL AND lease_until IS NOT NULL)
        OR (status <> 'DELIVERING' AND lease_owner IS NULL
            AND lease_token IS NULL AND lease_until IS NULL)),
    CONSTRAINT ck_cf_durable_outbox_terminal CHECK (
        (status IN ('DELIVERED', 'ABANDONED') AND completed_at IS NOT NULL)
        OR (status NOT IN ('DELIVERED', 'ABANDONED') AND completed_at IS NULL))
);

CREATE INDEX idx_cf_durable_outbox_dispatch
    ON public.cf_durable_outbox(available_at, created_at, event_id) WHERE status = 'PENDING';
CREATE INDEX idx_cf_durable_outbox_expired_lease
    ON public.cf_durable_outbox(lease_until, event_id) WHERE status = 'DELIVERING';
CREATE INDEX idx_cf_durable_outbox_operator
    ON public.cf_durable_outbox(status, created_at DESC, event_id DESC);
CREATE INDEX idx_cf_durable_outbox_recent
    ON public.cf_durable_outbox(created_at DESC, event_id DESC);
CREATE INDEX idx_cf_durable_outbox_occurrence
    ON public.cf_durable_outbox(run_id, event_type, occurrence_id);

-- Internal adapter attempt identity and returned evidence; no business-proof vocabulary.
-- Timestamps are observations, not ordering fences: database wall time may move backwards.
CREATE TABLE public.cf_durable_effect_attempt (
    attempt_token uuid NOT NULL,
    run_id uuid NOT NULL,
    effect_id uuid NOT NULL,
    process_id uuid NOT NULL,
    frontier_id varchar(128) COLLATE "C" NOT NULL,
    element_id varchar(128) COLLATE "C" NOT NULL,
    operation varchar(12) COLLATE "C" NOT NULL,
    input_digest char(64) COLLATE "C" NOT NULL,
    issued_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    started_at timestamptz,
    not_executed_at timestamptz,
    result_envelope bytea,
    result_receipt varchar(12) COLLATE "C",
    recorded_at timestamptz,
    conflicting_result bytea,
    CONSTRAINT pk_cf_durable_effect_attempt PRIMARY KEY (attempt_token),
    CONSTRAINT fk_cf_durable_effect_attempt_run FOREIGN KEY (run_id)
        REFERENCES public.cf_durable_run(run_id) ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT ck_cf_durable_effect_attempt_operation CHECK (operation IN ('DISPATCH','RECONCILE')),
    CONSTRAINT ck_cf_durable_effect_attempt_result CHECK (
        (result_envelope IS NULL AND result_receipt IS NULL AND recorded_at IS NULL AND conflicting_result IS NULL)
        OR (result_envelope IS NOT NULL AND result_receipt IN ('ACCEPTED','RETAINED','DIFFERENT')
            AND result_receipt IS NOT NULL AND recorded_at IS NOT NULL AND started_at IS NOT NULL)),
    CONSTRAINT ck_cf_durable_effect_attempt_payload CHECK (
        input_digest ~ '^[0-9a-f]{64}$'
        AND (result_envelope IS NULL OR octet_length(result_envelope) BETWEEN 5 AND 4194304)
        AND (conflicting_result IS NULL OR octet_length(conflicting_result) BETWEEN 5 AND 4194304))
);
CREATE INDEX idx_cf_durable_effect_attempt_run ON public.cf_durable_effect_attempt(run_id, effect_id, attempt_token);
-- Store computes the original input digest itself; callers never supply a trusted digest.
-- This compact binding survives consumed-occurrence retention without copying input per attempt.
-- Readiness release removes only never-begun attempts. Begun attempts and evidence remain
-- until Run retention removes them within its existing bounded physical-row budget.
CREATE FUNCTION public.cf_durable_effect_attempt_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF ROW(NEW.attempt_token, NEW.run_id, NEW.effect_id, NEW.process_id, NEW.frontier_id, NEW.element_id, NEW.operation, NEW.input_digest, NEW.issued_at) IS DISTINCT FROM
       ROW(OLD.attempt_token, OLD.run_id, OLD.effect_id, OLD.process_id, OLD.frontier_id, OLD.element_id, OLD.operation, OLD.input_digest, OLD.issued_at) THEN
        RAISE EXCEPTION 'Effect attempt identity is immutable';
    END IF;
    IF OLD.started_at IS NOT NULL AND ROW(NEW.started_at) IS DISTINCT FROM ROW(OLD.started_at) THEN
        RAISE EXCEPTION 'Effect attempt evidence is write-once';
    END IF;
    IF OLD.not_executed_at IS NOT NULL AND ROW(NEW.not_executed_at) IS DISTINCT FROM ROW(OLD.not_executed_at) THEN
        RAISE EXCEPTION 'Effect attempt evidence is write-once';
    END IF;
    IF OLD.result_envelope IS NOT NULL AND ROW(NEW.result_envelope, NEW.result_receipt, NEW.recorded_at) IS DISTINCT FROM ROW(OLD.result_envelope, OLD.result_receipt, OLD.recorded_at) THEN
        RAISE EXCEPTION 'Effect attempt evidence is write-once';
    END IF;
    IF OLD.conflicting_result IS NOT NULL AND ROW(NEW.conflicting_result) IS DISTINCT FROM ROW(OLD.conflicting_result) THEN
        RAISE EXCEPTION 'Effect attempt evidence is write-once';
    END IF;
    RETURN NEW;
END;
$$;
CREATE TRIGGER trg_cf_durable_effect_attempt_guard BEFORE UPDATE ON public.cf_durable_effect_attempt
FOR EACH ROW EXECUTE FUNCTION public.cf_durable_effect_attempt_guard();

-- Accepted facts commit with the Run turn, independently of audit and delivery.
CREATE TABLE public.cf_durable_emission (
 run_id uuid NOT NULL,
 CONSTRAINT fk_cf_durable_emission_run FOREIGN KEY (run_id) REFERENCES public.cf_durable_run(run_id) ON UPDATE RESTRICT ON DELETE RESTRICT,
 emission_seq bigint NOT NULL CONSTRAINT ck_cf_durable_emission_sequence CHECK (emission_seq > 0),
 schema_id varchar(160) COLLATE "C" NOT NULL,
 payload bytea NOT NULL CONSTRAINT ck_cf_durable_emission_payload CHECK (octet_length(payload) BETWEEN 5 AND 4194304),
 digest char(64) COLLATE "C" NOT NULL CONSTRAINT ck_cf_durable_emission_digest CHECK (digest ~ '^[0-9a-f]{64}$'),
 PRIMARY KEY(run_id, emission_seq)
);
CREATE FUNCTION public.cf_durable_emission_immutable() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN RAISE EXCEPTION 'Accepted emissions are immutable'; END;
$$;
CREATE TRIGGER trg_cf_durable_emission_immutable BEFORE UPDATE ON public.cf_durable_emission
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_emission_immutable();

CREATE FUNCTION public.cf_durable_stop_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
 IF ROW(NEW.stop_mode, NEW.stop_drain_millis, NEW.stop_authorization) IS DISTINCT FROM ROW(OLD.stop_mode, OLD.stop_drain_millis, OLD.stop_authorization) THEN
  RAISE EXCEPTION 'Admission stop policy is immutable';
 END IF;
 IF OLD.termination_kind IS NOT NULL AND ROW(NEW.termination_kind, NEW.termination_requested_at, NEW.termination_id, NEW.termination_origin, NEW.termination_deadline, NEW.failure_code, NEW.failure_message) IS DISTINCT FROM ROW(OLD.termination_kind, OLD.termination_requested_at, OLD.termination_id, OLD.termination_origin, OLD.termination_deadline, OLD.failure_code, OLD.failure_message) THEN
  RAISE EXCEPTION 'First stop intent is immutable';
 END IF;
 IF OLD.unresolved_at_seal IS NOT NULL AND NEW.unresolved_at_seal IS DISTINCT FROM OLD.unresolved_at_seal THEN
  RAISE EXCEPTION 'Historical unresolved seal is immutable';
 END IF;
 IF OLD.emission_sealed_seq IS NOT NULL AND ROW(NEW.emission_sealed_seq, NEW.emission_sealed_at, NEW.last_emission_seq)
 IS DISTINCT FROM ROW(OLD.emission_sealed_seq, OLD.emission_sealed_at, OLD.last_emission_seq) THEN
  RAISE EXCEPTION 'Publication seal is immutable';
 END IF;
 IF OLD.status IN ('SUCCEEDED','FAILED','CANCELLED') AND ROW(NEW.status, NEW.continuation_envelope, NEW.completed_at, NEW.last_emission_seq, NEW.final_emission_seq, NEW.emission_sealed_seq, NEW.emission_sealed_at) IS DISTINCT FROM ROW(OLD.status, OLD.continuation_envelope, OLD.completed_at, OLD.last_emission_seq, OLD.final_emission_seq, OLD.emission_sealed_seq, OLD.emission_sealed_at) THEN
  RAISE EXCEPTION 'Sealed execution cannot reopen';
 END IF;
 RETURN NEW;
END;
$$;
CREATE TRIGGER trg_cf_durable_stop_guard BEFORE UPDATE ON public.cf_durable_run
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_stop_guard();

CREATE INDEX idx_cf_durable_run_execution_requirement
 ON public.cf_durable_run(execution_requirement_ref,run_id) WHERE execution_requirement_ref IS NOT NULL;
CREATE INDEX idx_cf_durable_run_execution_runnable
 ON public.cf_durable_run(execution_requirement_ref,available_at,created_at,run_id) WHERE status='RUNNABLE';

CREATE FUNCTION public.cf_durable_execution_contract_version() RETURNS integer
 LANGUAGE sql IMMUTABLE SET search_path = pg_catalog AS $$ SELECT 1 $$;

-- Version protocol, not authentication against a principal able to issue arbitrary SQL.
-- The xid prevents a session-level/pool leftover from impersonating this transaction's protocol.
CREATE FUNCTION public.cf_durable_require_execution_protocol() RETURNS trigger
 LANGUAGE plpgsql SET search_path = pg_catalog AS $$
DECLARE refs text[]; requirement text; original_run uuid; current_run uuid; mode text;
BEGIN
 IF TG_TABLE_NAME = 'cf_durable_run' THEN
  IF TG_OP = 'UPDATE' AND OLD.execution_requirement_ref IS DISTINCT FROM NEW.execution_requirement_ref THEN
   RAISE EXCEPTION USING ERRCODE='P0001', MESSAGE='CF_EXECUTION_REQUIREMENT_IMMUTABLE';
  END IF;
  IF TG_OP='DELETE' THEN refs := ARRAY[OLD.execution_requirement_ref::text];
  ELSE refs := ARRAY[NEW.execution_requirement_ref::text]; END IF;
 ELSE
  IF TG_OP <> 'INSERT' THEN original_run := OLD.run_id; END IF;
  IF TG_OP <> 'DELETE' THEN current_run := NEW.run_id; END IF;
  SELECT array_agg(DISTINCT r.execution_requirement_ref::text) INTO refs
   FROM public.cf_durable_run r WHERE r.run_id IN (original_run,current_run)
    AND r.execution_requirement_ref IS NOT NULL;
 END IF;
 FOREACH requirement IN ARRAY COALESCE(refs,ARRAY[]::text[]) LOOP
  IF requirement IS NULL THEN CONTINUE; END IF;
  IF current_setting('compileflow.durable_store_contract',true) IS DISTINCT FROM 'execution-requirement/1'
     OR current_setting('compileflow.durable_store_xid',true) IS DISTINCT FROM pg_current_xact_id()::text THEN
   RAISE EXCEPTION USING ERRCODE='P0001', MESSAGE='CF_EXECUTION_PROTOCOL_REQUIRED';
  END IF;
  mode := current_setting('compileflow.durable_claim_mode',true);
  IF mode = 'registered' THEN
   IF (requirement = ANY(string_to_array(current_setting('compileflow.durable_claim_refs',true),','))) IS NOT TRUE THEN
    RAISE EXCEPTION USING ERRCODE='P0001', MESSAGE='CF_EXECUTION_CLAIM_MISMATCH';
   END IF;
  ELSIF mode IS DISTINCT FROM 'maintenance' THEN
   RAISE EXCEPTION USING ERRCODE='P0001', MESSAGE='CF_EXECUTION_CLAIM_MISMATCH';
  END IF;
 END LOOP;
 IF TG_OP='DELETE' THEN RETURN OLD; ELSE RETURN NEW; END IF;
END;
$$;

CREATE TRIGGER trg_cf_execution_protocol_cf_durable_run BEFORE INSERT OR UPDATE OR DELETE ON public.cf_durable_run
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_require_execution_protocol();
ALTER TABLE public.cf_durable_run ENABLE ALWAYS TRIGGER trg_cf_execution_protocol_cf_durable_run;

CREATE TRIGGER trg_cf_execution_protocol_cf_durable_run_recovery_process BEFORE INSERT OR UPDATE OR DELETE ON public.cf_durable_run_recovery_process
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_require_execution_protocol();
ALTER TABLE public.cf_durable_run_recovery_process ENABLE ALWAYS TRIGGER trg_cf_execution_protocol_cf_durable_run_recovery_process;

CREATE TRIGGER trg_cf_execution_protocol_cf_durable_wait BEFORE INSERT OR UPDATE OR DELETE ON public.cf_durable_wait
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_require_execution_protocol();
ALTER TABLE public.cf_durable_wait ENABLE ALWAYS TRIGGER trg_cf_execution_protocol_cf_durable_wait;

CREATE TRIGGER trg_cf_execution_protocol_cf_durable_effect BEFORE INSERT OR UPDATE OR DELETE ON public.cf_durable_effect
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_require_execution_protocol();
ALTER TABLE public.cf_durable_effect ENABLE ALWAYS TRIGGER trg_cf_execution_protocol_cf_durable_effect;

CREATE TRIGGER trg_cf_execution_protocol_cf_durable_journal BEFORE INSERT OR UPDATE OR DELETE ON public.cf_durable_journal
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_require_execution_protocol();
ALTER TABLE public.cf_durable_journal ENABLE ALWAYS TRIGGER trg_cf_execution_protocol_cf_durable_journal;

CREATE TRIGGER trg_cf_execution_protocol_cf_durable_outbox BEFORE INSERT OR UPDATE OR DELETE ON public.cf_durable_outbox
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_require_execution_protocol();
ALTER TABLE public.cf_durable_outbox ENABLE ALWAYS TRIGGER trg_cf_execution_protocol_cf_durable_outbox;

CREATE TRIGGER trg_cf_execution_protocol_cf_durable_effect_attempt BEFORE INSERT OR UPDATE OR DELETE ON public.cf_durable_effect_attempt
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_require_execution_protocol();
ALTER TABLE public.cf_durable_effect_attempt ENABLE ALWAYS TRIGGER trg_cf_execution_protocol_cf_durable_effect_attempt;

CREATE TRIGGER trg_cf_execution_protocol_cf_durable_emission BEFORE INSERT OR UPDATE OR DELETE ON public.cf_durable_emission
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_require_execution_protocol();
ALTER TABLE public.cf_durable_emission ENABLE ALWAYS TRIGGER trg_cf_execution_protocol_cf_durable_emission;

CREATE TABLE public.cf_durable_run_hold (
 run_id uuid NOT NULL REFERENCES public.cf_durable_run(run_id) ON UPDATE RESTRICT ON DELETE RESTRICT,
 cause_scope varchar(256) COLLATE "C" NOT NULL,
 cause_id varchar(256) COLLATE "C" NOT NULL,
 cause_origin_ref char(64) COLLATE "C" NOT NULL,
 state varchar(16) COLLATE "C" NOT NULL,
 add_command_id varchar(256) COLLATE "C",
 add_intent_digest char(64) COLLATE "C",
 add_result_bytes bytea,
 add_result_digest char(64) COLLATE "C",
 release_command_id varchar(256) COLLATE "C",
 release_intent_digest char(64) COLLATE "C",
 release_result_bytes bytea,
 release_result_digest char(64) COLLATE "C",
 PRIMARY KEY(run_id,cause_scope,cause_id),
 CONSTRAINT ck_cf_hold_identity CHECK(cause_scope ~ '^[A-Za-z0-9._~-]+$' AND cause_id ~ '^[A-Za-z0-9._~-]+$' AND cause_origin_ref ~ '^[0-9a-f]{64}$'),
 CONSTRAINT ck_cf_hold_state CHECK(state IN ('ACTIVE','CLOSED') AND (state<>'ACTIVE' OR (add_command_id IS NOT NULL AND release_command_id IS NULL))),
 CONSTRAINT ck_cf_hold_add CHECK(((add_command_id IS NULL AND add_intent_digest IS NULL AND add_result_bytes IS NULL AND add_result_digest IS NULL)
 OR(add_command_id=cause_id AND add_intent_digest ~ '^[0-9a-f]{64}$' AND add_result_digest ~ '^[0-9a-f]{64}$' AND octet_length(add_result_bytes) BETWEEN 1 AND 16384)) IS TRUE),
 CONSTRAINT ck_cf_hold_release CHECK(((release_command_id IS NULL AND release_intent_digest IS NULL AND release_result_bytes IS NULL AND release_result_digest IS NULL)
 OR(release_command_id ~ '^[A-Za-z0-9._~-]+$' AND release_command_id<>cause_id AND release_intent_digest ~ '^[0-9a-f]{64}$' AND release_result_digest ~ '^[0-9a-f]{64}$' AND octet_length(release_result_bytes) BETWEEN 1 AND 16384)) IS TRUE),
 CONSTRAINT ck_cf_hold_result CHECK(add_command_id IS NOT NULL OR release_command_id IS NOT NULL)
);
CREATE UNIQUE INDEX idx_cf_hold_release_command ON public.cf_durable_run_hold(run_id,cause_scope,release_command_id) WHERE release_command_id IS NOT NULL;
CREATE INDEX idx_cf_hold_active ON public.cf_durable_run_hold(run_id) WHERE state='ACTIVE';

CREATE FUNCTION public.cf_durable_hold_contract_version() RETURNS integer
 LANGUAGE sql IMMUTABLE SET search_path=pg_catalog AS $$ SELECT 1 $$;

-- Version protocol, not an authorization sandbox against arbitrary SQL administrators.
-- Held Runs require a transaction-local hold protocol marker bound to the current transaction.
CREATE FUNCTION public.cf_durable_require_hold_protocol() RETURNS trigger
 LANGUAGE plpgsql SET search_path=pg_catalog AS $$
DECLARE protected boolean; original_run uuid; current_run uuid; purging timestamptz;
BEGIN
 IF TG_TABLE_NAME='cf_durable_run' THEN
  IF TG_OP='UPDATE' AND ROW(OLD.hold_authority_id,OLD.hold_max_causes,OLD.hold_policy_ref)
       IS DISTINCT FROM ROW(NEW.hold_authority_id,NEW.hold_max_causes,NEW.hold_policy_ref) THEN
   RAISE EXCEPTION USING ERRCODE='P0001',MESSAGE='CF_HOLD_POLICY_IMMUTABLE';
  END IF;
  IF TG_OP='DELETE' THEN protected:=OLD.hold_policy_ref IS NOT NULL;
  ELSE protected:=NEW.hold_policy_ref IS NOT NULL; END IF;
  IF TG_OP='INSERT' AND (NEW.hold_cause_count<>0 OR NEW.hold_revision<>0) THEN
   RAISE EXCEPTION USING ERRCODE='P0001',MESSAGE='CF_HOLD_INITIAL_COUNTERS';
  END IF;
  IF TG_OP='UPDATE' AND (NEW.hold_cause_count<OLD.hold_cause_count OR NEW.hold_revision<OLD.hold_revision) THEN
   RAISE EXCEPTION USING ERRCODE='P0001',MESSAGE='CF_HOLD_COUNTERS_IMMUTABLE';
  END IF;
 ELSE
  IF TG_OP<>'INSERT' THEN original_run:=OLD.run_id; END IF;
  IF TG_OP<>'DELETE' THEN current_run:=NEW.run_id; END IF;
  SELECT EXISTS(SELECT 1 FROM public.cf_durable_run r WHERE r.run_id IN(original_run,current_run) AND r.hold_policy_ref IS NOT NULL) INTO protected;
 END IF;
 IF protected AND (current_setting('compileflow.durable_hold_contract',true) IS DISTINCT FROM 'run-admission-holds/1'
   OR current_setting('compileflow.durable_store_xid',true) IS DISTINCT FROM pg_current_xact_id()::text) THEN
  RAISE EXCEPTION USING ERRCODE='P0001',MESSAGE='CF_HOLD_PROTOCOL_REQUIRED';
 END IF;
 IF TG_TABLE_NAME='cf_durable_run_hold' THEN
  SELECT r.purging_started_at INTO purging FROM public.cf_durable_run r
   WHERE r.run_id=COALESCE(current_run,original_run) AND r.hold_policy_ref IS NOT NULL FOR UPDATE;
  IF NOT FOUND THEN RAISE EXCEPTION USING ERRCODE='P0001',MESSAGE='CF_HOLD_POLICY_REQUIRED'; END IF;
  IF TG_OP='DELETE' THEN
   IF purging IS NULL THEN RAISE EXCEPTION USING ERRCODE='P0001',MESSAGE='CF_HOLD_RETENTION_REQUIRED'; END IF;
  ELSIF purging IS NOT NULL THEN RAISE EXCEPTION USING ERRCODE='P0001',MESSAGE='CF_HOLD_RUN_PURGING';
  ELSIF TG_OP='UPDATE' THEN
   IF ROW(NEW.run_id,NEW.cause_scope,NEW.cause_id,NEW.cause_origin_ref) IS DISTINCT FROM ROW(OLD.run_id,OLD.cause_scope,OLD.cause_id,OLD.cause_origin_ref)
      OR (OLD.state='CLOSED' AND NEW.state<>'CLOSED')
      OR (OLD.add_command_id IS NOT NULL AND ROW(NEW.add_command_id,NEW.add_intent_digest,NEW.add_result_bytes,NEW.add_result_digest) IS DISTINCT FROM ROW(OLD.add_command_id,OLD.add_intent_digest,OLD.add_result_bytes,OLD.add_result_digest))
      OR (OLD.release_command_id IS NOT NULL AND ROW(NEW.release_command_id,NEW.release_intent_digest,NEW.release_result_bytes,NEW.release_result_digest) IS DISTINCT FROM ROW(OLD.release_command_id,OLD.release_intent_digest,OLD.release_result_bytes,OLD.release_result_digest)) THEN
    RAISE EXCEPTION USING ERRCODE='P0001',MESSAGE='CF_HOLD_ORIGINAL_RESULT_IMMUTABLE';
   END IF;
  END IF;
 END IF;
 IF TG_OP='DELETE' THEN RETURN OLD; ELSE RETURN NEW; END IF;
END; $$;

CREATE TRIGGER trg_cf_hold_protocol_cf_durable_run BEFORE INSERT OR UPDATE OR DELETE ON public.cf_durable_run
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_require_hold_protocol();
ALTER TABLE public.cf_durable_run ENABLE ALWAYS TRIGGER trg_cf_hold_protocol_cf_durable_run;

CREATE TRIGGER trg_cf_hold_protocol_cf_durable_run_recovery_process BEFORE INSERT OR UPDATE OR DELETE ON public.cf_durable_run_recovery_process
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_require_hold_protocol();
ALTER TABLE public.cf_durable_run_recovery_process ENABLE ALWAYS TRIGGER trg_cf_hold_protocol_cf_durable_run_recovery_process;

CREATE TRIGGER trg_cf_hold_protocol_cf_durable_wait BEFORE INSERT OR UPDATE OR DELETE ON public.cf_durable_wait
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_require_hold_protocol();
ALTER TABLE public.cf_durable_wait ENABLE ALWAYS TRIGGER trg_cf_hold_protocol_cf_durable_wait;

CREATE TRIGGER trg_cf_hold_protocol_cf_durable_effect BEFORE INSERT OR UPDATE OR DELETE ON public.cf_durable_effect
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_require_hold_protocol();
ALTER TABLE public.cf_durable_effect ENABLE ALWAYS TRIGGER trg_cf_hold_protocol_cf_durable_effect;

CREATE TRIGGER trg_cf_hold_protocol_cf_durable_journal BEFORE INSERT OR UPDATE OR DELETE ON public.cf_durable_journal
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_require_hold_protocol();
ALTER TABLE public.cf_durable_journal ENABLE ALWAYS TRIGGER trg_cf_hold_protocol_cf_durable_journal;

CREATE TRIGGER trg_cf_hold_protocol_cf_durable_outbox BEFORE INSERT OR UPDATE OR DELETE ON public.cf_durable_outbox
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_require_hold_protocol();
ALTER TABLE public.cf_durable_outbox ENABLE ALWAYS TRIGGER trg_cf_hold_protocol_cf_durable_outbox;

CREATE TRIGGER trg_cf_hold_protocol_cf_durable_effect_attempt BEFORE INSERT OR UPDATE OR DELETE ON public.cf_durable_effect_attempt
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_require_hold_protocol();
ALTER TABLE public.cf_durable_effect_attempt ENABLE ALWAYS TRIGGER trg_cf_hold_protocol_cf_durable_effect_attempt;

CREATE TRIGGER trg_cf_hold_protocol_cf_durable_emission BEFORE INSERT OR UPDATE OR DELETE ON public.cf_durable_emission
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_require_hold_protocol();
ALTER TABLE public.cf_durable_emission ENABLE ALWAYS TRIGGER trg_cf_hold_protocol_cf_durable_emission;

CREATE TRIGGER trg_cf_hold_protocol_cf_durable_run_hold BEFORE INSERT OR UPDATE OR DELETE ON public.cf_durable_run_hold
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_require_hold_protocol();
ALTER TABLE public.cf_durable_run_hold ENABLE ALWAYS TRIGGER trg_cf_hold_protocol_cf_durable_run_hold;

-- Final transaction shape: no half-written result/counter and no command reused across causes.
CREATE FUNCTION public.cf_durable_verify_hold_shape() RETURNS trigger
 LANGUAGE plpgsql SET search_path=pg_catalog AS $$
DECLARE owner_run uuid; head public.cf_durable_run%ROWTYPE; causes bigint; results bigint;
BEGIN
 IF TG_OP='DELETE' THEN owner_run:=OLD.run_id; ELSE owner_run:=NEW.run_id; END IF;
 SELECT * INTO head FROM public.cf_durable_run WHERE run_id=owner_run;
 IF NOT FOUND OR head.purging_started_at IS NOT NULL THEN RETURN NULL; END IF;
 IF head.hold_policy_ref IS NULL AND head.hold_cause_count=0 AND head.hold_revision=0 THEN RETURN NULL; END IF;
 SELECT count(*),COALESCE(sum((add_command_id IS NOT NULL)::integer+(release_command_id IS NOT NULL)::integer),0)
  INTO causes,results FROM public.cf_durable_run_hold WHERE run_id=owner_run;
 IF causes<>head.hold_cause_count OR results<>head.hold_revision OR (causes>0 AND head.hold_policy_ref IS NULL)
    OR EXISTS(SELECT 1 FROM public.cf_durable_run_hold a JOIN public.cf_durable_run_hold b
      ON a.run_id=b.run_id AND a.cause_scope=b.cause_scope AND a.cause_id=b.release_command_id WHERE a.run_id=owner_run) THEN
  RAISE EXCEPTION USING ERRCODE='P0001',MESSAGE='CF_HOLD_FINAL_SHAPE';
 END IF;
 RETURN NULL;
END; $$;
CREATE CONSTRAINT TRIGGER trg_cf_hold_shape_run AFTER INSERT OR UPDATE OR DELETE ON public.cf_durable_run
 DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION public.cf_durable_verify_hold_shape();
ALTER TABLE public.cf_durable_run ENABLE ALWAYS TRIGGER trg_cf_hold_shape_run;
CREATE CONSTRAINT TRIGGER trg_cf_hold_shape_cause AFTER INSERT OR UPDATE OR DELETE ON public.cf_durable_run_hold
 DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION public.cf_durable_verify_hold_shape();
ALTER TABLE public.cf_durable_run_hold ENABLE ALWAYS TRIGGER trg_cf_hold_shape_cause;

-- Serialize every insertion with the same Run row used by commitTurn's lease fence.
-- The guard locks only the owning Run row; terminal retention may still delete emissions.
CREATE FUNCTION public.cf_durable_emission_require_open() RETURNS trigger
 LANGUAGE plpgsql SET search_path=pg_catalog AS $$
DECLARE sealed bigint; final_seq bigint; purging timestamptz; run_status varchar(16);
BEGIN
 SELECT r.emission_sealed_seq,r.final_emission_seq,r.purging_started_at,r.status
  INTO sealed,final_seq,purging,run_status FROM public.cf_durable_run r WHERE r.run_id=NEW.run_id FOR UPDATE;
 IF NOT FOUND OR sealed IS NOT NULL OR final_seq IS NOT NULL OR purging IS NOT NULL
    OR run_status IN ('SUCCEEDED','FAILED','CANCELLED') THEN
  RAISE EXCEPTION USING ERRCODE='P0001',MESSAGE='CF_PUBLICATION_SEALED';
 END IF;
 RETURN NEW;
END; $$;
CREATE TRIGGER trg_cf_durable_emission_insert_guard BEFORE INSERT ON public.cf_durable_emission
 FOR EACH ROW EXECUTE FUNCTION public.cf_durable_emission_require_open();
ALTER TABLE public.cf_durable_emission ENABLE ALWAYS TRIGGER trg_cf_durable_emission_insert_guard;
