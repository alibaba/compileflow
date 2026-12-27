#!/usr/bin/env python3
"""Verify the CompileFlow Durable kernel delivery boundary and versioned schema."""

from __future__ import annotations

import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

if __package__:
    from .source_paths import inventory
    from .verify_durable_release_evidence import REQUIRED_TEST_CASES, SUITE_POLICIES
else:
    from source_paths import inventory
    from verify_durable_release_evidence import REQUIRED_TEST_CASES, SUITE_POLICIES


ROOT = Path(__file__).resolve().parent.parent
DURABLE = ROOT / "compileflow-durable"
MAVEN_NAMESPACE = {"m": "http://maven.apache.org/POM/4.0.0"}

DURABLE_MODULES = (
    "compileflow-durable-api",
    "compileflow-durable-spi",
    "compileflow-durable-testkit",
    "compileflow-durable-runtime",
    "storage/compileflow-durable-jdbc",
    "storage/compileflow-durable-postgresql",
    "storage/compileflow-durable-mysql",
    "spring-boot/compileflow-durable-spring-boot-autoconfigure",
    "spring-boot/compileflow-durable-spring-boot-autoconfigure-postgresql",
    "spring-boot/compileflow-durable-spring-boot-autoconfigure-mysql",
    "spring-boot/compileflow-durable-spring-boot-starter",
    "spring-boot/compileflow-durable-spring-boot-starter-postgresql",
    "spring-boot/compileflow-durable-spring-boot-starter-mysql",
)

KERNEL_TABLES = frozenset(
    {
        "cf_durable_process",
        "cf_durable_run",
        "cf_durable_run_recovery_process",
        "cf_durable_wait",
        "cf_durable_effect",
        "cf_durable_effect_attempt",
        "cf_durable_emission",
        "cf_durable_journal",
        "cf_durable_outbox",
    }
)

INTEGRATION_EVENTS = frozenset(
    {
        "WAIT_COMMITTED",
        "EFFECT_REVIEW_REQUIRED",
        "RUN_SUCCEEDED",
        "RUN_FAILED",
        "RUN_CANCELLED",
    }
)

STORE_CONTRACT_TESTS = (
    "boundedStopMakesRunningTurnEligibleForValidationDespiteContinuedRenewal",
    "boundedStopFencesRunningTurnButStillDrainsIssuedEffectsToOriginalDeadline",
    "boundedStopOfRunningTurnStillParksInvalidOriginalContinuation",
    "strictStopStillWaitsForTheAlreadyAdmittedRunningTurn",
    "boundedStopCanValidatePausedRunWithoutResumingBusiness",
    "boundedStopDrainsIssuedEffectsDespitePauseBeforeOrDuringStop",
    "boundedStopFreezesDeadlineAndSealsPendingWithoutReopeningOnLateEvidence",
    "boundedStopKeepsFirstFailureAndNewResultWakesBeforeOriginalDeadline",
    "trustedFailureStopUsesFirstStopAuthorityAndCannotChangeASealedRun",
    "corruptBoundedStopMustRemainParkedAfterDeadlineUntilExplicitResume",
    "emissionsShareAcceptanceFenceAndFinalCursorAcrossFreshStore",
    "stopWinsOverUnacceptedEmissionCandidate",
    "publicationPagesBoundAggregateBytesWithoutDroppingTheNextFact",

    "storedProcessIsImmutableAndIdempotent",
    "everyStartCreatesANewExactVersionRun",
    "waitCompletionResumeAndTerminalOutboxFormOneFencedChain",
    "timelinePaginationFreezesOneCommittedFactSnapshot",
    "pauseResumeAndCancellationRemainOrthogonalToRunLifecycle",
    "timerAndEffectBoundariesResumeFromCommittedFacts",
    "outboxRetryUsesStableEventIdentityAndTokenFencing",
    "committedRunIsClaimableWithoutAnyLocalRuntimeSnapshot",
    "passiveTimerRunStaysWaitingWhileAnotherRunEffectIsClaimable",
    "authorityAvailabilityProbeWorksWithAnEmptyOrPopulatedCatalog",
    "terminalRunRetentionWaitsForRequiredOutboxAndPurgesTheWholeRun",
    "terminalPurgeBoundsEveryPhysicalRowAndResumesAfterStoreRestart",
    "terminalPurgeAndOutboxRetryHaveOneAtomicWinner",
    "runReferencesProtectEveryProcessInTheRecoverySet",
    "purgingATerminalRunReleasesItsRecoveryProcessReferences",
    "aSharedRecoveryProcessRemainsUntilItsLastRunReferenceIsPurged",
    "startRejectsAMissingRecoveryProcessWithoutCreatingTheRun",
    "concurrentStartAndUnusedProcessGcHaveOneReferentiallySafeOutcome",
    "leasesCanBeRenewedAcrossLongApplicationWork",
    "waitCommittedOutboxCannotBeAbandoned",
    "waitAuthorityFulfillmentOrRevocationSettlesItsOutboxAndFencesLatePublishers",
    "pauseAndEffectClaimRaceHasOneSafeOutcomeWithoutDeadlock",
    "cancelAndDueTimerRaceCompletesWithoutDeadlock",
    "effectReviewAndOutboxResolutionUseOccurrenceRevisions",
    "cancelLeaseRenewalAndOutboxCompletionShareRunFirstLockOrder",
    "expiredClaimsRecoverAfterWorkerCrashAndFenceEveryLateOwner",
    "resolvedOccurrenceIsConsumedExactlyOnceByTheFencedTurn",
    "waitingTurnWithoutOutstandingAuthorityIsRejectedAtomically",
    "oneTurnIssuesAndConsumesMultipleExactOccurrences",
    "oneFrontierOwnsAtMostOneOutstandingOccurrenceAndAdvancesAfterExactConsumption",
    "activeWorkIsSummarizedPagedAndMayCoexistWithRunnableFrontier",
    "pauseAndCancelWaitForEveryPossibleEffectDispatch",
    "confirmedNonExecutionAfterCancellationSettlesEvenWhenDispatchBudgetIsExhausted",
    "confirmedNonExecutionBeforeCancellationLeavesAKnownSafeOperatorGate",
)

