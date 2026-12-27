"""Shared JUnit XML parsing for repository evidence verifiers."""

from __future__ import annotations

import xml.etree.ElementTree as ET
from dataclasses import dataclass
from pathlib import Path


COUNT_ATTRIBUTES = ("tests", "failures", "errors", "skipped")


def index_surefire_reports(root: Path) -> dict[str, list[Path]]:
    """Index exact simple class names, keeping collisions across packages and modules."""
    reports: dict[str, list[Path]] = {}
    for path in sorted(root.glob("**/target/surefire-reports/TEST-*.xml")):
        classname = path.stem.removeprefix("TEST-").rsplit(".", 1)[-1]
        reports.setdefault(classname, []).append(path)
    return reports


@dataclass(frozen=True)
class JUnitCase:
    """One test result with the status needed by release evidence gates."""

    classname: str
    name: str
    failed: bool
    errored: bool
    skipped: bool

    @property
    def identity(self) -> tuple[str, str]:
        return self.classname, self.name


def flat_test_suites(
    root: ET.Element, path: Path,
) -> tuple[list[ET.Element], list[str]]:
    """Validate that every suite, testcase, and outcome belongs to a flat report."""
    if root.tag == "testsuite":
        suites = [root]
    elif root.tag == "testsuites":
        suites = list(root.findall("testsuite"))
    else:
        return [], [f"{path}: expected testsuite or testsuites root, found {root.tag!r}"]
    if not suites:
        return [], [f"{path}: report contains no test suites"]

    # The producers admitted here emit flat suites. Reject unaccounted
    # descendants instead of accepting only the passing direct children.
    if list(root.iter("testsuite")) != suites or root.find(".//testsuites") is not None:
        return [], [f"{path}: nested or hidden test suites are not admitted"]
    elements = [element for suite in suites for element in suite.findall("testcase")]
    if list(root.iter("testcase")) != elements:
        return [], [f"{path}: testcase outside a direct test suite"]
    for outcome in ("failure", "error", "skipped"):
        accounted = sum(len(element.findall(outcome)) for element in elements)
        if len(list(root.iter(outcome))) != accounted:
            return [], [f"{path}: unaccounted {outcome} outcome outside a testcase"]
    for outcome in ("flakyFailure", "flakyError", "rerunFailure", "rerunError"):
        if next(root.iter(outcome), None) is not None:
            return [], [f"{path}: report contains flaky tests or rerun failure evidence"]
    return suites, []


def parse_junit_report(
    path: Path, *, required_properties: dict[str, str] | None = None,
) -> tuple[list[JUnitCase], list[str]]:
    """Parse one JUnit report and validate its structural accounting."""
    if not path.is_file():
        return [], [f"missing JUnit report: {path}"]
    try:
        root = ET.parse(path).getroot()
    except (ET.ParseError, OSError) as exception:
        return [], [f"cannot parse JUnit report {path}: {exception}"]

    suites, errors = flat_test_suites(root, path)
    if errors:
        return [], errors

    cases: list[JUnitCase] = []
    for index, suite in enumerate(suites):
        suite_cases = [_case(element) for element in suite.findall("testcase")]
        cases.extend(suite_cases)
        label = f"{path}: suite {suite.get('name') or index!r}"
        _compare_counts(label, suite, suite_cases, errors)
        for key, expected in (required_properties or {}).items():
            values = [
                prop.get("value") for prop in suite.findall("properties/property")
                if prop.get("name") == key
            ]
            if values != [expected]:
                errors.append(f"{label}: expected {key}={expected!r}, found {values!r}")
    if root.tag == "testsuites":
        _compare_counts(f"{path}: report root", root, cases, errors)

    seen: set[tuple[str, str]] = set()
    for case in cases:
        if not case.classname or not case.name:
            errors.append(
                f"{path}: testcase has incomplete identity: "
                f"classname={case.classname!r}, name={case.name!r}"
            )
            continue
        if case.identity in seen:
            errors.append(
                f"{path}: duplicate testcase: {case.classname} :: {case.name}"
            )
        seen.add(case.identity)
    return cases, errors


def status_counts(cases: list[JUnitCase]) -> dict[str, int]:
    """Return actual JUnit counts for parsed cases."""
    return {
        "tests": len(cases),
        "failures": sum(case.failed for case in cases),
        "errors": sum(case.errored for case in cases),
        "skipped": sum(case.skipped for case in cases),
    }


def _case(element: ET.Element) -> JUnitCase:
    return JUnitCase(
        classname=element.get("classname", "").strip(),
        name=element.get("name", "").strip(),
        failed=element.find("failure") is not None,
        errored=element.find("error") is not None,
        skipped=element.find("skipped") is not None,
    )


def _compare_counts(
    label: str,
    element: ET.Element,
    cases: list[JUnitCase],
    errors: list[str],
) -> None:
    actual = status_counts(cases)
    for name in COUNT_ATTRIBUTES:
        raw = element.get(name)
        if raw is None:
            errors.append(f"{label}: missing {name!r} count")
            continue
        try:
            declared = int(raw)
        except ValueError:
            errors.append(f"{label}: invalid {name!r} count {raw!r}")
            continue
        if declared < 0:
            errors.append(f"{label}: negative {name!r} count {declared}")
        elif declared != actual[name]:
            errors.append(
                f"{label}: declares {name}={declared}, but contains {actual[name]}"
            )
