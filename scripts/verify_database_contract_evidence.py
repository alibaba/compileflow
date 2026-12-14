#!/usr/bin/env python3
"""Reject missing, failed, or skipped real-database JUnit contract evidence."""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

if __package__:
    from .junit_evidence import index_surefire_reports, parse_junit_report, status_counts
    from .verify_durable_release_evidence import MYSQL_REQUIRED_TEST_CASES
else:
    from junit_evidence import index_surefire_reports, parse_junit_report, status_counts
    from verify_durable_release_evidence import MYSQL_REQUIRED_TEST_CASES


# JDBC store and repository contracts share a core and have dialect-specific checks.
DEPLOY_STORE_CASES = frozenset({
    "authorityOnlyAuditFailureRollsBackAliasAndRollout",
    "authorityOnlyMutationsKeepAliasRolloutAndAuditWithoutRoutingOutbox",
    "canaryRepairUsesTheSameDeliveryAsTheOriginalRollout",
    "changedIntentConflictsAfterItsFirstIdempotencyReadMissesTheWinner",
    "eventHistoryIsBoundedAndContinuesAfterItsImmutableSequence",
    "eventKeysetPreservesSequencesBeyondJavascriptPrecision",
    "existingDeadLetterBlocksReactivationOfAnEquivalentDeliveredRow",
    "failedRolloutLeavesNoPartialAliasAuditOrOutboxState",
    "globalAliasScanUsesEveryIdentityComponentAndRejectsUnboundedPages",
    "identicalCreateReplaysAfterItsFirstIdempotencyReadMissesTheWinner",
    "immutableVersionReplayRequiresTheSameExecutableArtifact",
    "keysetPaginationUsesCreatedTimeThenExactVersion",
    "leaseCannotCompleteOrRetryAfterWaitingPastExpiry",
    "modelTypeBelongsToTheExactVersion",
    "onlyOneActiveCanaryMayOwnAnAlias",
    "outboxDeliveryAndRetryCommitAfterClockMovesBackward",
    "outboxEnsureNeverReactivatesAfterUncertainDuplicateRollback",
    "outboxEnsureReinsertsWhenRetentionDeletesTheDuplicateAfterRollback",
    "outboxLeaseTokenFencesLateWorkersAndDeliveredFactsCanBeReactivated",
    "processIdentityAndVersionComparisonAreExactAndCaseSensitive",
    "promotionCommitsAfterAliasClockMovesBackward",
    "promotionCommitsAfterRolloutClockMovesBackward",
    "providerClockIsAuthoritativeAndReturnsEpochMilliseconds",
    "publishedProcessCatalogIsDistinctBoundedLiteralAndIndependentOfAliases",
    "repairRecognizesPreviouslyStoredUnsortedTargetingWithoutResettingRetryState",
    "retirementFailureRollsBackAuthorityRolloutAuditAndOutbox",
    "retirementPreservesIdentityVersionHistoryAndMonotonicRevision",
    "retirementRejectsAnActiveCanary",
    "retirementReplayWinsBeforeStaleRevisionCheckAndNeverRecreatesRoute",
    "rollbackFailureNeverCommitsPartialRolloutOnPoolReset",
    "rolloutCommitsAliasAuditAndOutboxAsOneObservableFact",
    "rolloutIdempotencyAndAliasRevisionAreCompareAndSetBoundaries",
    "schemaStillRejectsNonpositiveTimestampsAndMissingTerminalCompletion",
    "standaloneOutboxAppendCommits",
    "standaloneOutboxEnsureCoalescesActiveDelivery",
    "standaloneOutboxEnsureCommits",
    "standaloneOutboxEnsurePreservesDeadLetter",
    "standaloneOutboxEnsureReactivatesDeliveredRecord",
    "standaloneOutboxRequeueCommits",
    "standaloneOutboxRetentionCommits",
    "versionListReadsMetadataWithoutExecutableBodies",
    "versionPersistenceRejectsUnreadableBindingsWithoutCreatingAPublication",
})

MYSQL_DEPLOY_STORE_CASES = frozenset({
    "epochClockAgreesAcrossWorkerJvmAndConnectionTimeZones",
    "epochClockPreservesBothOccurrencesOfTheDaylightSavingOverlap",
    "rejectsUnsuitableOrMissingAuthorityTable(String)[1]",
    "rejectsUnsuitableOrMissingAuthorityTable(String)[2]",
    "rejectsUnsuitableOrMissingAuthorityTable(String)[3]",
})