MYSQL_STORE_CONTRACT_TESTS = (
    "authorityTimesMatchTheDatabaseUtcClockDespiteNonUtcSessions",
    "schemaRejectsResolvedOccurrenceWithoutResolutionKind",
    "schemaRejectsTimerResolutionBeforeDueTime",
    "schemaRejectsPartialOrContradictoryTerminationIntent",
)

BPMN_CRASH_MATRIX_TESTS = (
    "effectResponseLossBecomesUnknownThenReconcilesToOneContinuation",
    "messageCatchSurvivesRuntimeLossAndResumesExactlyOnce",
    "timerCatchSurvivesRuntimeLossAndResolvesOnceWhenDue",
    "callActivityChildAndParentContinuationRecoverAsOneChain",
    "parallelBranchesResumeFromPartialProgressAndConvergeExactly",
    "parallelMultiInstanceRecoversPartialIterationsWithStableOrderedMerge",
)

AUTHORITATIVE_DOCUMENTS = (
    "compileflow-durable/README.md",
    "docs/en/architecture/durable-architecture.md",
    "docs/zh/architecture/durable-architecture.md",
    "docs/en/durable-process.md",
    "docs/zh/durable-process.md",
)


class DeliveryError(ValueError):
    """A Durable delivery invariant is unsatisfied."""


def require(condition: bool, message: str) -> None:
    if not condition:
        raise DeliveryError(message)


def read(path: str | Path) -> str:
    return (ROOT / path).read_text(encoding="utf-8")


def strip_sql_comments(source: str) -> str:
    return re.sub(r"--[^\n]*", "", source)


def extract_sql_tables(source: str) -> frozenset[str]:
    return frozenset(
        re.findall(
            r"\bCREATE\s+TABLE\s+(?:public\.)?([a-z][a-z0-9_]*)",
            strip_sql_comments(source),
            flags=re.IGNORECASE,
        )
    )


def extract_outbox_event_types(source: str) -> frozenset[str]:
    sql = strip_sql_comments(source)
    match = re.search(
        r"ck_cf_durable_outbox_type\s+CHECK\s*\(\s*event_type\s+IN\s*\((.*?)\)\s*\)",
        sql,
        flags=re.IGNORECASE | re.DOTALL,
    )
    require(match is not None, "Durable schema misses the closed Outbox event check")
    return frozenset(re.findall(r"'([A-Z][A-Z0-9_]*)'", match.group(1)))


def check_maven_surface() -> None:
    durable_pom = ET.parse(DURABLE / "pom.xml").getroot()
    modules = tuple(
        node.text.strip()
        for node in durable_pom.findall("m:modules/m:module", MAVEN_NAMESPACE)
        if node.text
    )
    require(sorted(modules) == sorted(DURABLE_MODULES), f"Durable module surface drifted: {modules}")

    root_pom = ET.parse(ROOT / "pom.xml").getroot()
    root_modules = {
        node.text.strip()
        for node in root_pom.findall("m:modules/m:module", MAVEN_NAMESPACE)
        if node.text
    }
    require("compileflow-durable" in root_modules, "Root reactor misses compileflow-durable")

    sources = tuple(ROOT / name for name in inventory(ROOT) if (ROOT / name).is_relative_to(DURABLE))
    for pom in sources:
        if pom.name != "pom.xml" or pom.parent.name == "compileflow-durable-spring-boot-autoconfigure":
            continue
        source = pom.read_text(encoding="utf-8")
        require(
            "<artifactId>compileflow-deploy" not in source,
            f"Durable must not depend on Deploy routing: {pom.relative_to(ROOT)}",
        )

    composition_pom = read(
        "compileflow-durable/spring-boot/compileflow-durable-spring-boot-autoconfigure/pom.xml"
    )
    require(
        re.search(
            r"<artifactId>compileflow-deploy-api</artifactId>\s*<optional>true</optional>",
            composition_pom,
        )
        is not None,
        "Only the Spring composition root may carry Deploy API, and it must be optional",
    )
    for source in sources:
        if source.suffix != ".java" or "/src/main/" not in f"/{source.relative_to(ROOT).as_posix()}":
            continue
        if "compileflow-durable-spring-boot-autoconfigure" in source.parts:
            continue
        require(
            "com.alibaba.compileflow.deploy" not in source.read_text(encoding="utf-8"),
            f"Durable Kernel source must not import Deploy: {source.relative_to(ROOT)}",
        )


