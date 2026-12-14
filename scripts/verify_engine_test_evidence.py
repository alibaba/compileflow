#!/usr/bin/env python3
"""Select and verify the same Engine runtime contracts in Core CI and release CI."""

from __future__ import annotations

import argparse
import sys
from pathlib import Path

if __package__:
    from .junit_evidence import parse_junit_report
else:
    from junit_evidence import parse_junit_report


# Each executor must exercise the runtime strategy on every JDK. Only its
# platform-pool fallback is inapplicable on virtual-thread runtimes.
THREAD_CONTRACTS = {
    "com.alibaba.compileflow.engine.core.concurrent.ProcessEngineExecutorsTest": (
        "parallelExecutorUsesTheRuntimeThreadStrategy",
        "java17CallerRunsBranchEntersAndRestoresEngineOwnership",
    ),
    "com.alibaba.compileflow.engine.core.concurrent.JdkTaskExecutorsTest": (
        "selectsVirtualThreadsOnlyWhenTheRuntimeProvidesThem",
        "java17FallbackBoundsOwnedThreadsAndRunsSaturatedWorkInCaller",
    ),
}
CORE_TESTS = (
    # Concurrency and lifecycle
    *THREAD_CONTRACTS,
    "com.alibaba.compileflow.engine.core.concurrent.CoordinatorThreadPoolExecutorTest",
    "com.alibaba.compileflow.engine.core.runtime.execution.ParallelExecutorTest",
    "com.alibaba.compileflow.engine.core.runtime.execution.ParallelCoordinatorTest",
    "com.alibaba.compileflow.engine.core.runtime.execution.ActionExecutorTest",
    # Dynamic code
    "com.alibaba.compileflow.engine.core.runtime.script.JavaSourceScriptExecutorTest",
    "com.alibaba.compileflow.engine.core.java.codegen.JavaSourceCommentTest",
    "com.alibaba.compileflow.engine.core.java.compiler.GeneratedClassCompilerTest",
    "com.alibaba.compileflow.engine.core.java.compiler.InMemoryCompilationTest",
    "com.alibaba.compileflow.engine.core.runtime.action.ProcessActionInvokerTest",
    "com.alibaba.compileflow.engine.core.runtime.expression.RuntimeExpressionCompilerTest",
)
COMMON_TESTS = ("com.alibaba.compileflow.common.lifecycle.OperationGateTest",)
SLOW_TESTS = (
    "com.alibaba.compileflow.engine.test.system.DeploymentProjectionInstallationIntegrationTest",
    "com.alibaba.compileflow.engine.test.quality.concurrent.ConcurrentExecutionTest",
)
MODE_TEST = "com.alibaba.compileflow.engine.test.quality.boundary.ProcessRuntimeModeDifferentialTest"
# Require the same differential cases in smoke and release runs. Surefire includes
# injected arguments in the signature and numbers @ValueSource invocations from 1.
MODE_CONTRACTS = frozenset({
    "bpmnActionsAndLoopLimitsAreEquivalent",
    "bpmnMessageCatchIsEquivalent",
    "childMappingsAndActionPoliciesAreEquivalent",
    "decisionAndInclusiveSelectionAreEquivalent",
    "declaredReturnOrderIsEquivalent",
    "defaultValueTypesCannotBeShadowedByProcessVariables",
    "effectActionIsRejectedInBothRuntimeModes",
    "failureEquivalenceRejectsTwoSuccessfulExecutions",
    "generatorNamesDoNotRestrictProcessOrScriptInputsInEitherMode",
    "incompatibleChildOutputTypesFailGraphAdmissionBeforeBusinessCode(Path)",
    "interpretedRuntimeExecutesCompiledJavaCode",
    "loopFailureIsEquivalent",
    "tbbpmEmbeddedLoopControlIsEquivalent",
    "tbbpmEmbeddedScopesAreEquivalent",
    "tbbpmExpressionsBreakAndScriptsAreEquivalent",
    "tbbpmStructuredConcurrencyIsEquivalent",
    "tbbpmTriggerIsEquivalent",
    *(f"concurrentBranchesValidateAndCommitLoopOutputsInBothModes(String)[{i}]" for i in (1, 2, 3)),
    *(f"memberTypesRetainTheirOwnerInDefaultsAndExpressionBindings(String)[{i}]" for i in (1, 2)),
    *(f"processCallStringLiteralsPreserveExactValuesInBothModes(String, Path)[{i}]" for i in (1, 2, 3)),
})


def required_tests(java: str, core_only: bool, mode_only: bool = False) -> dict[str, tuple[str, ...]]:
    if mode_only:
        return {"compileflow-integration-tests": (MODE_TEST,)}
    tests = {"compileflow-core": CORE_TESTS, "compileflow-common": COMMON_TESTS}
    if not core_only and java == "17":
        tests["compileflow-integration-tests"] = (*SLOW_TESTS, MODE_TEST)
    if not core_only and java in ("21", "25"):
        tests["compileflow-integration-tests"] = (MODE_TEST,)
    return tests


def verify(root: Path, java: str, core_only: bool = False, *, mode_only: bool = False) -> list[str]:
    errors = []
    for module, classes in required_tests(java, core_only, mode_only).items():
        for classname in classes:
            path = root / module / "target/surefire-reports" / f"TEST-{classname}.xml"
            cases, problems = parse_junit_report(
                path, required_properties={"java.specification.version": java}
            )
            if problems:
                errors.extend(problems)
                continue
            if not any(not case.skipped for case in cases):
                errors.append(f"{path}: no executed tests")
            if classname == MODE_TEST:
                reported_modes = {case.name for case in cases if case.classname == MODE_TEST}
                for missing in sorted(MODE_CONTRACTS - reported_modes):
                    errors.append(f"{path}: missing mode contract {missing}")
            allowed_skip = None
            if classname in THREAD_CONTRACTS:
                strategy, fallback = THREAD_CONTRACTS[classname]
                reported = {case.identity for case in cases}
                for method in (strategy, fallback):
                    if (classname, method) not in reported:
                        errors.append(f"{path}: missing thread contract {method}")
                if java in ("21", "25"):
                    allowed_skip = (classname, fallback)
            for case in cases:
                if case.classname != classname:
                    errors.append(f"{path}: unexpected testcase class {case.classname!r}")
                if case.failed or case.errored:
                    errors.append(f"{path}: failed test {case.name}")
                if case.skipped and case.identity != allowed_skip:
                    errors.append(f"{path}: skipped test {case.name}")
    return errors


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", choices=("17", "21", "25"), required=True)
    scope = parser.add_mutually_exclusive_group()
    scope.add_argument("--core-only", action="store_true", help="Exclude integration tests for Core CI")
    scope.add_argument("--mode-only", action="store_true", help="Check the newer-runtime integration smoke test")
    parser.add_argument("--selector", action="store_true", help="Print the newer-runtime Surefire selector")
    args = parser.parse_args()
    if args.mode_only and args.java == "17":
        parser.error("Java 17 requires the full suite")
    tests = required_tests(args.java, args.core_only, args.mode_only)
    if args.selector:
        if args.java == "17":
            parser.error("Java 17 requires the full suite")
        print(",".join(name.rsplit(".", 1)[-1] for classes in tests.values() for name in classes))
        return 0
    errors = verify(Path.cwd(), args.java, args.core_only, mode_only=args.mode_only)
    if errors:
        print("\n".join(errors), file=sys.stderr)
        return 1
    print(f"Verified {sum(map(len, tests.values()))} Engine test classes on Java {args.java}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
