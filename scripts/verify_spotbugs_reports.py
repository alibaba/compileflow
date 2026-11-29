#!/usr/bin/env python3
"""Verify that SpotBugs completed a sound analysis for every requested module."""

from __future__ import annotations

import argparse
import sys
import xml.etree.ElementTree as ET
from pathlib import Path


REPORT_PATH = Path("target/spotbugsXml.xml")


def parse_non_negative_count(element: ET.Element, attribute: str, report: Path) -> int:
    value = element.get(attribute)
    try:
        count = int(value) if value is not None else -1
    except ValueError:
        count = -1
    if count < 0:
        raise ValueError(
            f"{report}: {element.tag}.{attribute} must be a non-negative integer, got {value!r}"
        )
    return count


def verify_report(report: Path) -> list[str]:
    errors: list[str] = []
    if not report.is_file():
        return [f"{report}: SpotBugs report is missing"]

    try:
        root = ET.parse(report).getroot()
    except (ET.ParseError, OSError) as failure:
        return [f"{report}: cannot parse SpotBugs report: {failure}"]

    if root.tag != "BugCollection":
        errors.append(f"{report}: expected BugCollection root, got {root.tag!r}")

    # SpotBugs emits these report-level elements as direct children.
    for tag in ("Errors", "FindBugsSummary", "BugInstance"):
        if len(root.findall(tag)) != sum(1 for _ in root.iter(tag)):
            errors.append(f"{report}: {tag} must be a direct child of BugCollection")

    error_summaries = root.findall("Errors")
    if len(error_summaries) != 1:
        errors.append(f"{report}: exactly one Errors summary is required")
        return errors
    analysis_errors = error_summaries[0]

    for tag in ("Error", "MissingClass"):
        if len(analysis_errors.findall(tag)) != sum(1 for _ in root.iter(tag)):
            errors.append(f"{report}: {tag} must be a direct child of the Errors summary")

    try:
        missing_count = parse_non_negative_count(analysis_errors, "missingClasses", report)
        error_count = parse_non_negative_count(analysis_errors, "errors", report)
    except ValueError as failure:
        errors.append(str(failure))
        return errors

    missing_classes = [
        (child.text or "").strip()
        for child in analysis_errors.findall("MissingClass")
    ]
    if missing_count != len(missing_classes):
        errors.append(
            f"{report}: missingClasses={missing_count}, but the report names "
            f"{len(missing_classes)} missing classes"
        )
    if missing_count:
        details = ", ".join(missing_classes) or "details unavailable"
        errors.append(f"{report}: analysis is incomplete; missing classes: {details}")
    error_details = len(analysis_errors.findall("Error"))
    if error_count != error_details:
        errors.append(f"{report}: errors={error_count}, but the report contains {error_details} Error element(s)")
    if error_count:
        errors.append(f"{report}: SpotBugs recorded {error_count} analysis error(s)")

    violations = len(root.findall("BugInstance"))
    if violations:
        errors.append(f"{report}: SpotBugs recorded {violations} violation(s)")
    summaries = root.findall("FindBugsSummary")
    if len(summaries) != 1:
        errors.append(f"{report}: exactly one FindBugsSummary is required")
    else:
        try:
            if parse_non_negative_count(summaries[0], "total_classes", report) == 0:
                errors.append(f"{report}: FindBugsSummary.total_classes must be positive")
        except ValueError as failure:
            errors.append(str(failure))
        try:
            bug_count = parse_non_negative_count(summaries[0], "total_bugs", report)
            if bug_count != violations:
                errors.append(
                    f"{report}: total_bugs={bug_count}, but the report contains "
                    f"{violations} BugInstance element(s)"
                )
        except ValueError as failure:
            errors.append(str(failure))
    return errors


def main() -> int:
    parser = argparse.ArgumentParser(
        description="Fail if requested SpotBugs XML reports are absent or incomplete."
    )
    parser.add_argument(
        "modules",
        nargs="+",
        type=Path,
        help="module directories whose target/spotbugsXml.xml reports must be sound",
    )
    args = parser.parse_args()

    reports = [module / REPORT_PATH for module in args.modules]
    errors = [error for report in reports for error in verify_report(report)]
    if errors:
        print("SpotBugs report verification failed:", file=sys.stderr)
        for error in errors:
            print(f"- {error}", file=sys.stderr)
        return 1

    print(f"Verified {len(reports)} complete SpotBugs report(s).")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