def check_database_baseline() -> None:
    providers = {
        "PostgreSQL": (
            DURABLE / "storage/compileflow-durable-postgresql/src/main/resources/db/compileflow-durable/postgres/migration",
            "public.",
            ("process_id            uuid primary key", "lease_token               uuid", "default clock_timestamp()"),
            KERNEL_TABLES | {"cf_durable_run_hold"},
        ),
        "MySQL": (
            DURABLE / "storage/compileflow-durable-mysql/src/main/resources/db/compileflow-durable/mysql/migration",
            "",
            ("process_id            char(36) primary key", "lease_token               char(36)",
             "default current_timestamp(3)"),
            KERNEL_TABLES,
        ),
    }
    for provider, (migration_dir, schema_prefix, provider_markers, expected_tables) in providers.items():
        migrations = tuple(sorted(path.name for path in migration_dir.glob("*.sql")))
        require(migrations == ("V1__durable_kernel.sql",),
                f"{provider} Durable migration baseline drifted: {migrations}")
        schema = read(migration_dir.relative_to(ROOT) / "V1__durable_kernel.sql")
        require(extract_sql_tables(schema) == expected_tables,
                f"{provider} schema must contain exactly its authority tables: {sorted(extract_sql_tables(schema))}")
        sql = strip_sql_comments(schema).lower()
        require("continuation_invalid" in sql,
                f"{provider} continuation parking must reuse the existing Run metadata")
        for marker in ("input_digest", "started_at", "not_executed_at", "result_receipt",
                       "conflicting_result", "trg_cf_durable_effect_attempt_guard"):
            require(marker in sql, f"{provider} attempt evidence misses {marker!r}")
        for marker in ("emission_required", "last_emission_seq", "final_emission_seq", "emission_ack_seq",
                       "ck_cf_durable_emission_digest", "trg_cf_durable_emission_immutable"):
            require(marker in sql, f"{provider} accepted emissions miss {marker!r}")
        for marker in ("stop_mode", "stop_authorization", "termination_id", "termination_deadline",
                       "unresolved_at_seal", "trg_cf_durable_stop_guard"):
            require(marker in sql, f"{provider} stop/seal contract misses {marker!r}")
        if provider == "PostgreSQL":
            for marker in ("execution_requirement_ref", "ck_cf_execution_requirement",
                           "cf_durable_execution_contract_version", "trg_cf_execution_protocol_"):
                require(marker in sql, f"PostgreSQL execution requirements miss {marker!r}")
            for marker in ("hold_policy_ref", "hold_revision", "cf_durable_hold_contract_version",
                           "cf_hold_retention_required", "trg_cf_hold_protocol_", "trg_cf_hold_shape_"):
                require(marker in sql, f"PostgreSQL admission holds miss {marker!r}")
            for marker in ("emission_sealed_seq", "emission_sealed_at",
                           "ck_cf_durable_run_emission_seal_shape",
                           "ck_cf_durable_run_emission_seal_boundary",
                           "ck_cf_durable_run_emission_final_seal",
                           "old.emission_sealed_seq is not null",
                           "cf_durable_stop_guard", "cf_durable_emission_require_open",
                           "for update", "cf_publication_sealed",
                           "trg_cf_durable_emission_insert_guard",
                           "enable always trigger trg_cf_durable_emission_insert_guard"):
                require(marker in sql, f"PostgreSQL publication seal misses {marker!r}")
        for marker in (
            "process_code", "definition_digest", "occurrence_sequence", "frontier_id",
            "ck_cf_durable_wait_frontier", "ck_cf_durable_effect_frontier", "consumed_at",
            f"references {schema_prefix}cf_durable_process(process_id)", *provider_markers,
        ):
            require(marker in sql, f"{provider} Durable schema misses {marker!r}")
        process_table = sql.split(f"create table {schema_prefix}cf_durable_process", 1)[1].split("create ", 1)[0]
        for attribution in ("namespace", "process_version"):
            require(attribution not in process_table,
                    f"Stored Process semantics must not contain admission attribution {attribution!r}")
        run_table = sql.split(f"create table {schema_prefix}cf_durable_run", 1)[1].split("create ", 1)[0]
        for attribution in ("namespace", "process_version"):
            require(attribution in run_table, f"Run must retain optional admission attribution {attribution!r}")
        require(extract_outbox_event_types(schema) == INTEGRATION_EVENTS,
                f"{provider} Outbox must expose exactly the closed five Integration Events")
        outbox = sql.split(f"create table {schema_prefix}cf_durable_outbox", 1)[1].split(";", 1)[0]
        require("journal" not in outbox, f"{provider} Outbox must not be coupled 1:1 to Journal")


def check_admission_boundary() -> None:
    engine = read(
        "compileflow-durable/compileflow-durable-api/src/main/java/"
        "com/alibaba/compileflow/durable/api/DurableProcessEngine.java"
    )
    reference_start = re.search(
        r"\bstart\s*\(\s*ProcessRunId\s+\w+\s*,\s*ProcessRef\s+\w+\s*,"
        r"\s*Map<String,\s*\?>\s+\w+\s*\)",
        engine,
    )
    routed_alias_start = re.search(
        r"\bstart\s*\(\s*ProcessRunId\s+\w+\s*,\s*ProcessRef\.Alias\s+\w+\s*,"
        r"\s*Map<String,\s*\?>\s+\w+\s*,"
        r"\s*AliasRoutingOptions\s+\w+\s*\)",
        engine,
    )
    direct_definition_start = re.search(
        r"\bstart\s*\(\s*ProcessRunId\s+\w+\s*,\s*ProcessDefinition\s+\w+\s*,"
        r"\s*Map<String,\s*\?>\s+\w+\s*\)",
        engine,
    )
    require(
        direct_definition_start is not None
        and reference_start is not None
        and routed_alias_start is not None,
        "Durable Start must require RunId and expose Definition and ProcessRef with Alias-only routing Options",
    )
    require(
        re.search(r"\bstart\s*\(\s*ProcessRef\s+", engine) is None,
        "Durable Start must not omit its caller-allocated RunId",
    )
    require(
        "ProcessModelType" not in engine,
        "Durable Start must derive model type from its typed Definition, not a parallel argument",
    )
    for method in (
        r"\bcompleteWait\s*\(\s*WaitToken\s+\w+\s*,\s*Map<String,\s*\?>\s+\w+\s*\)",
        r"\bcancel\s*\(\s*ProcessRunId\s+\w+\s*\)",
        r"\bgetRun\s*\(\s*ProcessRunId\s+\w+\s*\)",
        r"\blistRuns\s*\(\s*ProcessRunQuery\s+\w+\s*\)",
        r"\bgetRunResult\s*\(\s*ProcessRunId\s+\w+\s*\)",
    ):
        require(re.search(method, engine) is not None, "DurableProcessEngine drifted from direct semantic arguments")
    for command in ("StartProcessRunCommand", "CompleteWaitCommand", "CancelProcessRunCommand"):
        require(command not in engine, f"High-frequency Durable Application API must not expose {command}")

    factory = read(
        "compileflow-durable/compileflow-durable-runtime/src/main/java/"
        "com/alibaba/compileflow/durable/runtime/DurableProcessEngineFactory.java"
    )
    for compiler in ("DurableJavaProgramCompiler", "DurableInterpretedProgramCompiler"):
        require(
            compiler in factory,
            f"Durable runtime must retain the {compiler} realization",
        )

    runtime_sources = "\n".join(
        path.read_text(encoding="utf-8")
        for path in (
            DURABLE / "compileflow-durable-runtime/src/main/java"
        ).rglob("*.java")
    )
    require(
        re.search(r"\bprocessVersion\s*(?:==|!=)\s*null\b", runtime_sources) is None,
        "Durable Runtime behavior must not branch on optional Version attribution",
    )


