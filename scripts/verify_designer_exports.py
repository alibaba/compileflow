#!/usr/bin/env python3
"""Exercise the standalone Playwright downloads with this checkout's Java engine."""

import argparse
import hashlib
import os
from pathlib import Path
import re
import shlex
import subprocess
from xml.etree import ElementTree as ET

if __package__:
    from .junit_evidence import parse_junit_report
else:
    from junit_evidence import parse_junit_report

ROOT = Path(__file__).resolve().parents[1]


def test_arguments(results: Path, model: str, suffix: str, *, reimport: bool = False) -> list[str]:
    # Read Playwright's clipboard evidence as data. Never run it through a shell.
    directory = "*/reimport" if reimport else "*"
    matches = list(results.glob(f"{directory}/{model.lower()}-commands.txt"))
    if len(matches) != 1:
        raise SystemExit(f"Expected one set of {model} clipboard commands, found {len(matches)}")
    source = matches[0]
    commands = source.read_text(encoding="utf-8").splitlines()
    if len(commands) != 3:
        raise SystemExit(f"Missing {model} check, run or test command")
    try:
        args = shlex.split(commands[2])
    except ValueError:
        raise SystemExit(f"Malformed {model} clipboard command") from None
    return resolve_downloads(source, args, model, suffix)


def resolve_downloads(source: Path, args: list[str], model: str, suffix: str) -> list[str]:
    if len(args) != 7 or args[:3] != ["./cf", "test", model] or args[5] != "--cases":
        raise SystemExit(f"Unexpected {model} test command")
    code = args[3]
    prefix = "$HOME/Downloads/"
    flow = args[4].removeprefix(prefix)
    cases = args[6].removeprefix(prefix)
    if (not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._-]*", code)
            or not re.fullmatch(re.escape(f"flow-{code}-") + "[0-9a-f]{16}" + re.escape(suffix), flow)
            or not re.fullmatch(re.escape(flow) + r"[.][0-9a-f]{16}[.]cases[.]json", cases)
            or not all(value.startswith(prefix) for value in (args[4], args[6]))):
        raise SystemExit(f"Unexpected {model} download names")
    for index, filename in ((4, flow), (6, cases)):
        file = source.parent / filename
        if not file.is_file() or file.is_symlink():
            raise SystemExit(f"Missing {model} download: {filename}")
        args[index] = str(file.resolve())
    return args


def report_arguments(source: Path) -> list[str]:
    command = source.read_text(encoding="utf-8").removesuffix("\n")
    try:
        args = shlex.split(command)
    except ValueError:
        raise SystemExit("Malformed report command") from None
    if len(args) != 11 or args[2] not in ("TBBPM", "BPMN"):
        raise SystemExit("Unexpected report command")
    model = args[2]
    resolved = resolve_downloads(source, args[:7], model, ".bpm" if model == "TBBPM" else ".bpmn")
    expected = (f'./cf test {model} {args[3]} "{args[4]}" --cases "{args[6]}" '
                f'--junit --bind-inputs > "{args[6]}.xml"')
    if command != expected:
        raise SystemExit("Expected the report command for these exact downloads")
    return resolved


def verify_report(args: list[str], report: Path, *, mismatch: bool = False):
    definition = f"{args[2]}\n{args[3]}\n".encode("utf-8") + Path(args[4]).read_bytes()
    cases, errors = parse_junit_report(report, required_properties={
        "compileflow.binding": "1",
        "compileflow.definition.sha256": hashlib.sha256(definition).hexdigest(),
        "compileflow.cases.sha256": hashlib.sha256(Path(args[6]).read_bytes()).hexdigest(),
    })
    if (errors
            or [case.identity for case in cases] != [("CompileFlow", "case-1"), ("CompileFlow", "case-2")]
            or any(case.skipped or case.errored for case in cases)
            or [case.failed for case in cases] != [False, mismatch]):
        raise SystemExit(f"Unexpected designer results in {report}: {errors}")
    root = ET.parse(report).getroot()
    if root.tag != "testsuite" or len(root.findall("testcase")) != 2:
        raise SystemExit(f"Expected one CompileFlow suite with two cases in {report}")
    for index, case in enumerate(root.findall("testcase")):
        failed = mismatch and index == 1
        status = "OUTPUT_MISMATCH" if failed else "PASS"
        expected = f"COMPILED {status} INTERPRETED {status}"
        if ([node.tag for node in case] != (["failure", "system-out"] if failed else ["system-out"])
                or any(node.text != expected for node in case)
                or (failed and case[0].get("message") != expected)):
            raise SystemExit(f"Unexpected mode result in {report} for case {index + 1}")
    print(f"PASS  {report.stem}  (2 cases, compiled and interpreted)")


def verify_cases(args: list[str], report: Path, *, mismatch: bool = False):
    env = {k: v for k, v in os.environ.items() if k != "CF_CLASSPATH"}
    if report.is_symlink():
        raise SystemExit("Expected a regular output path")
    with report.open("wb") as output:
        run = subprocess.run([*args, "--junit", "--bind-inputs"], cwd=ROOT, env=env, stdout=output)
    if run.returncode != int(mismatch):
        raise SystemExit(f"Unexpected designer exit code {run.returncode} for {report}")
    verify_report(args, report, mismatch=mismatch)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("results", type=Path, nargs="?", default=ROOT / "compileflow-workbench/web/test-results")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--report-command", type=Path, help="run a Playwright report command while its dialog is open")
    mode.add_argument("--check-imports", action="store_true", help="check the imported reports without rerunning actions")
    parser.add_argument("--expect-mismatch", action="store_true")
    options = parser.parse_args()
    if options.report_command:
        args = report_arguments(options.report_command)
        verify_cases(args, Path(args[6] + ".xml"), mismatch=options.expect_mismatch)
        return
    if options.expect_mismatch:
        parser.error("--expect-mismatch requires --report-command")
    results = options.results
    bpmn = test_arguments(results, "BPMN", ".bpmn")
    original = test_arguments(results, "TBBPM", ".bpm")
    edited = test_arguments(results, "TBBPM", ".bpm", reimport=True)
    if original[3] != edited[3] or Path(original[4]).name == Path(edited[4]).name:
        raise SystemExit("Expected two distinct snapshots of the same TBBPM flow")
    if options.check_imports:
        changed = report_arguments(Path(edited[4]).parent / "previous-report.txt")
        if (changed[:6] != edited[:6] or changed[6] == edited[6]
                or Path(changed[6]).read_bytes() != Path(original[6]).read_bytes()):
            raise SystemExit("Expected the original cases and the edited XML before correcting the default")
        for args in (bpmn, original, changed, edited):
            verify_report(args, Path(args[6] + ".xml"), mismatch=args == changed)
        return
    verify_cases(bpmn, results / "TEST-designer-BPMN.xml")
    verify_cases(original, results / "TEST-designer-TBBPM.xml")
    verify_cases([*edited[:-1], original[-1]], results / "expected-mismatch.xml", mismatch=True)
    verify_cases(edited, results / "TEST-designer-reimport.xml")


if __name__ == "__main__":
    main()