DEPLOY_REPOSITORY_CASES = frozenset({
    "competingCanaryMutationAndCreateDoNotDeadlock",
    "concurrentImmutableVersionWritesPreserveOneExactIdentity",
    "concurrentOutboxClaimsSkipLockedRowsAndMakeParallelProgress",
    "concurrentReconciliationEnsuresCoalesceToOneDelivery",
    "concurrentRolloutsApplyCasAndKeepIdempotentReplayStable",
    "databaseRejectsMutationOfImmutableVersionAndAppendOnlyRolloutEvent",
    "deliveredOutboxRetentionIsBoundedAndUsesOrderedIndex",
    "expiredOutboxClaimIsReclaimedAndFencesThePreviousWorker",
    "schemaRejectsNullActiveRolloutMarker",
    "schemaRejectsNullCanaryWeight",
    "schemaRejectsNullSourcePhaseAfterTheFirstEvent",
    "successfulDeliveryBeforeCrashIsReplayedIdempotentlyAfterLeaseExpiry",
})

POSTGRES_DEPLOY_REPOSITORY_CASES = frozenset({
    "rejectsUnloggedAuthorityTablesDespiteValidMigrationHistory(String)[1]",
    "rejectsUnloggedAuthorityTablesDespiteValidMigrationHistory(String)[2]",
})


DEPLOY_CONTRACTS = {
    "deploy.postgres.LocalPostgresDeployStoreContractTest": DEPLOY_STORE_CASES,
    "deploy.mysql.LocalMySqlDeployStoreContractTest": DEPLOY_STORE_CASES | MYSQL_DEPLOY_STORE_CASES,
    "deploy.postgres.PostgreSqlDeployRepositoryContractTest": DEPLOY_REPOSITORY_CASES | POSTGRES_DEPLOY_REPOSITORY_CASES,
    "deploy.mysql.MySqlDeployRepositoryContractTest": DEPLOY_REPOSITORY_CASES,
}

# The DML-only run exercises the same contracts as the MySQL container.
LOCAL_MYSQL_MINIMUMS = {
    "LocalMySqlDurableStoreContractTest": 192,
    "LocalMySqlDurableWaitBackendTest": 57,
    "LocalMySqlDurableCreationRetryTest": 8,
    "LocalMySqlDurableEffectFaultTest": 34,
    "LocalMySqlEmissionBudgetTest": 5,
}


def mysql_container_suite(test_class: str) -> str:
    container = test_class.removeprefix("Local")
    if container == "MySqlEmissionBudgetTest":
        return "MySqlDurableEmissionBudgetTest"
    return container


def required_mysql_methods(test_class: str) -> set[str]:
    container = mysql_container_suite(test_class)
    prefix = f"com.alibaba.compileflow.durable.mysql.{container}#"
    return {case.removeprefix(prefix) for case in MYSQL_REQUIRED_TEST_CASES if case.startswith(prefix)}


def verify(root: Path, database: str, required_classes: list[str]) -> list[str]:
    errors: list[str] = []
    by_class = index_surefire_reports(root)
    deploy = {suite.rsplit(".", 1)[1]: (f"com.alibaba.compileflow.{suite}", methods)
              for suite, methods in DEPLOY_CONTRACTS.items()}
    for test_class in required_classes:
        reports = by_class.get(test_class, [])
        if len(reports) != 1:
            errors.append(f"expected one {database} report for {test_class}, found {len(reports)}")
            continue
        cases, parse_errors = parse_junit_report(reports[0])
        errors.extend(parse_errors)
        for case in cases:
            if case.classname.rsplit(".", 1)[-1] != test_class:
                errors.append(
                    f"{reports[0]}: expected classname for {test_class}, found {case.classname!r}"
                )
        counts = status_counts(cases)
        if test_class in deploy:
            classname, expected = deploy[test_class]
            reported = {case.name for case in cases if case.classname == classname}
            if missing := expected - reported:
                errors.append(f"{test_class}: missing required tests: {', '.join(sorted(missing))}")
        elif test_class in LOCAL_MYSQL_MINIMUMS:
            expected = required_mysql_methods(test_class)
            classname = f"com.alibaba.compileflow.durable.mysql.{test_class}"
            reported = {case.name for case in cases if case.classname == classname}
            if not expected:
                errors.append(f"{test_class}: no matching MySQL contract policy")
            if missing := expected - reported:
                errors.append(f"{test_class}: missing required tests: {', '.join(sorted(missing))}")
            minimum = LOCAL_MYSQL_MINIMUMS[test_class]
            if len(reported) < minimum:
                errors.append(f"{test_class}: expected at least {minimum} tests, found {len(reported)}")
        if counts["tests"] < 1 or any(counts[name] for name in ("failures", "errors", "skipped")):
            errors.append(
                f"{reports[0]}: {database} evidence is not clean: tests={counts['tests']}, "
                f"failures={counts['failures']}, errors={counts['errors']}, skipped={counts['skipped']}"
            )
    return errors


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--database", required=True)
    parser.add_argument("--require", action="append", required=True, dest="required_classes")
    parser.add_argument("--root", type=Path, default=Path("."))
    args = parser.parse_args(argv)
    errors = verify(args.root, args.database, args.required_classes)
    if errors:
        for error in errors:
            print(f"ERROR: {error}", file=sys.stderr)
        return 1
    print(f"Verified {len(args.required_classes)} clean {args.database} contract reports")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