def check_admission_behavior_contract() -> None:
    run_id = read(
        "compileflow-durable/compileflow-durable-api/src/main/java/"
        "com/alibaba/compileflow/durable/api/run/ProcessRunId.java"
    )
    engine = read(
        "compileflow-durable/compileflow-durable-api/src/main/java/"
        "com/alibaba/compileflow/durable/api/DurableProcessEngine.java"
    )
    durable_guide = read("docs/en/durable-process.md")
    # Ignore Javadoc line leaders so wrapping cannot weaken these identity boundaries.
    run_id = " ".join(re.sub(r"(?m)^\s*\*\s?", "", run_id).split())
    engine = " ".join(re.sub(r"(?m)^\s*\*\s?", "", engine).split())
    durable_guide = " ".join(durable_guide.split())
    require(
        "must never be assigned to a different occurrence" in run_id
        and "including after retention" in run_id
        and "must never be reused for another Run" in engine
        and "including after retention" in engine,
        "Public Durable API must forbid a different occurrence from reusing ProcessRunId, including after retention",
    )
    require(
        "Retrying admission of that same occurrence" in run_id
        and "Ordinary Start retries" in engine
        and "original creation evidence remains available" in engine,
        "Public Durable API must distinguish retained same-occurrence retry from Run ID reuse",
    )
    require(
        "A Run ID always belongs to one execution, including after that execution is deleted."
        in " ".join(durable_guide.split()),
        "Durable guide must document permanent ProcessRunId occurrence identity",
    )

    engine_test = read(
        "compileflow-durable/compileflow-durable-runtime/src/test/java/"
        "com/alibaba/compileflow/durable/runtime/DefaultDurableProcessEngineTest.java"
    )
    for test in (
        "exactVersionStartBypassesAliasAdmission",
        "aliasStartResolvesOnceAndPersistsOnlyTheSelectedVersion",
        "laterAliasChangeCannotChangeAnExistingRunVersion",
        "bpmnModelTypeIsPreservedByTheSharedBackend",
    ):
        require(f"void {test}()" in engine_test, f"Durable admission behavior misses {test}")

    manager_test = read(
        "compileflow-durable/compileflow-durable-runtime/src/test/java/"
        "com/alibaba/compileflow/durable/runtime/process/DurableProcessRuntimeManagerTest.java"
    )
    require(
        "void recoveryUsesStoredSemanticsWithoutConsultingTheAdmissionSource()" in manager_test,
        "Durable recovery must prove independence from the admission source",
    )

    adapter_test = read(
        "compileflow-durable/spring-boot/compileflow-durable-spring-boot-autoconfigure/src/test/java/"
        "com/alibaba/compileflow/durable/spring/boot/autoconfigure/DeployDurableAdaptersTest.java"
    )
    for test in (
        "aliasStateIsMappedOnlyForNewRunAdmission",
        "exactTbbpmArtifactIsVerifiedBeforeCrossingTheBoundary",
        "modelTypeIsPreservedAndDigestMismatchFailsClosed",
        "mismatchedSourceIdentitiesFailClosed",
    ):
        require(f"void {test}()" in adapter_test, f"Deploy/Durable composition behavior misses {test}")


def check_wait_token_contract() -> None:
    token = read(
        "compileflow-durable/compileflow-durable-api/src/main/java/"
        "com/alibaba/compileflow/durable/api/wait/WaitToken.java"
    )
    require("WaitToken[<redacted>]" in token, "WaitToken string representation must redact the bearer capability")
    require(
        "ProcessTrigger" not in token and "ProcessRunId" not in token,
        "WaitToken must be a scalar capability without caller-supplied ownership or recovery coordinates",
    )

    store = read(
        "compileflow-durable/compileflow-durable-spi/src/main/java/"
        "com/alibaba/compileflow/durable/spi/store/DurableStore.java"
    )
    for marker in (
        "Optional<WaitTarget> findWaitTarget(String tokenDigest)",
        "record WaitTarget(ProcessRunId runId, RunProcess rootProcess, UUID processId, "
        "String elementId, String tokenDigest)",
    ):
        require(marker in store, f"WaitToken owner discovery contract misses {marker!r}")

    engine = read(
        "compileflow-durable/compileflow-durable-runtime/src/main/java/"
        "com/alibaba/compileflow/durable/runtime/DefaultDurableProcessEngine.java"
    )
    require(
        "store.findWaitTarget(tokenDigest)" in engine,
        "Wait completion must discover Store-owned authority from the scalar capability",
    )

    api_test = read(
        "compileflow-durable/compileflow-durable-api/src/test/java/"
        "com/alibaba/compileflow/durable/api/DurableApiContractTest.java"
    )
    require(
        "waitTokenStringRepresentationNeverExposesTheBearerCapability" in api_test,
        "WaitToken redaction must remain release-tested",
    )

    sink = read(
        "compileflow-durable/compileflow-durable-spi/src/main/java/"
        "com/alibaba/compileflow/durable/spi/outbox/DurableOutboxSink.java"
    )
    for marker in ("must never log it", "metric label", "third-party metadata"):
        require(marker in sink, f"WaitToken sink contract misses {marker!r}")


def check_atomic_store_protocol() -> None:
    store = read(
        "compileflow-durable/compileflow-durable-spi/src/main/java/"
        "com/alibaba/compileflow/durable/spi/store/DurableStore.java"
    )
    require(
        "public interface DurableStore" in store,
        "DurableStore must remain the first-party atomic Provider transaction protocol",
    )
    protocol = store + "\n".join(
        read(
            "compileflow-durable/compileflow-durable-spi/src/main/java/"
            f"com/alibaba/compileflow/durable/spi/store/{name}.java"
        )
        for name in (
            "DurableCatalogStore",
            "DurableOperatorStore",
            "DurableTurnStore",
            "DurableEffectStore",
            "DurableOutboxDeliveryStore",
            "DurableLeaseStore",
            "DurableMaintenanceStore",
        )
    )
    for method in (
        "registerProcess(",
        "checkAvailability(",
        "start(",
        "completeWait(",
        "claimRun(",
        "renewRunLeases(",
        "commitTurn(",
        "listActiveWork(",
        "record TurnCommit(",
        "List<OccurrenceKey> consumedOccurrences",
        "List<OccurrenceCommit> issuedOccurrences",
        "releaseRunAfterCapabilityLoss(",
        "claimEffect(",
        "confirmEffectNotExecuted(",
        "renewEffectLeases(",
        "claimOutbox(",
        "renewOutboxLeases(",
        "purgeTerminalRunRows(",
        "purgeConsumedOccurrences(",
        "purgeUnusedProcesses(",
    ):
        require(method in protocol, f"Atomic DurableStore protocol misses {method!r}")

    repository_types = tuple(
        ROOT / name
        for name in inventory(ROOT)
        if name.endswith("Repository.java") and "/src/main/" in f"/{name}"
        and (ROOT / name).is_relative_to(DURABLE)
    )
    require(not repository_types, "Durable persistence must not fragment into Repository ports")


