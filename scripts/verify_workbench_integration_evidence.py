#!/usr/bin/env python3
"""Verify the required bundled Workbench integration evidence in a JUnit report."""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

if __package__:
    from .junit_evidence import parse_junit_report, status_counts
else:
    from junit_evidence import parse_junit_report, status_counts


TestIdentity = tuple[str, str]

# Pin release acceptance scenarios independently of Playwright discovery.
# A changed test filter or missing spec must not turn missing evidence into success.
REQUIRED_CASES: frozenset[TestIdentity] = frozenset(
    {
        ("server-api.spec.ts", "compileflow-workbench-server integration › health endpoint is UP"),
        (
            "deployment-health-evidence.spec.ts",
            "health UI contract: failed reevaluation cannot reuse a previous healthy decision",
        ),
        (
            "deployment-health-evidence.spec.ts",
            "health UI contract: a conflict reload invalidates evidence from the previous revision",
        ),
        (
            "server-api.spec.ts",
            "compileflow-workbench-server integration › protected APIs reject requests without the configured key",
        ),
        (
            "server-api.spec.ts",
            "compileflow-workbench-server integration › managed edge replaces client-supplied upstream credentials",
        ),
        (
            "server-api.spec.ts",
            "compileflow-workbench-server integration › examples catalog is served",
        ),
        (
            "server-api.spec.ts",
            "compileflow-workbench-server integration › monitoring trends honors interval=1m for 1h range",
        ),
        (
            "server-api.spec.ts",
            "compileflow-workbench-server integration › operations health endpoints expose deployment, runtime, and async state",
        ),
        (
            "workbench-deployment-lifecycle.spec.ts",
            "publishes, canaries, promotes, rolls back, and executes the effective versions",
        ),
        (
            "workbench-deployment-lifecycle.spec.ts",
            "the wizard requires a new review after a concurrent deployment and can recover a lost receipt",
        ),
        (
            "workbench-import-roundtrip.spec.ts",
            "TBBPM keeps its process description from browser import through designer save and publication",
        ),
        (
            "workbench-import-roundtrip.spec.ts",
            "BPMN keeps its process description from browser import through designer save and publication",
        ),
        (
            "workbench-operations.spec.ts",
            "bundled Workbench monitors through the trusted edge and cancels global maintenance",
        ),
        (
            "workbench-product-home.spec.ts",
            "bundled product home uses the server catalog and opens the selected real workflow",
        ),
        (
            "workbench-draft-identity.spec.ts",
            "a published version remains discoverable and deployable in the browser after draft deletion",
        ),
        (
            "workbench-runtime-chain.spec.ts",
            "persisted async invocation is idempotent, version-pinned, and observable",
        ),
        (
            "workbench-runtime-chain.spec.ts",
            "persisted async invocation exhausts retries, dead-letters, and requeues the pinned version",
        ),
        (
            "workbench-deployment-operator.spec.ts",
            "real browser changes canary weight, aborts, retires and reactivates the same Alias",
        ),
        (
            "workbench-draft-identity.spec.ts",
            "draft recreation rejects stale mutations and preserves publication retry identity",
        ),
        (
            "workbench-maintenance-confirm.spec.ts",
            "real browser confirmation requeues deployment tasks and exact async redrive generations",
        ),
        (
            "workbench-maintenance-confirm.spec.ts",
            "real log detail, filtered CSV download and bounded historical purge complete in the browser",
        ),
        (
            "workbench-monitoring-range.spec.ts",
            "monitoring range change hides earlier observations during success",
        ),
        (
            "workbench-monitoring-range.spec.ts",
            "monitoring range change hides earlier observations during failure",
        ),
        (
            "workbench-publication-diagnostic.spec.ts",
            "publication diagnostic locates the exact rejected node",
        ),
        (
            "workbench-publication-diagnostic.spec.ts",
            "publication diagnostic rejects a changed draft revision",
        ),
        (
            "workbench-version-selection.spec.ts",
            "keeps the chosen version metadata through delayed search, review and actual deployment",
        ),
        (
            "workbench-version-selection.spec.ts",
            "isolates a different process while the previous version search is still returning",
        ),
        (
            "workbench-version-selection.spec.ts",
            "shows an out-of-range Java Instant without losing the artifact on a narrow viewport",
        ),
        (
            "workbench-version-selection.spec.ts",
            "keeps shared previews inside their frames on Home, Learn and Build at desktop and mobile widths",
        ),
        (
            "workbench-version-selection.spec.ts",
            "rejects invalid digest and retries the same exact published version",
        ),
        (
            "workbench-version-selection.spec.ts",
            "rejects blank publication time and retries the same exact published version",
        ),
        (
            "workbench-version-selection.spec.ts",
            "rejects blank publisher and retries the same exact published version",
        ),
        (
            "workbench-version-selection.spec.ts",
            "rejects duplicate call site bindings and retries the same exact published version",
        ),
    }
)


DURABLE_REQUIRED_CASES: frozenset[TestIdentity] = frozenset(
    {
        (
            "workbench-durable-lifecycle.spec.ts",
            "bundled Durable host preserves Run authority across route changes and native recovery",
        ),
        (
            "workbench-durable-operator.spec.ts",
            "real Effect retry and confirmed success converge from browser decisions",
        ),
        (
            "workbench-durable-operator.spec.ts",
            "real Effect can be reconciled to a failed Run from the browser",
        ),
        (
            "workbench-durable-operator.spec.ts",
            "backend SDK completion and replay become a successful Run in the browser",
        ),
        (
            "workbench-durable-operator.spec.ts",
            "real Wait and terminal Outbox decisions preserve their different authority contracts",
        ),
    }
)


def verify_report(
    path: Path, required_cases: frozenset[TestIdentity] = REQUIRED_CASES
) -> list[str]:
    cases, errors = parse_junit_report(path)
    executed = {case.identity for case in cases if all(case.identity)}
    actual = status_counts(cases)
    if actual["failures"] or actual["errors"] or actual["skipped"]:
        errors.append(
            "integration evidence is not clean: "
            f"failures={actual['failures']}, errors={actual['errors']}, skipped={actual['skipped']}"
        )

    for classname, name in sorted(required_cases - executed):
        errors.append(f"missing required testcase: {classname} :: {name}")
    return errors


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", type=Path, help="Playwright JUnit XML report")
    parser.add_argument("--target", choices=("PROCESS", "DURABLE"), default="PROCESS")
    args = parser.parse_args(argv)

    required = DURABLE_REQUIRED_CASES if args.target == "DURABLE" else REQUIRED_CASES
    errors = verify_report(args.report, required)
    if errors:
        for error in errors:
            print(f"ERROR: {error}", file=sys.stderr)
        return 1
    print(f"Verified {len(required)} required {args.target} Workbench integration testcases")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