def check_random_lease_fencing() -> None:
    store = read(
        "compileflow-durable/compileflow-durable-spi/src/main/java/"
        "com/alibaba/compileflow/durable/spi/store/DurableStore.java"
    )
    for lease in (
        "record EffectLease(ProcessRunId runId, UUID effectId, UUID token)",
        "record OutboxLease(ProcessRunId runId, UUID eventId, UUID token)",
    ):
        require(lease in store, f"Run-owned lease must carry RunId: {lease}")

    implementations = {
        "PostgreSQL": read(
            "compileflow-durable/storage/compileflow-durable-postgresql/src/main/java/"
            "com/alibaba/compileflow/durable/postgres/PostgresDurableStore.java"
        ),
        "MySQL": read(
            "compileflow-durable/storage/compileflow-durable-mysql/src/main/java/"
            "com/alibaba/compileflow/durable/mysql/MySqlDurableStore.java"
        ),
    }
    for provider, implementation in implementations.items():
        require(implementation.count("UUID.randomUUID()") >= 3,
                f"{provider} Run, Effect and Outbox claims need random lease tokens")
        for predicate in (
            "status = 'RUNNING' AND lease_token = ?", "e.lease_token = ?",
            "status = 'DELIVERING'", "lease_token = ?",
        ):
            require(predicate in implementation,
                    f"{provider} token-fenced completion path misses {predicate!r}")
        require("numericFence" not in implementation and "fencingToken" not in implementation,
                f"Numeric fencing must not enter the {provider} implementation")
        for marker in ("lockEffectLeaseRunFirst(connection,", "lockOutboxLeaseRunFirst(connection,"):
            require(marker in implementation, f"{provider} Run-first occurrence protocol misses {marker!r}")
    require("FOR UPDATE OF r SKIP LOCKED LIMIT 1" in implementations["PostgreSQL"],
            "PostgreSQL run acquisition must preserve its run-first SKIP LOCKED protocol")


def check_store_contract() -> None:
    contract = read(
        "compileflow-durable/compileflow-durable-testkit/src/main/java/"
        "com/alibaba/compileflow/durable/testkit/DurableStoreContract.java"
    )
    require(
        "abstract class DurableStoreContract" in contract,
        "Durable Store contract must be an inheritable executable test class",
    )
    require(
        "extends DurableStopPolicyStoreContract" in contract,
        "Durable Store contract must inherit its bounded-stop policy contracts",
    )
    stop_contract = read(
        "compileflow-durable/compileflow-durable-testkit/src/main/java/"
        "com/alibaba/compileflow/durable/testkit/DurableStopPolicyStoreContract.java"
    )
    require("extends DurableEmissionStoreContract" in stop_contract,
            "Durable stop policy contract must inherit its accepted emission contracts")
    contract += stop_contract
    emission_contract = read(
        "compileflow-durable/compileflow-durable-testkit/src/main/java/"
        "com/alibaba/compileflow/durable/testkit/DurableEmissionStoreContract.java"
    )
    require("extends DurableWaitStoreContract" in emission_contract,
            "Durable emission contract must inherit its Wait and frontier contracts")
    contract += emission_contract
    wait_contract = read(
        "compileflow-durable/compileflow-durable-testkit/src/main/java/"
        "com/alibaba/compileflow/durable/testkit/DurableWaitStoreContract.java"
    )
    require(
        "extends DurableAuthorityStoreContract" in wait_contract,
        "Durable Wait contract must inherit its lease and delivery authority contracts",
    )
    authority = read(
        "compileflow-durable/compileflow-durable-testkit/src/main/java/"
        "com/alibaba/compileflow/durable/testkit/DurableAuthorityStoreContract.java"
    )
    require(
        "extends DurableTerminationStoreContract" in authority,
        "Durable authority contract must inherit its termination and decision contracts",
    )
    contract += wait_contract + authority
    contract += read(
        "compileflow-durable/compileflow-durable-testkit/src/main/java/"
        "com/alibaba/compileflow/durable/testkit/DurableTerminationStoreContract.java"
    )
    for test in STORE_CONTRACT_TESTS:
        require(f"void {test}()" in contract, f"Durable Store contract misses {test}")

    jdbc_contract = read(
        "compileflow-durable/compileflow-durable-testkit/src/main/java/"
        "com/alibaba/compileflow/durable/testkit/DurableJdbcWaitContract.java"
    )
    require("extends DurableStoreContract" in jdbc_contract,
            "JDBC deadline interleavings must retain the complete Store contract")
    postgres_directory = (
        "compileflow-durable/storage/compileflow-durable-postgresql/src/test/java/"
        "com/alibaba/compileflow/durable/postgres/"
    )
    postgres_contract = read(postgres_directory + "PostgresDurableStoreContract.java")
    require(
        re.search(r"abstract\s+class\s+PostgresDurableStoreContract\s+extends\s+DurableJdbcWaitContract\b",
                  postgres_contract) is not None,
        "PostgreSQL Store contract inheritance must retain the complete JDBC and kernel contracts",
    )
    require(
        re.search(r"@Test\s+void\s+schemaRejectsPartialOrContradictoryTerminationIntent\s*\(\s*\)",
                  postgres_contract) is not None,
        "PostgreSQL providers must both check termination constraints",
    )
    for implementation in ("PostgresDurableStoreContractTest", "LocalPostgresDurableStoreContractTest"):
        source = read(postgres_directory + implementation + ".java")
        require(
            re.search(rf"class\s+{implementation}\s+extends\s+PostgresDurableStoreContract\b", source) is not None,
            f"PostgreSQL Store contract inheritance is disconnected for {implementation}",
        )

    mysql_directory = (
        "compileflow-durable/storage/compileflow-durable-mysql/src/test/java/"
        "com/alibaba/compileflow/durable/mysql/"
    )
    mysql_contract = read(mysql_directory + "MySqlDurableStoreContract.java")
    require(
        re.search(r"abstract\s+class\s+MySqlDurableStoreContract\s+extends\s+DurableJdbcWaitContract\b",
                  mysql_contract) is not None,
        "MySQL Store contract inheritance must retain the complete JDBC and kernel contracts",
    )
    for test in MYSQL_STORE_CONTRACT_TESTS:
        require(re.search(rf"@Test\s+void\s+{re.escape(test)}\s*\(\s*\)", mysql_contract) is not None,
                f"MySQL Store contract misses executable {test}")
    for implementation in ("MySqlDurableStoreContractTest", "LocalMySqlDurableStoreContractTest"):
        source = read(mysql_directory + implementation + ".java")
        require(
            re.search(rf"class\s+{implementation}\s+extends\s+MySqlDurableStoreContract\b", source) is not None,
            f"MySQL Store contract inheritance is disconnected for {implementation}",
        )
        require("db/compileflow-durable/mysql/migration" in source,
                f"{implementation} must execute the Provider-owned migration")

    wait_backend = read(
        "compileflow-durable/compileflow-durable-testkit/src/test/java/"
        "com/alibaba/compileflow/durable/testkit/DurableWaitBackendContract.java"
    )
    require("void committedWaitOutcomeReachesActionAfterBackendSwitch(" in wait_backend,
            "Wait backend contract must retain committed outcome projection through an Action")
    for module, package, wrapper in (
        ("postgresql", "postgres", "LocalPostgresDurableWaitBackendTest"),
        ("mysql", "mysql", "MySqlDurableWaitBackendTest"),
        ("mysql", "mysql", "LocalMySqlDurableWaitBackendTest"),
    ):
        source = read(
            f"compileflow-durable/storage/compileflow-durable-{module}/src/test/java/"
            f"com/alibaba/compileflow/durable/{package}/{wrapper}.java"
        )
        require("extends DurableWaitBackendContract" in source,
                f"{wrapper} must inherit the complete Wait backend outcome contract")

    schema_test = read(
        "compileflow-durable/storage/compileflow-durable-postgresql/src/test/java/"
        "com/alibaba/compileflow/durable/postgres/DurableKernelSchemaContractTest.java"
    )
    require(
        "schemaContainsExactlyTheDeclaredKernelTables" in schema_test,
        "PostgreSQL implementation must lock its declared V1 table layout",
    )

    crash_matrix = read(
        "compileflow-durable/storage/compileflow-durable-postgresql/src/test/java/"
        "com/alibaba/compileflow/durable/postgres/LocalPostgresDurableBpmnCrashMatrixTest.java"
    )
    require(
        '@EnabledIfEnvironmentVariable(named = "COMPILEFLOW_DURABLE_POSTGRES_URL"' in crash_matrix,
        "BPMN crash matrix must run only against an explicitly supplied real PostgreSQL authority",
    )
    for test in BPMN_CRASH_MATRIX_TESTS:
        require(f"void {test}()" in crash_matrix, f"BPMN PostgreSQL crash matrix misses {test}")

    postgres_pom = read("compileflow-durable/storage/compileflow-durable-postgresql/pom.xml")
    require(
        re.search(
            r"<artifactId>compileflow-bpmn</artifactId>\s*<scope>test</scope>",
            postgres_pom,
        )
        is not None,
        "PostgreSQL recovery proof must compile the real BPMN frontend as a test-only dependency",
    )

    workflow = read(".github/workflows/durable-ci.yml")
    for suite, name, reports, minimum in (
        ("postgres-contract", "Reject missing or skipped PostgreSQL evidence", 16, 401),
        ("mysql-contract", "Reject missing or skipped MySQL evidence", 5, 296),
    ):
        step = re.search(
            rf"- name: {re.escape(name)}(?P<body>.*?)\n\s*- name:",
            workflow, flags=re.DOTALL,
        )
        require(step is not None, f"{suite} evidence gate is missing")
        body = step.group("body")
        require(
            "python3 scripts/verify_durable_release_evidence.py suite" in body
            and f"--suite {suite}" in body,
            f"{suite} evidence gate must use the fixed release policy",
        )
        expected_reports, minimum_tests, minimum_passed, reject_skips = SUITE_POLICIES[suite]
        require(
            expected_reports == reports and minimum_tests >= minimum
            and minimum_passed >= minimum and reject_skips,
            f"{suite} release policy is weaker than the database contract",
        )
    for suite, classname, methods in (
        ("durable-kernel", "com.alibaba.compileflow.durable.postgres.PostgresDurableStoreContractTest",
         (*STORE_CONTRACT_TESTS, "schemaRejectsPartialOrContradictoryTerminationIntent")),
        ("postgres-contract", "com.alibaba.compileflow.durable.postgres.LocalPostgresDurableStoreContractTest",
         (*STORE_CONTRACT_TESTS, "schemaRejectsPartialOrContradictoryTerminationIntent")),
        ("mysql-contract", "com.alibaba.compileflow.durable.mysql.MySqlDurableStoreContractTest",
         STORE_CONTRACT_TESTS + MYSQL_STORE_CONTRACT_TESTS),
        ("postgres-contract", "com.alibaba.compileflow.durable.postgres.LocalPostgresDurableBpmnCrashMatrixTest",
         BPMN_CRASH_MATRIX_TESTS),
    ):
        require(
            {f"{classname}#{method}" for method in methods} <= REQUIRED_TEST_CASES[suite],
            f"{suite} release policy misses required store or crash cases",
        )
    for marker in ("mysql-contract:", "mysql:8.4.13@sha256:", "--expected-mysql 8.4.13"):
        require(marker in workflow, f"MySQL 8.4 evidence gate misses {marker!r}")


def check_action_semantics() -> None:
    execution = read(
        "compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/model/action/"
        "ActionExecution.java"
    )
    require(
        'REPLAYABLE("replayable")' in execution and 'EFFECT("effect")' in execution,
        "Action execution must be the closed replayable/effect semantic",
    )
    xsd = read("compileflow-tbbpm/src/main/resources/TBBPM.xsd")
    require(
        '<xs:attribute name="execution" type="ActionExecution"/>' in xsd,
        "TBBPM Action misses execution semantics",
    )
    require('<xs:element name="effectTask"' not in xsd, "Effect must not become a dedicated node")

    context = read(
        "compileflow-durable/compileflow-durable-runtime/src/main/java/"
        "com/alibaba/compileflow/durable/runtime/program/DurableExecutionContext.java"
    )
    require(
        context.count("serializer.detachActionInput(elementId, input)") == 2,
        "Replayable and Effect Action inputs must cross the exact typed detach boundary",
    )
    # Wait callback isolation is enforced by the typed mutation cases in
    # KERNEL_REQUIRED_TEST_CASES, rather than by matching an implementation helper.

    effect_metadata = read(
        "compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/model/action/"
        "EffectMetadata.java"
    )
    require(
        'ID = "effectId"' in effect_metadata
        and "ATTEMPT" not in effect_metadata,
        "Effect ID must be the only authoring-level Kernel metadata binding",
    )

    durable_action_invoker = read(
        "compileflow-durable/compileflow-durable-runtime/src/main/java/"
        "com/alibaba/compileflow/durable/runtime/action/DurableActionInvoker.java"
    )
    durable_eligibility = read(
        "compileflow-durable/compileflow-durable-runtime/src/main/java/"
        "com/alibaba/compileflow/durable/runtime/machine/"
        "DurableProcessEligibilityChecker.java"
    )
    durable_serializer = read(
        "compileflow-durable/compileflow-durable-runtime/src/main/java/"
        "com/alibaba/compileflow/durable/runtime/codec/DurableValueSerializer.java"
    )
    action_plan = read(
        "compileflow-core/src/main/java/com/alibaba/compileflow/engine/core/semantic/plan/ActionPlan.java"
    )
    require(
        "record EffectId() implements InputSource" in action_plan,
        "Semantic Action inputs must represent Effect ID as a typed source",
    )
    require(
        "ActionPlan.InputSource.EffectId" in durable_action_invoker
        and "ActionPlan.InputSource.EffectId" in durable_serializer
        and "EffectMetadata" not in durable_action_invoker
        and "EffectMetadata" not in durable_eligibility
        and "EffectMetadata" not in durable_serializer,
        "Effect metadata sentinel must not survive the semantic frontend",
    )

    target_checker = DURABLE / (
        "compileflow-durable-runtime/src/main/java/com/alibaba/compileflow/durable/runtime/machine/"
        "DurableProcessEligibilityChecker.java"
    )
    require(target_checker.is_file(), "Source-neutral Durable target checker is missing")

def check_schema_startup_validation() -> None:
    initializers = {
        "PostgreSQL": read(
            "compileflow-durable/spring-boot/compileflow-durable-spring-boot-autoconfigure-postgresql/src/main/java/"
            "com/alibaba/compileflow/durable/spring/boot/autoconfigure/postgres/"
            "DurablePostgresSchemaInitializer.java"
        ),
        "MySQL": read(
            "compileflow-durable/spring-boot/compileflow-durable-spring-boot-autoconfigure-mysql/src/main/java/"
            "com/alibaba/compileflow/durable/spring/boot/autoconfigure/mysql/"
            "DurableMySqlSchemaInitializer.java"
        ),
    }
    for provider, initializer in initializers.items():
        for marker in (
            '.table("cf_durable_schema_history")', '.baselineVersion("0")',
            "flyway.validate();", "flyway.info().pending()",
        ):
            require(marker in initializer,
                    f"Fail-closed {provider} Durable schema initialization misses {marker!r}")
    for marker in ('.defaultSchema("public")', '.schemas("public")'):
        require(marker not in initializers["PostgreSQL"],
                f"PostgreSQL Durable schema initialization hard-codes the public schema via {marker!r}")


def check_optional_observability() -> None:
    runtime_pom = read("compileflow-durable/compileflow-durable-runtime/pom.xml")
    require("micrometer" not in runtime_pom, "Durable Runtime must not depend on Micrometer")
    require("spring-boot-health" not in runtime_pom, "Durable Runtime must not depend on Spring Health")

    metrics = read(
        "compileflow-durable/compileflow-durable-runtime/src/main/java/"
        "com/alibaba/compileflow/durable/runtime/observability/DurableRuntimeMetrics.java"
    )
    require("enum Operation" in metrics and "enum Outcome" in metrics, "Durable metrics must use bounded enums")
    require("Map<" not in metrics, "Durable metrics must not create dynamic high-cardinality dimensions")

    autoconfigure = read(
        "compileflow-durable/spring-boot/compileflow-durable-spring-boot-autoconfigure/src/main/java/"
        "com/alibaba/compileflow/durable/spring/boot/autoconfigure/CompileFlowDurableAutoConfiguration.java"
    ) + read(
        "compileflow-durable/spring-boot/compileflow-durable-spring-boot-autoconfigure/src/main/java/"
        "com/alibaba/compileflow/durable/spring/boot/autoconfigure/CompileFlowDurableObservabilityAutoConfiguration.java"
    )
    for marker in (
        "@ConditionalOnBean(DurableStore.class)",
        "@ConditionalOnClass(MeterRegistry.class)",
        "compileFlowDurableMetricsBinder",
        'name = "org.springframework.boot.health.contributor.HealthIndicator"',
        "compileFlowDurableHealthIndicator",
    ):
        require(marker in autoconfigure, f"Optional Durable observability misses {marker!r}")
    for provider_leak in ("PostgresDurableStore", "DataSource", "Flyway"):
        require(
            provider_leak not in autoconfigure,
            f"Provider-neutral Durable Runtime composition leaks {provider_leak}",
        )

    provider_compositions = {
        "PostgreSQL": (
            read("compileflow-durable/spring-boot/compileflow-durable-spring-boot-autoconfigure-postgresql/src/main/java/"
                 "com/alibaba/compileflow/durable/spring/boot/autoconfigure/postgres/"
                 "CompileFlowDurablePostgresAutoConfiguration.java"),
            ("PostgresDurableStore", "DurablePostgresSchemaInitializer"),
        ),
        "MySQL": (
            read("compileflow-durable/spring-boot/compileflow-durable-spring-boot-autoconfigure-mysql/src/main/java/"
                 "com/alibaba/compileflow/durable/spring/boot/autoconfigure/mysql/"
                 "CompileFlowDurableMySqlAutoConfiguration.java"),
            ("MySqlDurableStore", "DurableMySqlSchemaInitializer"),
        ),
    }
    for provider, (configuration, markers) in provider_compositions.items():
        for marker in (*markers, "compileFlowDurableDataSource", "@ConditionalOnMissingBean(DurableStore.class)"):
            require(marker in configuration, f"{provider} Durable composition misses {marker!r}")

    neutral_starter = read(
        "compileflow-durable/spring-boot/compileflow-durable-spring-boot-starter/pom.xml"
    )
    for provider_dependency in ("compileflow-durable-postgresql", "compileflow-durable-mysql", "flyway-core",
                                "postgresql", "mysql-connector-j"):
        require(
            provider_dependency not in neutral_starter,
            f"Provider-neutral Durable starter leaks {provider_dependency}",
        )
    postgres_starter = read(
        "compileflow-durable/spring-boot/compileflow-durable-spring-boot-starter-postgresql/pom.xml"
    )
    for provider_dependency in (
        "compileflow-durable-spring-boot-starter",
        "compileflow-durable-spring-boot-autoconfigure-postgresql",
        "flyway-database-postgresql",
        "postgresql",
    ):
        require(
            provider_dependency in postgres_starter,
            f"PostgreSQL Durable starter misses {provider_dependency}",
        )
    mysql_starter = read(
        "compileflow-durable/spring-boot/compileflow-durable-spring-boot-starter-mysql/pom.xml"
    )
    for provider_dependency in (
        "compileflow-durable-spring-boot-starter", "compileflow-durable-spring-boot-autoconfigure-mysql",
        "flyway-mysql", "mysql-connector-j",
    ):
        require(provider_dependency in mysql_starter,
                f"MySQL Durable starter misses {provider_dependency}")

    health = read(
        "compileflow-durable/spring-boot/compileflow-durable-spring-boot-autoconfigure/src/main/java/"
        "com/alibaba/compileflow/durable/spring/boot/autoconfigure/observability/DurableHealthIndicator.java"
    )
    observation = read(
        "compileflow-durable/compileflow-durable-runtime/src/main/java/"
        "com/alibaba/compileflow/durable/runtime/DurableRuntimeObservation.java"
    )
    require("observation.snapshot()" in health and "store.checkAvailability()" in observation,
            "Durable health must probe its engine-owned authority through the read-only observer")
    for writable_resource in ("DurableStore", "DurableProcessRuntimeCache", "Supplier<DurableWorkerCoordinator>"):
        require(writable_resource not in health,
                f"Durable health must not acquire writable resource {writable_resource}")
    for provider_leak in ("DataSource", "clock_timestamp", "executeQuery"):
        require(provider_leak not in health, f"Provider-neutral Durable health leaks {provider_leak}")
    require(
        '"effectCapability", "process_scoped"' in health,
        "Process-scoped Effect capability must not become global Engine readiness",
    )


def check_documented_boundary() -> None:
    for path in AUTHORITATIVE_DOCUMENTS:
        require((ROOT / path).is_file(), f"Missing authoritative Durable document: {path}")

    architecture = read("docs/en/architecture/durable-architecture.md")
    normalized_architecture = " ".join(architecture.lower().split())
    for marker in (
        "starting a run saves an immutable process definition and records its `processid`",
        "aliases belong to the deploy control plane",
        "recovery uses the saved definition and does not consult the alias or require deploy",
        "engine first checks any retained creation record, before resolving an alias",
        "while that record is retained, retrying with the same source selector, effective routing options, and typed input returns the original run",
        "the original definition, exact dependencies, and stop policy continue to apply",
        "later alias changes or deletion cannot reroute the run",
        "kernel does not save generated java source, classes, bytecode, live objects, executor state, or in-memory routes",
        "if an application class, component, script executor, or serializer is missing, restore it in the deployment",
        "do not rewrite the saved definition to compensate for a missing application implementation",
        "an opaque credential for completing one persisted wait",
        "the same canonical result may be submitted again while the owning run and completed wait record remain queryable",
        "a different result conflicts",
        "retention cleanup can remove a consumed wait record even while its run is active",
        "deleting that record invalidates the token",
        "the caller cannot choose a recovery position",
        "the application does not need a token table",
        "durable does not offer fuzzy search",
        "a store provider must preserve atomicity, lock ordering, compare-and-set behavior, database-time rules, and token fencing",
    ):
        require(
            marker in normalized_architecture,
            f"Durable architecture misses boundary statement {marker!r}",
        )

    normalized_architecture = " ".join(architecture.split())
    for marker in (
        "content-addressed `processId`",
        "Its process code, model type, exact source bytes, and digest are immutable.",
        "Namespace and optional Version record where a Run was started from; they are not part of this stored semantic identity.",
        "Each Run records its exact root `processId`.",
        "Retention must keep every definition referenced by a recoverable or retained Run.",
    ):
        require(
            marker in normalized_architecture,
            f"Durable architecture misses recovery identity boundary {marker!r}",
        )


def main() -> int:
    checks = (
        check_maven_surface,
        check_database_baseline,
        check_admission_boundary,
        check_admission_behavior_contract,
        check_wait_token_contract,
        check_atomic_store_protocol,
        check_random_lease_fencing,
        check_store_contract,
        check_action_semantics,
        check_schema_startup_validation,
        check_optional_observability,
        check_documented_boundary,
    )
    try:
        for check in checks:
            check()
    except (DeliveryError, ET.ParseError, OSError, re.error) as failure:
        print(f"Durable kernel delivery check failed: {failure}", file=sys.stderr)
        return 1
    print("Durable kernel delivery check passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
