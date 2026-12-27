#!/usr/bin/env python3
"""Aggregate a complete, same-commit Durable CI evidence matrix."""

from __future__ import annotations

import argparse
import hashlib
import json
import re
import sys
from collections import Counter
from pathlib import Path
from typing import Iterable

try:
    from scripts.evidence_io import read_bounded_bytes
    from scripts.evidence_io import write_json as write_evidence
    from scripts.verify_durable_test_evidence import (
        EvidenceError,
        MAXIMUM_REPORT_BYTES,
        main as verify_test_evidence_main,
        parse_metadata,
        parse_report,
        unpassed_required_testcases,
    )
except ModuleNotFoundError:  # Direct script execution from scripts/.
    from evidence_io import read_bounded_bytes
    from evidence_io import write_json as write_evidence
    from verify_durable_test_evidence import (
        EvidenceError,
        MAXIMUM_REPORT_BYTES,
        main as verify_test_evidence_main,
        parse_metadata,
        parse_report,
        unpassed_required_testcases,
    )


TEST_EVIDENCE_SCHEMA = "compileflow-durable-test-evidence/v2"
RELEASE_EVIDENCE_SCHEMA = "compileflow-durable-release-evidence/v2"
COMMIT_PATTERN = re.compile(r"[0-9a-f]{40}")
POSTGRES_VERSION_PATTERN = re.compile(r"[0-9]+\.[0-9]+")
MYSQL_VERSION_PATTERN = re.compile(r"8[.]4[.][0-9]+")
COUNT_FIELDS = (
    "tests", "failures", "errors", "skipped", "flakes", "passed"
)
FRONTEND_REQUIRED_TEST_CASES = frozenset(
    {
        "src/shared/api/__tests__/durable.transport.test.ts#Durable 'start' Axios request > preserves the original -0.0 token through the actual request transform",
        "src/shared/api/__tests__/durable.transport.test.ts#Durable 'start' Axios request > preserves the original 1.00 token through the actual request transform",
        "src/shared/api/__tests__/durable.transport.test.ts#Durable 'start' Axios request > preserves the original 9007199254740993 token through the actual request transform",
        "src/shared/api/__tests__/durable.transport.test.ts#Durable 'start' Axios request > preserves the original 0.12345678901234567890123456789 token through the actual request transform",
        "src/shared/api/__tests__/durable.transport.test.ts#Durable 'preview' Axios request > preserves the original -0.0 token through the actual request transform",
        "src/shared/api/__tests__/durable.transport.test.ts#Durable 'preview' Axios request > preserves the original 1.00 token through the actual request transform",
        "src/shared/api/__tests__/durable.transport.test.ts#Durable 'preview' Axios request > preserves the original 9007199254740993 token through the actual request transform",
        "src/shared/api/__tests__/durable.transport.test.ts#Durable 'preview' Axios request > preserves the original 0.12345678901234567890123456789 token through the actual request transform",
        "src/shared/api/__tests__/durable.transport.test.ts#Durable 'effect result' Axios request > preserves the original -0.0 token through the actual request transform",
        "src/shared/api/__tests__/durable.transport.test.ts#Durable 'effect result' Axios request > preserves the original 1.00 token through the actual request transform",
        "src/shared/api/__tests__/durable.transport.test.ts#Durable 'effect result' Axios request > preserves the original 9007199254740993 token through the actual request transform",
        "src/shared/api/__tests__/durable.transport.test.ts#Durable 'effect result' Axios request > preserves the original 0.12345678901234567890123456789 token through the actual request transform",
        "src/shared/api/__tests__/durable.transport.test.ts#Durable 'start' Axios request > rejects invalid object JSON null before transport",
        'src/shared/api/__tests__/durable.transport.test.ts#preserves duplicate properties for server validation rather than silently choosing the last',
        'src/shared/api/__tests__/durable.transport.test.ts#still rejects an invalid server response after a raw JSON submission',
        'src/operate/pages/__tests__/DurableRuns.test.tsx#Durable Run JSON input > submits the original JSON and retains the reserved identity after an ambiguous response',
        'src/shared/components/__tests__/DurablePreviewSection.test.tsx#Durable preview identity > preserves raw JSON while retaining an ambiguous Run ID and blocking duplicate starts',
        "src/operate/components/__tests__/DurableRunDetails.test.tsx#sends the exact Effect identity, review revision and raw result for 'CONFIRM_SUCCEEDED'",
    }
)
WORKBENCH_REQUIRED_TEST_CASES = frozenset(
    {
        'com.alibaba.compileflow.workbench.server.durable.DurableHttpJsonContractTest#rawVersionAdmissionPreservesDeclaredNumericValues',
        'com.alibaba.compileflow.workbench.server.durable.DurableHttpJsonContractTest#rawPreviewAdmissionPreservesDeclaredNumericValues',
        'com.alibaba.compileflow.workbench.server.durable.DurableHttpJsonContractTest#invalidNumbersNeverSubmitARun',
        'com.alibaba.compileflow.workbench.server.durable.DurableHttpJsonContractTest#strictMetadataAndJsonShapeRejectBeforeAdmission',
        'com.alibaba.compileflow.workbench.server.durable.DurableHttpJsonContractTest#effectResolutionForwardsOriginalResultAndTrustedAuditMetadata',
        'com.alibaba.compileflow.workbench.server.durable.DurableHttpJsonContractTest#bodyLimitAndJsonMediaTypeRemainEnforced',
        'com.alibaba.compileflow.workbench.server.durable.DurableHttpJsonContractTest#admissionBudgetRejectsBeforeJsonAdmission',
        'com.alibaba.compileflow.workbench.server.durable.DurableHttpJsonContractTest#metadataReaderDoesNotMaterializeBusinessValues',
        'com.alibaba.compileflow.workbench.server.durable.DurableActiveWorkResponseTest#pendingEffectOmitsUnknownEpisodeAndOtherAbsentOptionalFields',
        'com.alibaba.compileflow.workbench.server.durable.DurableActiveWorkResponseTest#pendingRetryRetainsItsUnresolvedUnknownEpisode',
        'com.alibaba.compileflow.workbench.server.durable.DurableActiveWorkResponseTest#uncertainEffectRetainsUnknownEpisodeAndReadinessBackoff',
        'com.alibaba.compileflow.workbench.server.durable.DurableActiveWorkResponseTest#reviewEffectRetainsReviewAuthorityWithoutAnAutomaticAttempt',
        'com.alibaba.compileflow.workbench.server.durable.DurableActiveWorkResponseTest#waitWithoutEventOrDeadlineOmitsBothOptionalFields',
        'com.alibaba.compileflow.workbench.server.durable.DurableActiveWorkResponseTest#waitRetainsEventAndDeadlineWhenPresent',
        'com.alibaba.compileflow.workbench.server.durable.DurableActiveWorkResponseTest#timerRetainsItsRequiredDeadline',
        'com.alibaba.compileflow.workbench.server.durable.DurableLongIdentityHttpContractTest#runControlPreservesTheLargestNativeRevision',
        'com.alibaba.compileflow.workbench.server.durable.DurableLongIdentityHttpContractTest#activeOccurrencesPreserveSequenceAndAuthorityWithoutStringifyingCounts',
        'com.alibaba.compileflow.workbench.server.durable.DurableLongIdentityHttpContractTest#timelineUsesExactSequencesAndPrimitiveMetadata',
        'com.alibaba.compileflow.workbench.server.durable.DurableLongIdentityHttpContractTest#definitionRetainsTheExactAdmissionRevisionAndNullablePolicy',
        'com.alibaba.compileflow.workbench.server.durable.DurableLongIdentityHttpContractTest#outboxUsesAnExactRevisionAndPrimitiveRunIdentity',
        'com.alibaba.compileflow.workbench.server.durable.DurableLongIdentityHttpContractTest#canonicalZeroAndLargestRevisionReachTheNativeCommandsExactly',
        'com.alibaba.compileflow.workbench.server.durable.DurableLongIdentityHttpContractTest#invalidRevisionTokensRejectBeforeAnyRunLookupOrOperatorCall',
        'com.alibaba.compileflow.workbench.server.contract.OpenApiContractTest#durableActiveWorkSchemasRequireMetadataAndOmitAbsentOptionalFields',
    }
)
KERNEL_REQUIRED_TEST_CASES = frozenset(
    {
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.observability.DurableRuntimeMetricsBinderTest#independentSourcesRemainDistinctAndDuplicateDomainIsRejected",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.observability.DurableRuntimeMetricsBinderTest#filtersCannotCollapseMetricIdentity",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.observability.DurableRuntimeMetricsBinderTest#denyingTheGaugeDoesNotHideAnExistingCounterSource",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.observability.DurableRuntimeMetricsBinderTest#commonTagsAndExplicitMetricDenialRemainSupported",
        "com.alibaba.compileflow.engine.spring.boot.autoconfigure.CompileFlowOptionalObservabilityAutoConfigurationTest#independentEngineConfigurationsUseExplicitResourceDomains",
        "com.alibaba.compileflow.engine.spring.boot.autoconfigure.CompileFlowOptionalObservabilityAutoConfigurationTest#filtersCannotCollapseEngineMetricIdentity",
        "com.alibaba.compileflow.engine.spring.boot.autoconfigure.CompileFlowOptionalObservabilityAutoConfigurationTest#denyingOneConfigurationGaugeDoesNotHideTheExistingEngine",
        "com.alibaba.compileflow.engine.spring.boot.autoconfigure.CompileFlowOptionalObservabilityAutoConfigurationTest#commonTagsAndExplicitMetricDenialRemainSupported",
        "com.alibaba.compileflow.engine.spring.boot.autoconfigure.CompileFlowOptionalObservabilityAutoConfigurationTest#globalEventMeterDoesNotReserveAnEngineDomain",
        "com.alibaba.compileflow.durable.runtime.program.DurableTypedSnapshotBoundaryTest#typedOwnershipSurvivesActionWaitResumeAndResultView(boolean)[1]",
        "com.alibaba.compileflow.durable.runtime.program.DurableTypedSnapshotBoundaryTest#typedOwnershipSurvivesActionWaitResumeAndResultView(boolean)[2]",
        "com.alibaba.compileflow.durable.runtime.program.DurableTypedSnapshotBoundaryTest#waitDescriptionCannotMutateTypedForEachItem(boolean)[1]",
        "com.alibaba.compileflow.durable.runtime.program.DurableTypedSnapshotBoundaryTest#waitDescriptionCannotMutateTypedForEachItem(boolean)[2]",
        "com.alibaba.compileflow.durable.runtime.program.DurableTypedSnapshotBoundaryTest#mutableActionInputsAndOutputsCannotChangeSiblingOrForkBaseline(boolean)[1]",
        "com.alibaba.compileflow.durable.runtime.program.DurableTypedSnapshotBoundaryTest#mutableActionInputsAndOutputsCannotChangeSiblingOrForkBaseline(boolean)[2]",
        "com.alibaba.compileflow.durable.runtime.program.DurableTypeNameDifferentialTest#businessTypeNamedMapCompilesAndRestoresAcrossBackends",
        "com.alibaba.compileflow.durable.runtime.program.DurableTypeNameDifferentialTest#sameSimpleNamesFromDifferentPackagesRemainDistinct",
        "com.alibaba.compileflow.durable.runtime.program.DurableTypeNameDifferentialTest#businessBindingNamesDoNotShadowGeneratedConditionHandling(String)[1]",
        "com.alibaba.compileflow.durable.runtime.program.DurableTypeNameDifferentialTest#businessBindingNamesDoNotShadowGeneratedConditionHandling(String)[2]",
        "com.alibaba.compileflow.durable.runtime.program.DurableTypeNameDifferentialTest#businessBindingNamesDoNotShadowGeneratedConditionHandling(String)[3]",
        "com.alibaba.compileflow.durable.runtime.program.DurableTypeNameDifferentialTest#businessBindingNamesDoNotShadowGeneratedConditionHandling(String)[4]",
        "com.alibaba.compileflow.durable.runtime.program.DurableTypeNameDifferentialTest#businessBindingNamesDoNotShadowGeneratedConditionHandling(String)[5]",
        "com.alibaba.compileflow.durable.runtime.program.DurableTypeNameDifferentialTest#businessBindingNamesDoNotShadowGeneratedConditionHandling(String)[6]",
        "com.alibaba.compileflow.durable.runtime.program.AbsoluteWaitDifferentialTest#waitFormsShareCurrentCanonicalFormatAndHaveDistinctDigests",
        "com.alibaba.compileflow.durable.runtime.program.AbsoluteWaitDifferentialTest#noneAfterAndAbsoluteFormsAgreeAcrossBackends(Format)[1]",
        "com.alibaba.compileflow.durable.runtime.program.AbsoluteWaitDifferentialTest#noneAfterAndAbsoluteFormsAgreeAcrossBackends(Format)[2]",
        "com.alibaba.compileflow.durable.runtime.program.AbsoluteWaitDifferentialTest#noneAfterAndAbsoluteFormsAgreeAcrossBackends(Format)[3]",
        "com.alibaba.compileflow.durable.runtime.program.ConcurrentWaitWriteCapacityTest#acceptedWaitPayloadAndOutcomeRecoverAndJoinBeyond256Writes(boolean)[1]",
        "com.alibaba.compileflow.durable.runtime.program.ConcurrentWaitWriteCapacityTest#acceptedWaitPayloadAndOutcomeRecoverAndJoinBeyond256Writes(boolean)[2]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#completionAndTimeoutPersistWithBusinessValuesBeforeBudgetYieldAndReachOrdinaryAction(Format)[1]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#completionAndTimeoutPersistWithBusinessValuesBeforeBudgetYieldAndReachOrdinaryAction(Format)[2]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#completionAndTimeoutPersistWithBusinessValuesBeforeBudgetYieldAndReachOrdinaryAction(Format)[3]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#payloadFreeWaitCannotWriteAnyProcessVariableIncludingOtherWaitTargets",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#completedWaitRequiresAuthorityTimeAndClosedTypedBusinessPayload(Format)[1]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#completedWaitRequiresAuthorityTimeAndClosedTypedBusinessPayload(Format)[2]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#completedWaitRequiresAuthorityTimeAndClosedTypedBusinessPayload(Format)[3]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#outcomeVariableRequiresDeclaredVisibleExactType(Format)[1]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#outcomeVariableRequiresDeclaredVisibleExactType(Format)[2]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#outcomeVariableRequiresDeclaredVisibleExactType(Format)[3]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#outcomeVariablesUseOrdinaryVariableRolesAndEmptyDefaultsAndOverwriteInitialValues(Format)[1]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#outcomeVariablesUseOrdinaryVariableRolesAndEmptyDefaultsAndOverwriteInitialValues(Format)[2]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#outcomeVariablesUseOrdinaryVariableRolesAndEmptyDefaultsAndOverwriteInitialValues(Format)[3]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#ordinaryActionCanOverwriteAResolvedOutcomeVariable(Format)[1]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#ordinaryActionCanOverwriteAResolvedOutcomeVariable(Format)[2]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#ordinaryActionCanOverwriteAResolvedOutcomeVariable(Format)[3]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#concurrentWaitOutcomeWritersAreRejectedBeforeRuntimePreparation(Format)[1]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#concurrentWaitOutcomeWritersAreRejectedBeforeRuntimePreparation(Format)[2]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#concurrentWaitOutcomeWritersAreRejectedBeforeRuntimePreparation(Format)[3]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#distinctConcurrentWaitOutcomesSurviveBothArrivalOrdersAndBackends(Format)[1]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#distinctConcurrentWaitOutcomesSurviveBothArrivalOrdersAndBackends(Format)[2]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#distinctConcurrentWaitOutcomesSurviveBothArrivalOrdersAndBackends(Format)[3]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#inclusiveDefaultAndConditionalWaitMayShareOneOutcomeVariable(Format)[1]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#inclusiveDefaultAndConditionalWaitMayShareOneOutcomeVariable(Format)[2]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#inclusiveDefaultAndConditionalWaitMayShareOneOutcomeVariable(Format)[3]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#externalPayloadCannotReachConcurrentOutcomeVariables(Format)[1]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#externalPayloadCannotReachConcurrentOutcomeVariables(Format)[2]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#externalPayloadCannotReachConcurrentOutcomeVariables(Format)[3]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#effectOutcomeValuesSurviveBudgetRestartAndFreezeAsOrdinaryInputs(Format)[1]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#effectOutcomeValuesSurviveBudgetRestartAndFreezeAsOrdinaryInputs(Format)[2]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#effectOutcomeValuesSurviveBudgetRestartAndFreezeAsOrdinaryInputs(Format)[3]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#repeatedWaitEffectsFreezeEachResolvedOutcomeAcrossFreshRuntimes",
        "com.alibaba.compileflow.durable.runtime.worker.DurableEffectWorkerTest#frozenWaitOutcomeInputSurvivesEffectRetries",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#timerCatchCannotDeclareWaitOutcome",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#emptyCompletionAndBusinessRejectionRemainCompleted(Format)[1]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#emptyCompletionAndBusinessRejectionRemainCompleted(Format)[2]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#emptyCompletionAndBusinessRejectionRemainCompleted(Format)[3]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#unboundWaitOutcomesContinueWithoutChangingBusinessValues(Format)[1]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#unboundWaitOutcomesContinueWithoutChangingBusinessValues(Format)[2]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#unboundWaitOutcomesContinueWithoutChangingBusinessValues(Format)[3]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#timedWaitWithBusinessOutputMayIntentionallyUsePreviousValueAsFallback(Format)[1]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#timedWaitWithBusinessOutputMayIntentionallyUsePreviousValueAsFallback(Format)[2]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#timedWaitWithBusinessOutputMayIntentionallyUsePreviousValueAsFallback(Format)[3]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#returnOutcomeVariableIsProjectedWithoutCopyAction(Format)[1]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#returnOutcomeVariableIsProjectedWithoutCopyAction(Format)[2]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#returnOutcomeVariableIsProjectedWithoutCopyAction(Format)[3]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#exclusiveGatewayDistinguishesTimeoutFromBusinessDecision(Format)[1]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#exclusiveGatewayDistinguishesTimeoutFromBusinessDecision(Format)[2]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#exclusiveGatewayDistinguishesTimeoutFromBusinessDecision(Format)[3]",
        "com.alibaba.compileflow.durable.runtime.program.WaitOutcomeDifferentialTest#repeatedWaitOverwritesOutcomeWhilePreservingBusinessValuesOnTimeout",
        "com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#committedWaitOutcomeSurvivesWorkerRecovery",
        "com.alibaba.compileflow.engine.core.runtime.ProcessRuntimeEligibilityCheckerTest#rejectsWaitOutputsAndNativeProjectionsOutsideDurableExecution",
        "com.alibaba.compileflow.durable.api.DurableApiShapeTest#keepsSupportedTypesExplicitlyAllowlisted",
        "com.alibaba.compileflow.durable.api.DurableApiContractTest#aliasRoutingOptionsContainOnlyBoundedAdmissionInputs",
        "com.alibaba.compileflow.durable.api.DurableApiContractTest#engineApiUsesExplicitAdmissionInputs",
        "com.alibaba.compileflow.durable.api.DurableApiContractTest#runLifecycleAndControlAreIndependentAxes",
        "com.alibaba.compileflow.durable.api.DurableApiContractTest#waitTokenStringRepresentationNeverExposesTheBearerCapability",
        "com.alibaba.compileflow.durable.api.run.ProcessRunResultTest#succeededResultPreservesTypedValuesAndOwnsItsOuterMap",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#enumValuesUseNamesAcrossTypedRecovery",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#resultViewPreservesAllDeclaredFieldsWithinTheCodecBudget",
        "com.alibaba.compileflow.durable.spi.wait.DurableWaitDescriptionProviderTest#defaultsProvideNoApplicationWaitAttributes",
        "com.alibaba.compileflow.durable.spi.outbox.DurableOutboxSinkTest#outboundEventOwnsAnImmutableLogicalPayloadAndRedactsIt",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#roundTripsDeclaredVariablesAndDefinitionTypedScopeState",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#startPreservesOmittedFieldsAndExplicitNullAsDifferentInputs",
        "com.alibaba.compileflow.durable.runtime.codec.DurableStateContractTest#startRejectsInternalAndReturnVariablesOnEncodeAndRecovery",
        "com.alibaba.compileflow.durable.runtime.codec.DurableStateContractTest#materializedStateRejectsMissingFieldsInsteadOfInventingNulls",
        "com.alibaba.compileflow.durable.runtime.codec.DurableStateContractTest#concurrentWriteNamesRecoverAtTheProcessStateBoundary",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#rejectsAmbiguousOrHostileJson",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#effectOutputRejectsIllTypedProcessStateBeforeCommitAndOnRecovery",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#processCallLiteralsUseTheExactChildParameterType",
        "com.alibaba.compileflow.durable.runtime.codec.DurableOutputContractTest#processResultRequiresAllAndOnlyDeclaredReturnFields",
        "com.alibaba.compileflow.durable.runtime.codec.DurableOutputContractTest#replayableOutputCanUpdateOnlyItsDeclaredStateTarget",
        "com.alibaba.compileflow.durable.runtime.codec.DurableOutputContractTest#processResultRejectsUndeclaredOrIllTypedValuesBeforeCommit",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#processResultCanonicalizesMapsInsideConcreteProcessValues",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#processResultRejectsNumericCoercionInsideDeclaredContainers",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#processResultRejectsWrongValuesInsideNestedContainers",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#rejectsLossyPojoMaterializationBeforeAnyValueIsPersisted",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#ordinaryPojoAndRecordValuesRemainStableAcrossRepeatedRecovery",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#canonicalProcessResultRejectsUnknownSubtypeFieldsInRootAndContainers",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#canonicalProcessResultPreservesFloatingPointEncodingAndPrecision",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#signedZeroSurvivesEffectPayloadRecovery",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#signedZeroSurvivesProcessResultsAndContinuationRecovery",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#signedZeroSurvivesContainersAndPojoProperties",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#preservesFiniteDecimalsOutsideTheDoubleRange",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#rejectsNonStandardJsonNodesAndEmbeddedObjectsBeforePersistence",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#rejectsNonStandardBigNumberValuesInsideStandardNodes",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#acceptsCustomSerializationThatProducesStandardNodes",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#acceptsPojoByteArraysAndStandardBinaryNodes",
        "com.alibaba.compileflow.durable.runtime.codec.DurableJsonRequestReaderTest#bindsMixedInputFromRawTokensUsingTheDeclaredTypes",
        "com.alibaba.compileflow.durable.runtime.codec.DurableJsonRequestReaderTest#bindsEffectResultAgainstTheActualOutputType",
        "com.alibaba.compileflow.durable.runtime.codec.DurableJsonRequestReaderTest#preservesFloatAndDoubleZeroWhileAllowingIeeeUnderflow",
        "com.alibaba.compileflow.durable.runtime.codec.DurableJsonRequestReaderTest#rejectsDuplicatesMalformedEnvelopesAndTrailingContent",
        "com.alibaba.compileflow.durable.runtime.codec.DurableJsonRequestReaderTest#validatesEmptyEffectResultsWithoutAnyDefinition",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#aliasRetryKeepsOriginalSelectionAfterDeletionAndNormalizesDefaultRouting",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#classpathRetryUsesItsNormalizedOriginalSelectorAfterTheResourceDisappears(Path)",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#concurrentWinnerOverridesFailedCurrentResolutionAndUnknownCommitIsReadFresh",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#corruptCreationEvidenceAndWrongStoredIdentityNeverBecomeIntentConflicts",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#preparedRunsWithoutCreationEvidenceRejectOrdinaryStartRetry",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#existingRunDistinguishesAbsentNullChangedAndIllTypedInputsUnderItsFirstSchema",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#inlineRetryRequiresTheExactOriginalDefinitionDigest",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#missingFirstInputCodecIsAnExplicitVerificationFailure",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#oneCanonicalInputSnapshotFeedsBothCreationIdentityAndInitialContinuation",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#ordinaryRetryUsesTheFirstBindingAfterTheVersionSourceAndEnginePolicyChange",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#retryLoadsOnlyTheFirstInputSchemaIncludingForJsonRequests",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#runBoundWaitPreservesTypedValidationAndEngineLifecycle",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#runBoundWaitRejectsForeignTokenBeforeLoadingItsSerializerOrMutatingStore",
        "com.alibaba.compileflow.durable.runtime.DurableJsonCommandsTest#aliasJsonBindsTheSingleSelectedVersionAndRetainsAdmissionFacts",
        "com.alibaba.compileflow.durable.runtime.DurableJsonCommandsTest#duplicateJsonRunIsRejectedBeforeAliasLookupOrBusinessBinding",
        "com.alibaba.compileflow.durable.runtime.DurableJsonCommandsTest#jsonAliasUsesRunIdAsTheDefaultRoutingKey",
        "com.alibaba.compileflow.durable.runtime.DurableJsonCommandsTest#effectJsonUsesTheChildOccurrenceContractAndPreservesTheReviewFence",
        "com.alibaba.compileflow.durable.runtime.DurableJsonCommandsTest#inlineJsonPreservesNumbersAndRejectsInvalidValuesBeforeRunSubmission",
        "com.alibaba.compileflow.durable.runtime.DurableJsonCommandsTest#nonSuccessJsonResolutionRejectsResultWithoutLookingUpAnEffect",
        "com.alibaba.compileflow.durable.runtime.DurableJsonCommandsTest#jsonCompositionCannotBypassCustomEngineOrItsLifecycle",
        "com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactoryTest#borrowedViewsRemainStableAndCloseWithTheirOwner",
        "com.alibaba.compileflow.durable.runtime.DurableProcessEngineFactoryTest#interruptedCloseStillDrainsAdmittedQueries",
        "com.alibaba.compileflow.durable.runtime.kernel.FrontierExecutionOperationsTest#structuralSnapshotsPreserveTypedRuntimeOwnedValues",
        "com.alibaba.compileflow.durable.runtime.kernel.FrontierExecutionOperationsTest#explicitTypedUpdatesRejectUndeclaredWritesBeforeChangingState",
        "com.alibaba.compileflow.durable.runtime.kernel.FrontierExecutionOperationsTest#iterationFramesOwnStructuralSlotsWithoutChangingTypedValues",
        "com.alibaba.compileflow.durable.runtime.kernel.FrontierExecutionOperationsTest#untypedWaitAttributesStillOwnADeepContainerSnapshot",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#rejectsRuntimeTypeMismatchAndSnapshotLimitOverflow",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#rejectsSixtyFiveLevelTypedGraphsDuringEncodingAndRecovery",
        "com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#rejectsSharedContainerExpansionAtTheCodecTokenBoundary",
        "com.alibaba.compileflow.durable.runtime.kernel.FrontierExecutionOperationsTest#effectRequestOwnsTheDurableInputSnapshot",
        "com.alibaba.compileflow.durable.runtime.kernel.ConcurrentFrontierOperationsTest#forkAndJoinUseStableIdentitySnapshotIsolationAndDisjointWriteMerge",
        "com.alibaba.compileflow.durable.runtime.kernel.ConcurrentFrontierOperationsTest#branchCannotParkAtAJoinOutsideItsDeclaredConvergence",
        "com.alibaba.compileflow.durable.runtime.kernel.ConcurrentFrontierOperationsTest#joinFailsClosedWhenTwoBranchesWriteTheSameProcessVariable",
        "com.alibaba.compileflow.durable.runtime.kernel.ConcurrentFrontierOperationsTest#nestedJoinRestoresItsParentFrontierAndPropagatesExactWritesToTheOuterJoin",
        "com.alibaba.compileflow.durable.runtime.machine.DurableSemanticContractTest#semanticPlanAndResumeCoordinatesAreStableWithoutProgramIdentity",
        "com.alibaba.compileflow.durable.runtime.machine.DurableSemanticContractTest#expressionAllowlistRejectsCallsAndMutation",
        "com.alibaba.compileflow.durable.runtime.program.TbbpmDurableConcurrentGatewayTest#parallelWaitsResolveIndependentlyAndMergeDisjointStateInArrivalOrder",
        "com.alibaba.compileflow.durable.runtime.program.TbbpmDurableConcurrentGatewayTest#inclusiveForksEveryMatchingBranchAndUsesDefaultOnlyWhenNoneMatch",
        "com.alibaba.compileflow.durable.runtime.program.TbbpmDurableConcurrentGatewayTest#concurrentWaitResultsWritingTheSameVariableFailBeforeRuntimePreparation",
        "com.alibaba.compileflow.durable.runtime.program.TbbpmDurableConcurrentGatewayTest#persistedFrontierQueuePreventsALongBranchFromStarvingItsSibling",
        "com.alibaba.compileflow.durable.runtime.program.TbbpmDurableConcurrentGatewayTest#nestedConcurrentJoinPropagatesWritesToItsOuterBranch",
        "com.alibaba.compileflow.durable.runtime.program.TbbpmDurableConcurrentGatewayTest#concurrentBranchesMayConvergeDirectlyAtTheProcessEnd",
        "com.alibaba.compileflow.durable.runtime.program.TbbpmProcessDurableDifferentialTest#sequenceProducesTheSameProcessOutput",
        "com.alibaba.compileflow.durable.runtime.program.TbbpmProcessDurableDifferentialTest#forEachUsesTheSameSnapshotBindingsAndIterationOrder",
        "com.alibaba.compileflow.durable.runtime.program.TbbpmProcessDurableDifferentialTest#processDefaultsApplyOnlyWhenTheCallerOmittedTheVariable",
        "com.alibaba.compileflow.durable.runtime.program.TbbpmProcessDurableDifferentialTest#parallelMergesTheSameDisjointBranchWrites",
        "com.alibaba.compileflow.durable.runtime.program.TbbpmProcessDurableDifferentialTest#inclusiveUsesTheSameSelectedSetAndDefaultLaw",
        "com.alibaba.compileflow.durable.runtime.program.TbbpmProcessDurableDifferentialTest#nestedParallelScopesProduceTheSameDeterministicMerge",
        "com.alibaba.compileflow.durable.runtime.program.TbbpmDurableEffectActionCompilerTest#businessTaskActionBecomesAnEffectBoundaryWithoutASecondTargetIdentity",
        "com.alibaba.compileflow.durable.runtime.program.TbbpmDurableEffectActionCompilerTest#mutableProcessValuesAreDetachedBeforeApplicationCodeRuns",
        "com.alibaba.compileflow.durable.runtime.program.TbbpmDurableEffectActionCompilerTest#waitDescriptionReceivesDetachedState",
        "com.alibaba.compileflow.durable.runtime.program.TbbpmDurableScriptTaskTest#arbitraryScriptLanguageUsesTheSameProgramPath",
        "com.alibaba.compileflow.durable.runtime.program.TbbpmDurableScriptTaskTest#providerIdentityIsRuntimeOnly",
        "com.alibaba.compileflow.durable.runtime.program.TbbpmDurableSemanticCheckpointTest#loopWaitRecoversOnlyFromProcessSemanticCoordinates",
        "com.alibaba.compileflow.durable.runtime.program.DurableBpmnProfileCoverageTest#operationLoopsPreserveResultsAcrossEveryBudgetAndRecovery(boolean, int)[1]",
        "com.alibaba.compileflow.durable.runtime.program.DurableBpmnProfileCoverageTest#operationLoopsPreserveResultsAcrossEveryBudgetAndRecovery(boolean, int)[2]",
        "com.alibaba.compileflow.durable.runtime.program.DurableBpmnProfileCoverageTest#operationLoopsPreserveResultsAcrossEveryBudgetAndRecovery(boolean, int)[3]",
        "com.alibaba.compileflow.durable.runtime.program.DurableBpmnProfileCoverageTest#operationLoopsPreserveResultsAcrossEveryBudgetAndRecovery(boolean, int)[4]",
        "com.alibaba.compileflow.durable.runtime.program.DurableBpmnProfileCoverageTest#operationLoopsPreserveResultsAcrossEveryBudgetAndRecovery(boolean, int)[5]",
        "com.alibaba.compileflow.durable.runtime.program.DurableBpmnProfileCoverageTest#operationLoopsPreserveResultsAcrossEveryBudgetAndRecovery(boolean, int)[6]",
        "com.alibaba.compileflow.durable.runtime.program.DurableBpmnProfileCoverageTest#operationLoopsPreserveResultsAcrossEveryBudgetAndRecovery(boolean, int)[7]",
        "com.alibaba.compileflow.durable.runtime.program.DurableBpmnProfileCoverageTest#operationLoopsPreserveResultsAcrossEveryBudgetAndRecovery(boolean, int)[8]",
        "com.alibaba.compileflow.durable.runtime.process.InMemoryDurableProcessRuntimeCacheTest#evictsLeastRecentlyUsedDisposableRuntimeAtTheBound",
        "com.alibaba.compileflow.durable.runtime.worker.DurableOnDemandRuntimeTest#evictionWhilePreparingDoesNotInvalidateTheAdmittedRuntime",
        "com.alibaba.compileflow.durable.runtime.worker.DurableOnDemandRuntimeTest#slowCompilationDoesNotDelayMaintenanceOrHeartbeatAndLostLeaseDoesNotExecute",
        "com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#pinsEveryCalledProcessForTheTurnWhenTheSharedCacheIsSmallerThanTheCallGraph",
        "com.alibaba.compileflow.durable.runtime.worker.DurableEffectWorkerTest#lostLeaseAfterStructuralPreparationNeverInvokesBusinessCode",
        "com.alibaba.compileflow.durable.runtime.worker.DurableLeaseRenewerTest#heartbeatsAllThreeKindsOfApplicationWork",
        "com.alibaba.compileflow.durable.runtime.worker.DurableLeaseRenewerTest#slowRunRenewalCannotStarveEffectOrOutboxRenewal",
        "com.alibaba.compileflow.durable.runtime.worker.DurableLeaseRenewerTest#retriesAfterTransientStoreFailure",
        "com.alibaba.compileflow.durable.runtime.worker.DurableLeaseRenewerTest#oneFailedChunkCannotStarveLaterAuthorities",
        "com.alibaba.compileflow.durable.runtime.worker.DurableLeaseRenewerTest#persistentRenewalFaultsDegradeAndSuccessfulCycleRecovers",
        "com.alibaba.compileflow.durable.runtime.worker.DurableLeaseRenewerTest#stalledRenewalCycleBecomesDegradedBeforeLeaseExpiry",
        "com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#completedTurnCommitsResultAndReportsStaleCompletionAsLeaseLoss",
        "com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#waitCommitContainsOnlyDigestInAuthorityAndRawTokenInOutboxPayload",
        "com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#committedWaitFactResumesFromExactSemanticCheckpoint",
        "com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#processCallPushesAnExactChildFrameInTheSameRun",
        "com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#processCallAndChildShareOneTurnBudget",
        "com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#preservesAChildReturnWhenItExhaustsTheTurnBudget",
        "com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#cancellationCacheEvictionAndFaultUseDistinctFencedTransitions",
        "com.alibaba.compileflow.durable.runtime.DurableEffectPreparationTest#opaqueJavaSignaturesAreRejectedForEffectsBeforeStoreAdmission(ProcessRuntimeMode)[1]",
        "com.alibaba.compileflow.durable.runtime.DurableEffectPreparationTest#opaqueJavaSignaturesAreRejectedForEffectsBeforeStoreAdmission(ProcessRuntimeMode)[2]",
        "com.alibaba.compileflow.durable.runtime.worker.DurableEffectWorkerTest#anyPostInvocationFailureBecomesUnknown",
        "com.alibaba.compileflow.durable.runtime.worker.DurableEffectWorkerTest#nullBoxedReturnForPrimitiveDeclarationRequiresReviewWithoutRedispatch",
        "com.alibaba.compileflow.durable.runtime.worker.DurableEffectWorkerTest#outputEncodingFailureAfterACompletedInvocationRequiresReview",
        "com.alibaba.compileflow.durable.runtime.worker.DurableEffectWorkerTest#completionRetryReusesFixedBytesAndInvokesBusinessCodeOnce",
        "com.alibaba.compileflow.durable.runtime.worker.DurableEffectWorkerTest#reconcileEvidenceMapsToCompletionRedispatchOrContinuedUnknown",
        "com.alibaba.compileflow.durable.runtime.worker.DurableEffectWorkerTest#recoveryDeadlineAndAttemptLimitFailClosedToReview",
        "com.alibaba.compileflow.durable.runtime.worker.DurableEffectWorkerTest#rejectedResultEvidenceIsObservedSeparatelyFromLeaseLoss",
        "com.alibaba.compileflow.durable.runtime.worker.DurableOutboxPublisherTest#deliveryFailureRetriesBeforeLimitAndAbandonsAtLimit",
        "com.alibaba.compileflow.durable.runtime.worker.DurableOutboxPublisherTest#acceptedDeliveryWithLostCompletionReplaysTheSameLogicalEvent",
        "com.alibaba.compileflow.durable.runtime.worker.DurableOutboxPublisherTest#staleCompletionIsObservedAsLeaseLossInsteadOfSuccess",
        "com.alibaba.compileflow.durable.runtime.AliasAdmissionTest#admitsCommittedAliasOnceToAnAuthorizedExactTarget",
        "com.alibaba.compileflow.durable.runtime.service.DefaultDurableOperatorServiceTest#effectResolutionRejectsMismatchedTargetBeforeMutation",
        "com.alibaba.compileflow.durable.runtime.service.DefaultDurableOperatorServiceTest#timelineContinuationRejectsStoreSnapshotDrift",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#exactVersionStartBypassesAliasAdmission",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#aliasStartResolvesOnceAndPersistsOnlyTheSelectedVersion",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#laterAliasChangeCannotChangeAnExistingRunVersion",
        "com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManagerTest#recoveryUsesStoredSemanticsWithoutConsultingTheAdmissionSource",
        "com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManagerTest#admissionPersistsDistinctCallSitesWhilePreparingSharedMembersOnce",
        "com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManagerTest#admissionRejectsMappingsOutsideTheExactChildContract",
        "com.alibaba.compileflow.durable.runtime.process.DurableProcessRuntimeManagerTest#exactVersionCallsFreezeMixedModelRecoveryClosureAtEveryEdge",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#startRejectsReturnInnerAndUndeclaredVariablesBeforeStoreMutation",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#startRejectsMismatchedStoreIdentity",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#completeWaitValidatesTypedProcessStateBeforeStoreMutation",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#completeWaitCanonicalizesPojoMapPropertiesBeforeStoreMutation",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#completeWaitRejectsWrongContainerValueTypesBeforeStoreMutation",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#getRunResultDistinguishesMissingActiveAndSucceededRuns",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#committedResultUsesItsAtomicDefinitionSnapshotAfterRetentionDeletesTheDefinition",
        "com.alibaba.compileflow.durable.runtime.DefaultDurableProcessEngineTest#completedResultCanBeReadWithoutItsScriptExecutionCapability",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.DeployDurableAdaptersTest#aliasStateIsMappedOnlyForNewRunAdmission",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.DeployDurableAdaptersTest#exactTbbpmArtifactIsVerifiedBeforeCrossingTheBoundary",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.DeployDurableAdaptersTest#modelTypeIsPreservedAndDigestMismatchFailsClosed",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.DeployDurableAdaptersTest#mismatchedSourceIdentitiesFailClosed",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.CompileFlowDurableOptionalObservabilityAutoConfigurationTest#composesDeployThroughTheTwoNarrowAdmissionAdapters",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.CompileFlowDurableOptionalObservabilityAutoConfigurationTest#startsWithoutOptionalDeployLibrary",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.postgres.DurablePostgresSchemaInitializerTest#rejectsPendingMigrationWhenDdlIsExternallyManaged",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.mysql.DurableMySqlSchemaInitializerTest#rejectsPendingMigrationWhenDdlIsExternallyManaged",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.observability.DurableHealthIndicatorTest#persistentLeaseRenewalFaultIsDegradedWithoutLeakingFailureDetails",
        "com.alibaba.compileflow.durable.runtime.worker.DurableEffectCapacityTest#saturatedDispatchKeepsEveryRecoveryModeAvailable(Mode)[1]",
        "com.alibaba.compileflow.durable.runtime.worker.DurableEffectCapacityTest#saturatedDispatchKeepsEveryRecoveryModeAvailable(Mode)[2]",
        "com.alibaba.compileflow.durable.runtime.worker.DurableEffectCapacityTest#saturatedDispatchKeepsEveryRecoveryModeAvailable(Mode)[3]",
        "com.alibaba.compileflow.durable.runtime.worker.DurableEffectCapacityTest#idleDispatchCapacityCannotBeBorrowedByBlockedRecovery",
        "com.alibaba.compileflow.durable.runtime.worker.DurableEffectCapacityTest#bothEffectLanesKeepHardLimitsAndLeasesUntilActualStop",
        "com.alibaba.compileflow.durable.runtime.worker.DurableEffectWorkerTest#claimsOnlyTheRequestedOperationWithoutFallback",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.properties.CompileFlowDurablePropertiesTest#validatesEachIndependentEffectCapacity",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.CompileFlowDurablePropertiesBindingTest#rejectsUnknownWorkerPropertiesRegardlessOfRuntimeEnablement(boolean)[1]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.CompileFlowDurablePropertiesBindingTest#rejectsUnknownWorkerPropertiesRegardlessOfRuntimeEnablement(boolean)[2]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.CompileFlowDurableOptionalObservabilityAutoConfigurationTest#assemblesAndReportsIndependentEffectCapacity(boolean)[1]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.CompileFlowDurableOptionalObservabilityAutoConfigurationTest#assemblesAndReportsIndependentEffectCapacity(boolean)[2]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.observability.DurableHealthIndicatorTest#effectSaturationRemainsVisibleWithoutDeclaringAMachineryFault",
        "com.alibaba.compileflow.durable.runtime.worker.DurableWorkerCoordinatorTest#recoveryFaultsAreReportedInTheirOwnLane",
        "com.alibaba.compileflow.durable.runtime.worker.DurableWorkerCoordinatorTest#gracefulStopDrainsInFlightWorkWithoutInterruptingIt",
        "com.alibaba.compileflow.durable.runtime.worker.DurableWorkerCoordinatorTest#spareCapacityKeepsPollingWhileAnEarlierBusinessCallRemainsBlocked",
        "com.alibaba.compileflow.durable.runtime.DurableDeferredCloseTest#resourcesSurviveTimedOutCloseUntilNonCooperativeWorkerActuallyExits",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.postgres.DurablePostgresPhysicalSchemaTest#currentSchemaPassesMigrationAndReadOnlyValidation",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.postgres.DurablePostgresPhysicalSchemaTest#missingTableFailsEvenWithIntactFlywayHistory(String)[1]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.postgres.DurablePostgresPhysicalSchemaTest#missingTableFailsEvenWithIntactFlywayHistory(String)[2]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.postgres.DurablePostgresPhysicalSchemaTest#missingTableFailsEvenWithIntactFlywayHistory(String)[3]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.postgres.DurablePostgresPhysicalSchemaTest#missingTableFailsEvenWithIntactFlywayHistory(String)[4]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.postgres.DurablePostgresPhysicalSchemaTest#missingTableFailsEvenWithIntactFlywayHistory(String)[5]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.postgres.DurablePostgresPhysicalSchemaTest#missingTableFailsEvenWithIntactFlywayHistory(String)[6]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.postgres.DurablePostgresPhysicalSchemaTest#missingTableFailsEvenWithIntactFlywayHistory(String)[7]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.mysql.DurableMySqlPhysicalSchemaTest#currentSchemaPassesMigrationAndReadOnlyValidation",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.mysql.DurableMySqlPhysicalSchemaTest#missingTableFailsEvenWithIntactFlywayHistory(String)[1]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.mysql.DurableMySqlPhysicalSchemaTest#missingTableFailsEvenWithIntactFlywayHistory(String)[2]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.mysql.DurableMySqlPhysicalSchemaTest#missingTableFailsEvenWithIntactFlywayHistory(String)[3]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.mysql.DurableMySqlPhysicalSchemaTest#missingTableFailsEvenWithIntactFlywayHistory(String)[4]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.mysql.DurableMySqlPhysicalSchemaTest#missingTableFailsEvenWithIntactFlywayHistory(String)[5]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.mysql.DurableMySqlPhysicalSchemaTest#missingTableFailsEvenWithIntactFlywayHistory(String)[6]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.mysql.DurableMySqlPhysicalSchemaTest#missingTableFailsEvenWithIntactFlywayHistory(String)[7]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.mysql.DurableMySqlPhysicalSchemaTest#runtimeWithoutDdlPrivilegesValidatesTriggersThroughTheMigrationDefiner",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.postgres.DurablePostgresSpringLifecycleTest#coldStartUsesEveryEffectSlotBeforeAnyBusinessCallCompletes",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.postgres.DurablePostgresSpringLifecycleTest#contextCloseRetainsThePoolUntilTheEffectPhysicallyExits(boolean)[1]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.postgres.DurablePostgresSpringLifecycleTest#contextCloseRetainsThePoolUntilTheEffectPhysicallyExits(boolean)[2]",
        "com.alibaba.compileflow.durable.spring.boot.autoconfigure.postgres.DurablePostgresSpringLifecycleTest#losingTheHostPoolBeforeEffectExitLeavesRecoverableUncertainty",
        "com.alibaba.compileflow.durable.testkit.DurableTestCompilationTest#keepsDebugArtifactExportDisabledByDefault",
    }
) | FRONTEND_REQUIRED_TEST_CASES | WORKBENCH_REQUIRED_TEST_CASES
KERNEL_REQUIRED_TEST_CASES |= frozenset({
    'com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#boundedTerminationValidatesRetainedContinuationBeforeSealing',
    'com.alibaba.compileflow.durable.runtime.worker.DurableWorkerClaimAdmissionTest#slowFirstDeliveryFillsOnlyReservedSlotsAndStopDrainsTrackedLeases(int)[1]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableWorkerClaimAdmissionTest#slowFirstDeliveryFillsOnlyReservedSlotsAndStopDrainsTrackedLeases(int)[2]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableOnDemandRuntimeTest#capacityPlusOneCompletesEveryRunAndIdleCatalogNeverCompiles(int, int, boolean)[1]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableOnDemandRuntimeTest#capacityPlusOneCompletesEveryRunAndIdleCatalogNeverCompiles(int, int, boolean)[2]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableOnDemandRuntimeTest#capacityPlusOneCompletesEveryRunAndIdleCatalogNeverCompiles(int, int, boolean)[3]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableEffectWorkerTest#returnedResultUsesOriginalEvidencePathAfterInvocationLosesLease',
    'com.alibaba.compileflow.durable.runtime.codec.RunContinuationCodecTest#classifiesInvalidInvocationAndCallSiteIdentitiesAsStructuralFaults',
    'com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#classifiesPersistedCoordinatesAndJsonSyntaxAsStructuralFaults',
    'com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#classifiesPersistedForeachPositionOutsideItsSnapshotAsStructural',
    'com.alibaba.compileflow.durable.runtime.codec.DurableValueSerializerTest#applicationContainerMaterializationIsNotStructuralValidation',
    'com.alibaba.compileflow.durable.runtime.program.DurableTurnProgressConformanceTest#recoveredQueueServicesShortBranchesAndTheirResultsBesideALongBranch(int)[1]',
    'com.alibaba.compileflow.durable.runtime.program.DurableTurnProgressConformanceTest#recoveredQueueServicesShortBranchesAndTheirResultsBesideALongBranch(int)[2]',
    'com.alibaba.compileflow.durable.runtime.program.DurableTurnProgressConformanceTest#recoveredQueueServicesShortBranchesAndTheirResultsBesideALongBranch(int)[3]',
    'com.alibaba.compileflow.durable.runtime.program.DurableTurnProgressConformanceTest#recoveredRollingWindowPreservesAllResultsAtSupportedCapacities(int, int)[1]',
    'com.alibaba.compileflow.durable.runtime.program.DurableTurnProgressConformanceTest#recoveredRollingWindowPreservesAllResultsAtSupportedCapacities(int, int)[2]',
    'com.alibaba.compileflow.durable.runtime.program.DurableTurnProgressConformanceTest#recoveredRollingWindowPreservesAllResultsAtSupportedCapacities(int, int)[3]',
    'com.alibaba.compileflow.durable.runtime.program.DurableTurnProgressConformanceTest#recoveredRollingWindowPreservesAllResultsAtSupportedCapacities(int, int)[4]',
    'com.alibaba.compileflow.durable.runtime.program.DurableTurnProgressConformanceTest#recoveredRollingWindowPreservesAllResultsAtSupportedCapacities(int, int)[5]',
    'com.alibaba.compileflow.durable.runtime.program.DurableTurnProgressConformanceTest#recoveredRollingWindowPreservesAllResultsAtSupportedCapacities(int, int)[6]',
    'com.alibaba.compileflow.durable.runtime.program.DurableTurnProgressConformanceTest#recoveredRollingWindowPreservesAllResultsAtSupportedCapacities(int, int)[7]',
    'com.alibaba.compileflow.durable.runtime.program.DurableTurnProgressConformanceTest#recoveredRollingWindowPreservesAllResultsAtSupportedCapacities(int, int)[8]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#lostClaimCannotParkAndTerminationDoesNotDecodeCorruptState',
    'com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#userCallbackAndTemporaryStoreFailuresDoNotParkTheRun',
    'com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#definitivePublicationRejectionParksWithoutAcceptingTheProposedTurn(RunRetryCode)[1]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#definitivePublicationRejectionParksWithoutAcceptingTheProposedTurn(RunRetryCode)[2]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#callbackCannotClassifyItsOwnFailureAsStoreRejection(ProcessRuntimeMode)[1]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#callbackCannotClassifyItsOwnFailureAsStoreRejection(ProcessRuntimeMode)[2]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableTurnContinuationIntegrityTest#persistedCoordinateAndJsonCorruptionParkAtTheRealWorkerDecodeBoundary',
    'com.alibaba.compileflow.durable.runtime.worker.DurableTurnContinuationIntegrityTest#rejectsAContinuationBelongingToAnotherRootProcess(boolean)[1]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableTurnContinuationIntegrityTest#rejectsAContinuationBelongingToAnotherRootProcess(boolean)[2]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableTurnContinuationIntegrityTest#missingActiveChildParksAtWorkerDecodeBeforeExecutionOrBoundedTermination(boolean)[1]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableTurnContinuationIntegrityTest#missingActiveChildParksAtWorkerDecodeBeforeExecutionOrBoundedTermination(boolean)[2]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableConcurrentParentIntegrityTest#rejectsAConcurrentParentBesideItsChildrenOrNestedDescendants(boolean)[1]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableConcurrentParentIntegrityTest#rejectsAConcurrentParentBesideItsChildrenOrNestedDescendants(boolean)[2]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableConcurrentParentIntegrityTest#corruptPersistedParentParksBeforeBusinessExecutionOrBoundedTermination(ProcessRuntimeMode, boolean)[1]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableConcurrentParentIntegrityTest#corruptPersistedParentParksBeforeBusinessExecutionOrBoundedTermination(ProcessRuntimeMode, boolean)[2]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableConcurrentParentIntegrityTest#corruptPersistedParentParksBeforeBusinessExecutionOrBoundedTermination(ProcessRuntimeMode, boolean)[3]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableConcurrentParentIntegrityTest#corruptPersistedParentParksBeforeBusinessExecutionOrBoundedTermination(ProcessRuntimeMode, boolean)[4]',
    'com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshotTest#concurrentForkReplacesItsParentFrontier',
    'com.alibaba.compileflow.durable.runtime.kernel.ContinuationSnapshotTest#parentFrontierCannotOwnDifferentConcurrentSplitsAtOnce',
    'com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#temporaryApplicationRestorationFailureRetriesWithoutParking(RestorationFailure)[1]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#temporaryApplicationRestorationFailureRetriesWithoutParking(RestorationFailure)[2]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#temporaryApplicationRestorationFailureRetriesWithoutParking(RestorationFailure)[3]',
    'com.alibaba.compileflow.durable.runtime.worker.DurableTurnWorkerTest#applicationContainerMaterializationDuringRecoveryDoesNotPark',
    'com.alibaba.compileflow.durable.spring.boot.autoconfigure.mysql.DurableMySqlPhysicalSchemaTest#missingTableFailsEvenWithIntactFlywayHistory(String)[8]',
    'com.alibaba.compileflow.durable.spring.boot.autoconfigure.mysql.DurableMySqlPhysicalSchemaTest#runtimeWithoutDdlPrivilegesRejectsMissingAttemptEvidenceGuard',
    'com.alibaba.compileflow.durable.spring.boot.autoconfigure.postgres.DurablePostgresPhysicalSchemaTest#missingTableFailsEvenWithIntactFlywayHistory(String)[8]',
})


def _invocations(signature: str, count: int) -> tuple[str, ...]:
    """Pin every one-based Surefire invocation, including the exact reported parameter types."""
    return tuple(f"{signature}[{index}]" for index in range(1, count + 1))


# Pin shared Store cases once for both database jobs and both kernel containers.
SHARED_STORE_REQUIRED_METHODS = frozenset(
    {
        "storedProcessIsImmutableAndIdempotent",
        "everyStartCreatesANewExactVersionRun",
        "waitCompletionResumeAndTerminalOutboxFormOneFencedChain",
        "runReferencesProtectEveryProcessInTheRecoverySet",
        "purgingATerminalRunReleasesItsRecoveryProcessReferences",
        "aSharedRecoveryProcessRemainsUntilItsLastRunReferenceIsPurged",
        "concurrentStartAndUnusedProcessGcHaveOneReferentiallySafeOutcome",
        "resolvedOccurrenceIsConsumedExactlyOnceByTheFencedTurn",
        "startRejectsAMissingRecoveryProcessWithoutCreatingTheRun",
        "waitingTurnWithoutOutstandingAuthorityIsRejectedAtomically",
        "pauseAndCancelWaitForEveryPossibleEffectDispatch",
        "confirmedNonExecutionAfterCancellationSettlesEvenWhenDispatchBudgetIsExhausted",
        "confirmedNonExecutionBeforeCancellationLeavesAKnownSafeOperatorGate",
        "staleOperatorEvidenceCannotResolveAConfirmedNonExecutionRedispatch",
        "uncertainEffectCanBeResolvedBeforeAnAutomaticReviewGate",
        "retryLeaseExpiryPreservesTheOriginalUncertaintyAndFencesItsOwner",
        "repeatedReadinessReleasesPreserveAuthorityWithoutGrowingTheJournal",
        "failureResolutionSettlesExactUnknownAfterCancellationAndReplaysOnce",
        "cancelAndDueTimerRaceCompletesWithoutDeadlock",
        "pauseAndEffectClaimRaceHasOneSafeOutcomeWithoutDeadlock",
        "timelinePaginationFreezesOneCommittedFactSnapshot",
        "pauseResumeAndCancellationRemainOrthogonalToRunLifecycle",
        "timerAndEffectBoundariesResumeFromCommittedFacts",
        "outboxRetryUsesStableEventIdentityAndTokenFencing",
        "effectReviewAndOutboxResolutionUseOccurrenceRevisions",
        "committedRunIsClaimableWithoutAnyLocalRuntimeSnapshot",
        "passiveTimerRunStaysWaitingWhileAnotherRunEffectIsClaimable",
        "authorityAvailabilityProbeWorksWithAnEmptyOrPopulatedCatalog",
        "terminalRunRetentionWaitsForRequiredOutboxAndPurgesTheWholeRun",
        "terminalPurgeBoundsEveryPhysicalRowAndResumesAfterStoreRestart",
        "terminalPurgeAndOutboxRetryHaveOneAtomicWinner",
        "consumedOccurrenceRetentionIsBoundedAndPreservesTheActiveRun",
        "unusedProcessRetentionIsBoundedAndRunReferencesPreventDeletion",
        "leasesCanBeRenewedAcrossLongApplicationWork",
        "batchRenewalReturnsOnlyAuthoritiesThatRemainCurrent",
        "batchRenewalRequiresWholeMillisecondLeaseDuration",
        "expiredClaimsRecoverAfterWorkerCrashAndFenceEveryLateOwner",
        "waitCommittedOutboxCannotBeAbandoned",
        "waitAuthorityFulfillmentOrRevocationSettlesItsOutboxAndFencesLatePublishers",
        "cancelLeaseRenewalAndOutboxCompletionShareRunFirstLockOrder",
        "oneTurnIssuesAndConsumesMultipleExactOccurrences",
        "oneFrontierOwnsAtMostOneOutstandingOccurrenceAndAdvancesAfterExactConsumption",
        "activeWorkIsSummarizedPagedAndMayCoexistWithRunnableFrontier",
    }
)
SHARED_STORE_REQUIRED_METHODS |= frozenset({
    'effectAttemptEvidenceSurvivesDiagnosticClockRegression(boolean)[1]',
    'effectAttemptEvidenceSurvivesDiagnosticClockRegression(boolean)[2]',
    'committedWaitAckLossKeepsItsHistoricalResultAfterDeadlineAndReopen',
    'completionBlockedOnEitherAuthorityLockUsesTimeAfterTheLock(boolean)[1]',
    'completionBlockedOnEitherAuthorityLockUsesTimeAfterTheLock(boolean)[2]',
    'completionTimesOutWithoutSweeperAndCommitsItsFactBeforeReturningError',
    'timedOutCompletionRacesPauseCancellationAndFailureWithoutResurrectingRun',
    'invocationQualifiesFrontierInSameAndSeparateTurnsWithoutCrossPairCollisions',
    'pastAbsoluteWaitTimesOutAtIssueWithoutPublishingAuthorityAndSurvivesReopen',
    'pausedWaitDeadlineStillTimesOutWithoutRevivingCancelledOrFailedRun',
})
# Exact cases prevent missing attempt-evidence and fault regressions from passing a count floor.
SHARED_STORE_REQUIRED_METHODS |= frozenset({
    'attemptBindingAndCanonicalResultSurviveConsumptionAndRetainProtocolConflict',
    'begunExpiredAttemptRetainsResultWithoutRegainingItsLease',
    *_invocations('committedTerminationWinsOverFaultParking(RunRetryCode)', 4),
    'lateFirstResultSurvivesCanonicalConsumptionAndRunCompletion',
    'lateResultCanPreventAnUnbegunReplacementFromInvoking',
    'lateResultCannotForgetAReplacementDispatchAfterItsLeaseExpiresIntoQuery',
    'lateResultCannotRevokeAStartedReplacementDispatch',
    'operatorNotExecutedProofCoversOnlyExistingAttempts',
    'readinessReleaseCannotLaterAcquireInvocationOrResultAuthority',
    'repeatedReadinessReleaseDoesNotAccumulateAttemptHistory',
    'strongNotExecutedProofStillAllowsCurrentRetryToConvergeAndRetainsContradictoryLateResult',
    *_invocations('parkedFaultDrainsIssuedEffectsWithoutLosingTheirResults(RunRetryCode)', 4),
    *_invocations('parkedFaultSurvivesReopenAndRequiresCurrentExplicitResume(RunRetryCode)', 4),
})
# Both databases must verify stop, drain, and publication semantics.
SHARED_STORE_REQUIRED_METHODS |= frozenset({
    'boundedStopMakesRunningTurnEligibleForValidationDespiteContinuedRenewal',
    'boundedStopFencesRunningTurnButStillDrainsIssuedEffectsToOriginalDeadline',
    'boundedStopOfRunningTurnStillParksInvalidOriginalContinuation',
    'strictStopStillWaitsForTheAlreadyAdmittedRunningTurn',
    'boundedStopCanValidatePausedRunWithoutResumingBusiness',
    'boundedStopCanSettleARejectedPublicationWithoutResumingBusinessExecution',
    'boundedStopDrainsIssuedEffectsDespitePauseBeforeOrDuringStop',
    'boundedStopFreezesDeadlineAndSealsPendingWithoutReopeningOnLateEvidence',
    'boundedStopKeepsFirstFailureAndNewResultWakesBeforeOriginalDeadline',
    'trustedFailureStopUsesFirstStopAuthorityAndCannotChangeASealedRun',
    'corruptBoundedStopMustRemainParkedAfterDeadlineUntilExplicitResume',
    'emissionsShareAcceptanceFenceAndFinalCursorAcrossFreshStore',
    'stopWinsOverUnacceptedEmissionCandidate',
    'staleLeaseCannotCommitPublicationSeal',
    'committedTerminationTakesPrecedenceOverPublicationSeal',
    'publicationPagesBoundAggregateBytesWithoutDroppingTheNextFact',
})
# Original-creation evidence must remain atomically readable on both actual databases.
SHARED_STORE_REQUIRED_METHODS |= frozenset({
    'runCreationPreservesNullAdmissionFactAndAbsence',
    'runCreationKeepsOriginalEvidenceAfterWaitAndCompletion',
    'runCreationSnapshotRemainsDetachedAfterRetention',
    'concurrentFirstRegistrationKeepsOneExactProcessIdentity',
    'registrationCannotReuseADigestUnderAnotherProcessIdentity',
    'runCreationUsesOneDatabaseSnapshot',
    'runCreationRejectsMissingOriginalFactInsteadOfReportingAbsence',
})
# Run admission, scheduling, retention and occurrence consumption.
SHARED_STORE_REQUIRED_METHODS |= frozenset({
    *_invocations('absoluteTimerEligibilityNeverPrecedesRequestedInstant(String)', 3),
    'callerAllocatedRunIdentityRejectsDuplicateOccurrenceCreation',
    'capabilityLossCannotFinishPauseWhileAnotherEffectOwnsAuthority',
    'claimReturnsByteBoundedMixedPrefixAndKeepsUnreturnedResultsRunnable',
    'consumedRetentionChoosesTheOldestOccurrenceAcrossWaitAndEffectLanes',
    'consumingOneResolvedFrontierKeepsRunRunnableWhileAnotherResultRemains',
    'effectFailureJournalOmitsAbsentDiagnosticsAndRejectsStaleAttemptMetadata',
    'effectRecoveryPlanIsFrozenWithItsOccurrence',
    'effectUncertaintyEpisodeSurvivesReconcileClaims',
    'eventCompletionAndDeadlineRaceHaveOneCommittedWinner',
    'eventCompletionBeforeDeadlineWinsAndDeadlineCannotResolveItAgain',
    'eventDeadlineTimesOutTheSameWaitOccurrenceAndRevokesItsTokenDelivery',
    'expiredTurnCannotFinishPauseWhileAnotherEffectOwnsAuthority',
    'futureAbsoluteTimerIsNotResolvedEarly',
    'manualRecoveryDoesNotSpendReconciliationAttempts',
    'pastAbsoluteTimerIsImmediatelyDueAndRetainsItsRequestedInstant',
    'pauseRequestedDuringRunningBecomesPausedWhenRunnableTurnCommits',
    'reconciliationAttemptsNeverExceedTheFrozenLimit',
    'retryRecoveryDoesNotSpendReconciliationAttempts',
    'runnableTurnPersistsContinuationAndFencesTheCompletedLease',
    'turnCommitCannotFinishPauseWhileAnotherEffectOwnsAuthority',
    'turnFaultCannotFinishPauseWhileAnotherEffectOwnsAuthority',
    'turnRejectsAnOccurrenceOutsideTheRunRecoverySetAndRollsBack',
    'turnRetryEvidenceSurvivesClaimAndClearsAtDurableBoundary',
    'zeroRelativeWaitTimesOutAtIssueWithoutPublishingAuthorityAndSurvivesReopen',
})
# Attempt authority, review, cancellation and terminal evidence.
SHARED_STORE_REQUIRED_METHODS |= frozenset({
    'cancellationBeforeUnbegunReviewSettlesWithoutReviewNotification',
    'confirmedNotExecutedRedispatchCanBeSafelyCancelled',
    'deterministicFailureRevokesWaitAndPendingEffectWithoutDispatch',
    'expiredRecoveryRefundsOnlyAnUnbegunAttemptAndPreservesPriorUncertainty',
    'expiredUnbegunDispatchRefundsItsAttemptWithoutInventingUncertainty',
    'failedIntentSurvivesOtherUnknownAndRunningEffectsAndLaterCancel',
    'failureResolutionDrainsMultipleUnknownEffectsWithoutLosingTheFirstIntent',
    'failureResolutionKeepsAuditReasonOutOfPublicRunDiagnostics',
    'firstDispatchHasNoUncertaintyDeadlineBeforeItsFirstInvocation',
    'knownNonExecutionGateAcceptsExplicitRetryAndFencesConflictingDecisions',
    'pausedRunExposesRecoveryAuthorityUntilItSettles',
    *_invocations('recoveryDeadlineDoesNotRevokeAnAlreadyBegunPermit(EffectOperation)', 2),
    *_invocations('recoveryDeadlineRejectsPermitAfterPreparation(EffectOperation)', 2),
    'retryUncertaintySurvivesCancellationAfterRedispatch',
    'retryUncertaintySurvivesCancellationBeforeRedispatch',
    'retryUncertaintySurvivesFailureAfterRedispatch',
    'retryUncertaintySurvivesFailureBeforeRedispatch',
    'retryUncertaintySurvivesReadinessReleaseAndCancellation',
    'reviewAfterInvocationRemainsUnknownDuringCancellation',
    'reviewBeforeFirstInvocationIsKnownSafeAndCancelable',
    'reviewRefundsUnbegunReconciliationAndPreservesOriginalUnknownOutcome',
    'strictStopSettlesWhenItsExpiredDispatchNeverReceivedInvocationPermission',
    'unbegunRetryReviewPreservesEarlierUnknownOutcome',
})
# Bounded stop and late evidence after sealing.
SHARED_STORE_REQUIRED_METHODS |= frozenset({
    'authenticatedLateResultSettlesSealedEffectAndUnblocksRetentionWithoutReopeningRun',
    'boundedSealDoesNotInventUncertaintyForAnUnbegunFirstDispatch',
    'boundedSealPreservesEarlierUncertaintyWhenTheCurrentRetryHasNotBegun',
    'boundedStopSealsUnresolvedEffectsAfterDeadlineDespitePause',
    'sealedEffectLateEvidencePreservesOperatorResolution',
    'sealedEffectLateResultCannotWinOverABegunReplacement',
})
# JDBC clock, journal and maintenance behavior.
SHARED_STORE_REQUIRED_METHODS |= frozenset({
    *_invocations('absoluteSchedulingUsesTheServerIsoCalendarAcrossThePortableDomain(String)', 4),
    'boundedSealRetainsUnknownEvidenceAcrossDiagnosticClockRegression',
    'boundedStopSchemaProtectsAdmissionFirstCauseAndHistoricalSeal',
    *_invocations('concurrentMaintenanceSettlesEachOriginalOccurrenceOnlyOnce(String)', 2),
    'effectFailureJournalBoundsActualUtf8EnvelopeBytes',
    'effectFailureJournalRetainsOriginalDispatchAndReconcileDiagnostics',
    *_invocations('effectUnknownAndRecoverySurviveDiagnosticClockRegression(boolean)', 2),
    'emissionPageRetainsOneCommittedPrefixWhenRetentionRunsDuringTheRead',
    *_invocations('maintenanceSelectsRemainingWorkAfterConcurrentPurge(String)', 3),
    *_invocations('maintenanceSkipsTheEntireBusyPrefixAndRevisitsReleasedRuns(String, int)', 8),
    'outboxDeliverySurvivesDiagnosticClockRegression',
    'runTransitionsSurviveDiagnosticClockRegression',
    'terminalPurgeResumesAcrossDiagnosticClockRegression',
    *_invocations('waitResolutionAndConsumptionSurviveDiagnosticClockRegression(boolean)', 2),
})
# Both providers check the same invariant against their own schema and error codes.
SHARED_STORE_REQUIRED_METHODS |= frozenset({"schemaRejectsPartialOrContradictoryTerminationIntent"})
# Parameterized backend combinations are explicit release obligations, not count proxies.
SHARED_RUNTIME_REQUIRED_CASES = {
    'CreationRetryTest': (
        *_invocations('concurrentDifferentInputsPreserveOneWinnerAndRejectTheOther(ProcessRuntimeMode)', 2),
        *_invocations('concurrentIdenticalStartsReturnOneCommittedRun(ProcessRuntimeMode)', 2),
        *_invocations('lostCreationCommitAcknowledgementReadsBackWithoutCreatingAgain(ProcessRuntimeMode)', 2),
        *_invocations('retryAfterEngineRecreationDoesNotReloadRemovedVersionSource(ProcessRuntimeMode)', 2),
    ),
    'EffectFaultTest': (
        *_invocations('cancellationDuringReconcilePreservesExternalObligationUntilItSettles(ProcessRuntimeMode)', 2),
        *_invocations('cancellationOfConcurrentChildrenPreservesSiblingReconcile(ProcessRuntimeMode)', 2),
        *_invocations('coldReconcileReviewsAnUnconvertibleRequestWithoutSpendingItsAttempt(ProcessRuntimeMode)', 2),
        *_invocations('committedInvocationAdmissionAckLossCannotInvokeOrInventNonExecution(ProcessRuntimeMode)', 2),
        *_invocations('committedResultSurvivesRealCommitAckLossAndOldOwnerWrites(ProcessRuntimeMode)', 2),
        *_invocations('drainWaitsForTheActualInvocationAndDoesNotAcquireNewWork(ProcessRuntimeMode)', 2),
        *_invocations('durableTerminalReceiptSurvivesAcknowledgementLossAndRunRetention(ProcessRuntimeMode)', 2),
        *_invocations('expiredClaimCannotOverwriteTheReclaimedOwnerResult(ProcessRuntimeMode)', 2),
        *_invocations('failedConcurrentChildPreservesSiblingReconcileAfterLostTurnAcknowledgement(ProcessRuntimeMode)', 2),
        *_invocations('failedSiblingTurnWaitsForAnInFlightReconcile(ProcessRuntimeMode)', 2),
        *_invocations('operatorResolutionSurvivesMissingExecutionTypesAndCommitAckLoss(ProcessRuntimeMode)', 2),
        *_invocations('persistedMappingReviewGatePreventsAutomaticRedispatch(ProcessRuntimeMode)', 2),
        *_invocations('reservedRecoveryCapacityAdvancesAllPoliciesWhileDispatchIsSaturated(ProcessRuntimeMode)', 2),
        *_invocations('reviewCommitAckLossIsResolvedFromThePersistedGate(ProcessRuntimeMode)', 2),
        *_invocations('sigkillAfterExternalCommitRecoversByQueryWithoutRedispatch(ProcessRuntimeMode)', 2),
        *_invocations('uncommittedInvocationAdmissionCanRetryWithoutInventingExternalUncertainty(ProcessRuntimeMode)', 2),
        *_invocations('uncommittedReviewDoesNotInventARecoveryGate(ProcessRuntimeMode)', 2),
    ),
    'WaitBackendTest': (
        *_invocations('absoluteDeadlineAndCompletionSurviveNewRuntime(ProcessRuntimeMode, ProcessModelType, boolean)', 8),
        *_invocations('closedPayloadMapsOnlyDeclaredFieldsAcrossBackendSwitch(ProcessRuntimeMode, ProcessModelType)', 4),
        *_invocations('committedWaitOutcomeReachesActionAfterBackendSwitch(ProcessRuntimeMode, ProcessModelType)', 4),
        *_invocations('concurrentChildCallsKeepIndependentWaitsAcrossRecovery(ProcessRuntimeMode, ProcessModelType)', 4),
        'driveRecoversExpiredTurnWithoutPublishingItsUncommittedWaitToken',
        *_invocations('pastAbsoluteDeadlineResumesWithoutSweeperOrDeliveredToken(ProcessRuntimeMode, ProcessModelType)', 4),
        *_invocations('relativeAndUnboundedWaitExposeTheirDeadlinePolicy(ProcessRuntimeMode, ProcessModelType)', 4),
        *_invocations('relativeExpressionDeadlineIsFrozenAcrossBackendSwitch(ProcessRuntimeMode, ProcessModelType)', 4),
        *_invocations('repeatedCallsToSameChildRecoverAcrossInvocationBoundaries(ProcessRuntimeMode, ProcessModelType)', 4),
        *_invocations('returnOutcomeVariableIsProjectedWithoutCopyAction(ProcessRuntimeMode, ProcessModelType)', 4),
        *_invocations('runBoundCompletionRejectsForeignTokenAndReplaysAfterRestart(ProcessRuntimeMode, ProcessModelType)', 4),
        *_invocations('waitOutcomeSurvivesRestartBeforeAndAfterEffectIssue(ProcessRuntimeMode, ProcessModelType)', 4),
        *_invocations('zeroRelativeDeadlineResumesWithoutSweeperOrDeliveredToken(ProcessRuntimeMode, ProcessModelType, boolean)', 8),
    ),
}


def runtime_required_cases(package: str, prefix: str) -> frozenset[str]:
    return frozenset(
        f"com.alibaba.compileflow.durable.{package}.{prefix}Durable{suffix}#{method}"
        for suffix, methods in SHARED_RUNTIME_REQUIRED_CASES.items() for method in methods
    )


# The kernel permits environment-gated Local* skips, but its Testcontainers
# provider must pass the same Store cases as the dedicated PostgreSQL suite.
KERNEL_REQUIRED_TEST_CASES |= frozenset(
    f"com.alibaba.compileflow.durable.postgres.PostgresDurableStoreContractTest#{method}"
    for method in SHARED_STORE_REQUIRED_METHODS
)
POSTGRES_REQUIRED_TEST_CASES = frozenset(
    f"com.alibaba.compileflow.durable.postgres.LocalPostgresDurableStoreContractTest#{method}"
    for method in SHARED_STORE_REQUIRED_METHODS
) | frozenset({
    "com.alibaba.compileflow.durable.postgres.LocalPostgresDurableOutboxAckLossTest#sigkillAfterDurableAcceptanceReplaysTheSameCommittedEvent",
})
POSTGRES_REQUIRED_TEST_CASES |= frozenset(
    "com.alibaba.compileflow.durable.postgres.LocalPostgresDurableBpmnCrashMatrixTest#" + method
    for method in (
        "callActivityChildAndParentContinuationRecoverAsOneChain",
        "effectResponseLossBecomesUnknownThenReconcilesToOneContinuation",
        "messageCatchSurvivesRuntimeLossAndResumesExactlyOnce",
        "mixedFrontendChildWaitRecoversWithoutAdmissionSourcesInBothRealizations",
        "parallelBranchesResumeFromPartialProgressAndConvergeExactly",
        "parallelMultiInstanceRecoversPartialIterationsWithStableOrderedMerge",
        "retryPolicyResumesAfterRestartWithoutCallingAReconcileAction",
        "timerCatchSurvivesRuntimeLossAndResolvesOnceWhenDue",
    )
)
MYSQL_REQUIRED_TEST_CASES = frozenset(
    f"com.alibaba.compileflow.durable.mysql.MySqlDurableStoreContractTest#{method}"
    for method in SHARED_STORE_REQUIRED_METHODS | {
        "authorityTimesMatchTheDatabaseUtcClockDespiteNonUtcSessions",
        "schemaRejectsResolvedOccurrenceWithoutResolutionKind",
        "schemaRejectsTimerResolutionBeforeDueTime",
        "rejectsUnsupportedPublicationSealUnderCurrentLeaseWithoutCommitting",
        *_invocations("repeatedOutboxDecisionReturnsTheLockedStateAfterAnOlderRepeatableReadSnapshot(long)", 2),
    }
)
POSTGRES_REQUIRED_TEST_CASES |= runtime_required_cases("postgres", "LocalPostgres")
POSTGRES_REQUIRED_TEST_CASES |= frozenset(
    "com.alibaba.compileflow.durable.postgres.LocalPostgresCommitDurabilityTest#" + method
    for method in (
        "admissionRollbackDoesNotLeakTheTransactionSettingIntoThePool",
        *_invocations("admissionTransactionsUseTheSameDurabilityFloorAndRestoreTheSession(String)", 5),
        "ordinaryRollbackDoesNotLeakTheTransactionSettingIntoThePool",
        *_invocations("ordinaryTransactionsUpgradeOnlyOffAndPreserveTheDeploymentPolicy(String)", 5),
        "plainConnectionReadsKeepTheirInheritedConfiguration",
    )
)
POSTGRES_REQUIRED_TEST_CASES |= frozenset(
    "com.alibaba.compileflow.durable.postgres.LocalPostgresDurableAdmissionTest#" + method
    for method in (
        "bindsActualNativeStoreAndRejectsForeignPreparedBeforeJdbc",
        "forwardingCapabilityPreservesPreparedOwnershipPerEngineView",
        "preparationCreatesNoRunAndStagingLeavesCommitAndRollbackToOwner",
        "rejectsAutocommitAndReadOnlyWithoutChangingCallerConnection",
        "closeDrainsEnteredStageRejectsNewCallsButDoesNotWaitForCallerCommit",
        "garbageCollectedCandidateRequiresWholeCallerRollbackAndExactRepreparation",
        "stagedDependencyLocksPreventGcFromLeavingDanglingRecoveryReferences",
        "stagedAdmissionKeepsStrictDuplicateContractAcrossEntryPoints",
    )
)
POSTGRES_REQUIRED_TEST_CASES |= frozenset(
    "com.alibaba.compileflow.durable.postgres.LocalPostgresDurablePublicationSealTest#" + method
    for method in (
        "publicationClosesOnceWhileOriginalEffectMustStillSettle",
        "failedContinuationRollsBackEmissionAndSealUnderTheSameLease",
        "lostLeaseCannotPublishOrSealAnotherWorkersRun",
        "sealedRunRejectsStoreAndDirectSqlEmissionsAndSealRewrites",
        "terminalizationSealsAnEmptyPrefixAndCancellationWinsBeforeCandidatePublication",
        "rejectsPublicationInsertGuardDowngradedFromAlways",
        "missingPublicationSealColumnFailsAdmission",
        "concurrentInsertObservesCommittedPublicationSeal",
    )
)
POSTGRES_REQUIRED_TEST_CASES |= frozenset(
    "com.alibaba.compileflow.durable.postgres.LocalPostgresRunHoldsTest#" + method
    for method in (
        "concurrentOriginalCommandsAndReleaseFirstKeepExactlyTwoImmutableSlots",
        "originalAuditSurvivesRestartAndCannotBeReplacedByReplayOrConsistentResultTampering",
        "terminalPurgeCountsReleasedAndReleaseFirstHoldsWithinEachSlice",
        "issuedRunAndDispatchLeasesSettleWhileNewAdmissionStopsAndReconcileWaitRemainAvailable",
        "expiredUnreclaimedLeaseStillRequestsPauseAndBoundedCleanupReportsStopping",
        "missingHoldProtocolCannotBypassPolicyOrRewriteOriginalResults",
    )
)
POSTGRES_REQUIRED_TEST_CASES |= frozenset(
    "com.alibaba.compileflow.durable.postgres.LocalPostgresExecutionRequirementsTest#" + method
    for method in (
        "originalRequirementsCommitWithRunAndSelectorsSkipAnOlderUnsupportedBacklog",
        "effectsOutboxAndUnknownRecoveryUseTheSameOriginalRequirement",
        "missingProtocolCannotClaimTaggedWorkAndPoolMarkersCannotEscapeTheirTransaction",
        "exhaustedEffectRequiresItsExecutionSelectorBeforeReview",
    )
)
POSTGRES_REQUIRED_TEST_CASES |= frozenset(
    "com.alibaba.compileflow.durable.postgres.LocalPostgresAdmissionTransactionTest#" + method
    for method in (
        *_invocations("bodyFailureRollsBackReceiptAndExactRunTogether(ProcessRuntimeMode)", 2),
        *_invocations("closeFailureAfterActualClosePreservesCommitAndDoesNotReuseHandle(ProcessRuntimeMode)", 2),
        *_invocations("lostCommitAcknowledgmentStaysUnknownAndOriginalIdentityResolvesCommitted(ProcessRuntimeMode)", 2),
        *_invocations("receiptAndExactRunBecomeVisibleOnlyAfterOneCommit(ProcessRuntimeMode)", 2),
        *_invocations("swallowedDuplicateAfterStagingCannotReturnACommittedRun(ProcessRuntimeMode)", 2),
    )
)
POSTGRES_REQUIRED_TEST_CASES |= frozenset(
    "com.alibaba.compileflow.durable.postgres.LocalPostgresEmissionBudgetTest#" + method
    for method in (
        "retrievesOnlyTheByteBoundedOrderedPrefixBeforeDriverMaterialization(String)[1]",
        "retrievesOnlyTheByteBoundedOrderedPrefixBeforeDriverMaterialization(String)[2]",
        "acceptsExactByteBoundaryAndLeavesTheNextFactForItsOwnPage(String)[1]",
        "acceptsExactByteBoundaryAndLeavesTheNextFactForItsOwnPage(String)[2]",
        "borrowedReadPreservesTransactionConnectionAndRunWriteAuthority",
        "emptyAndExhaustedPagesRetainOriginalBoundaryAndMissingRunsStayMissing",
        "oneStatementSnapshotKeepsBoundaryAndPayloadAcrossConcurrentRetention",
    )
)
MYSQL_REQUIRED_TEST_CASES |= frozenset(
    "com.alibaba.compileflow.durable.mysql.MySqlDurableEmissionBudgetTest#" + method
    for method in (
        "retrievesOnlyTheByteBoundedOrderedPrefixBeforeReadingPayloads",
        "borrowedReadPreservesWritableTransactionSavepoint",
        "acceptsExactByteBoundaryAndLeavesTheNextFactForItsOwnPage",
        "emptyAndExhaustedPagesRetainOriginalBoundaryAndMissingRunsStayMissing",
        "borrowedReadPreservesTransactionConnectionAndRunWriteAuthority",
    )
)
POSTGRES_REQUIRED_TEST_CASES |= frozenset(
    "com.alibaba.compileflow.durable.postgres.LocalPostgresDurableStoreRegressionTest#" + method
    for method in (
        "drainsMoreThanOneTurnOfResolvedOccurrencesInBoundedBatches",
        "rejectsRunCommitWhenLeaseExpiresWhileWaitingForAnUnchangedRowLock",
        "schemaRejectsResolvedOccurrenceWithoutResolutionKind",
        "cancellationWithUncertainEffectClearsRunLeaseAndFaultBackoff",
        "schemaRejectsWeakenedAuthorityTriggerDefinitions",
        "recoveryDeadlineRejectsInvocationAfterEitherAuthorityLock(EffectOperation, boolean)[1]",
        "recoveryDeadlineRejectsInvocationAfterEitherAuthorityLock(EffectOperation, boolean)[2]",
        "recoveryDeadlineRejectsInvocationAfterEitherAuthorityLock(EffectOperation, boolean)[3]",
        "recoveryDeadlineRejectsInvocationAfterEitherAuthorityLock(EffectOperation, boolean)[4]",
        "schemaValidatesRootProcessTriggerColumnSetIndependentlyOfOrder",
        "schemaRejectsTimerResolutionBeforeDueTime",
        "expiredEffectLeaseCannotBeginOrMoveToReviewAfterRowLock(EffectOperation, boolean)[1]",
        "expiredEffectLeaseCannotBeginOrMoveToReviewAfterRowLock(EffectOperation, boolean)[2]",
        "expiredEffectLeaseCannotBeginOrMoveToReviewAfterRowLock(EffectOperation, boolean)[3]",
        "expiredEffectLeaseCannotBeginOrMoveToReviewAfterRowLock(EffectOperation, boolean)[4]",
        "outboxTransitionsRecheckAuthorityAfterRowLock(String, boolean)[1]",
        "outboxTransitionsRecheckAuthorityAfterRowLock(String, boolean)[2]",
        "outboxTransitionsRecheckAuthorityAfterRowLock(String, boolean)[3]",
        "outboxTransitionsRecheckAuthorityAfterRowLock(String, boolean)[4]",
        "outboxTransitionsRecheckAuthorityAfterRowLock(String, boolean)[5]",
        "outboxTransitionsRecheckAuthorityAfterRowLock(String, boolean)[6]",
        "renewalCannotReviveLeaseAfterItsRowLockWait(String, boolean)[1]",
        "renewalCannotReviveLeaseAfterItsRowLockWait(String, boolean)[2]",
        "renewalCannotReviveLeaseAfterItsRowLockWait(String, boolean)[3]",
        "renewalCannotReviveLeaseAfterItsRowLockWait(String, boolean)[4]",
        "renewalCannotReviveLeaseAfterItsRowLockWait(String, boolean)[5]",
        "renewalCannotReviveLeaseAfterItsRowLockWait(String, boolean)[6]",
        "renewalRejectsWrongOwnerWithoutLockingAnotherRunOccurrence(String)[1]",
        "renewalRejectsWrongOwnerWithoutLockingAnotherRunOccurrence(String)[2]",
        "effectLeaseTransitionsRecheckAuthorityAfterRowLock(String, boolean)[1]",
        "effectLeaseTransitionsRecheckAuthorityAfterRowLock(String, boolean)[2]",
        "effectLeaseTransitionsRecheckAuthorityAfterRowLock(String, boolean)[3]",
        "effectLeaseTransitionsRecheckAuthorityAfterRowLock(String, boolean)[4]",
        "effectLeaseTransitionsRecheckAuthorityAfterRowLock(String, boolean)[5]",
        "effectLeaseTransitionsRecheckAuthorityAfterRowLock(String, boolean)[6]",
        "effectLeaseTransitionsRecheckAuthorityAfterRowLock(String, boolean)[7]",
        "effectLeaseTransitionsRecheckAuthorityAfterRowLock(String, boolean)[8]",
        "effectLeaseTransitionsRecheckAuthorityAfterRowLock(String, boolean)[9]",
        "effectLeaseTransitionsRecheckAuthorityAfterRowLock(String, boolean)[10]",
    )
)
POSTGRES_REQUIRED_TEST_CASES |= frozenset(
    "com.alibaba.compileflow.durable.postgres.LocalPostgresEffectObservationTest#" + method
    for method in (
        "aggregateInputBudgetRejectsInSqlBeforePayloadRowsAndAcceptsTheExactBoundary(String)[1]",
        "aggregateInputBudgetRejectsInSqlBeforePayloadRowsAndAcceptsTheExactBoundary(String)[2]",
        "missingAndPurgingRunsAreNotReportedAsAnEmptyEvidenceSet",
        "consumedEffectCleanupLeavesAttemptEvidenceButNoRetainedEffectObservation",
        "limitsRejectTheWholeObservationInsteadOfReturningAnIncompletePrefix",
        "unbegunAndUnclaimedEffectsRemainDistinctAndExclusionsUseExactIdentity",
        "includesNonExecutionProofForOriginalDispatchAndReconciliationAttempts",
        "usesCallerTransactionWithoutEndingItChangingItOrTakingTheRunWriteLock",
        "cursorKeepsEffectAndBegunResultFreeAttemptAtOneReadCommittedSnapshot",
    )
)
POSTGRES_REQUIRED_TEST_CASES |= frozenset(
    "com.alibaba.compileflow.durable.postgres.LocalPostgresSchemaNotNullValidationTest#" + method
    for method in (
        "validatesCurrentSchemaOnSupportedPostgresVersions",
        "fullValidationRejectsMissingOrUnvalidatedNotNull",
        "admissionValidationRejectsMissingOrUnvalidatedRequiredColumn",
    )
)
MYSQL_REQUIRED_TEST_CASES |= runtime_required_cases("mysql", "MySql")
# The Java 17 kernel runs both container providers. An environment-gated
# Local* report cannot stand in for a missing or skipped container suite.
KERNEL_REQUIRED_TEST_CASES |= MYSQL_REQUIRED_TEST_CASES
EXAMPLE_REQUIRED_TEST_CASES = frozenset(
    {
        "com.alibaba.compileflow.examples.durable.DurableSampleApplicationTest#persistsTimerEffectWaitCompletionAndRunCompletion",
        "com.alibaba.compileflow.examples.durable.DurableSampleApplicationTest#validatesExternallyMigratedSchemaWithoutDdl",
        "com.alibaba.compileflow.examples.durable.DurableSampleApplicationTest#recoversApprovalInANewDeploymentAndRetriesALostPublishReply",
        "com.alibaba.compileflow.examples.durable.DurableSampleApplicationTest#rejectedDraftCompletesWithoutPublishing",
        "com.alibaba.compileflow.examples.durable.DurableSampleApplicationTest#publicationIdempotencySurvivesAdapterRecreationAndRejectsChangedRequests",
    }
)
REQUIRED_TEST_CASES = {
    "durable-kernel": KERNEL_REQUIRED_TEST_CASES,
    "postgres-contract": POSTGRES_REQUIRED_TEST_CASES,
    "mysql-contract": MYSQL_REQUIRED_TEST_CASES,
    "durable-postgres-example": EXAMPLE_REQUIRED_TEST_CASES,
}
SUITE_POLICIES = {
    "durable-kernel": (None, 250, 165, False),
    "postgres-contract": (16, 401, 401, True),
    "mysql-contract": (5, 296, 296, True),
    "durable-postgres-example": (1, 5, 5, True),
}
SUITE_METADATA_FIELDS = {
    "durable-kernel": frozenset({"commit", "java"}),
    "postgres-contract": frozenset(
        {"commit", "java", "postgres", "declared-image"}
    ),
    "mysql-contract": frozenset(
        {"commit", "java", "mysql", "declared-image"}
    ),
    "durable-postgres-example": frozenset({"commit", "java"}),
}
MAXIMUM_MANIFEST_BYTES = 1_000_000


class ReleaseEvidenceError(ValueError):
    """The matrix is incomplete, inconsistent, or not clean."""


def verify_suite_evidence(argv: list[str]) -> int:
    """Validate one suite using the reviewed policy also enforced at aggregation."""
    parser = argparse.ArgumentParser(
        prog="verify_durable_release_evidence.py suite",
        description="Validate raw JUnit reports under the fixed Durable release policy.",
        allow_abbrev=False,
    )
    parser.add_argument("--suite", choices=tuple(SUITE_POLICIES), required=True)
    parser.add_argument("--report-root", action="append", required=True, type=Path)
    parser.add_argument("--report-pattern", default="TEST-*.xml")
    parser.add_argument("--metadata", action="append", default=[])
    parser.add_argument("--output", required=True, type=Path)
    parser.add_argument("--reports-not-before", type=float)
    snapshot_options = ("--source-root", "--source-manifest")
    if any(
        argument == option or argument.startswith(option + "=")
        for argument in argv
        for option in snapshot_options
    ):
        parser.error(
            "local snapshot options belong to scripts/verify_durable_test_evidence.py; "
            "release suite accepts only release-matrix metadata"
        )
    arguments = parser.parse_args(argv)
    try:
        require_release_metadata(
            arguments.suite, parse_metadata(arguments.metadata), arguments.output,
        )
    except (EvidenceError, ReleaseEvidenceError) as failure:
        print(f"Durable release evidence failed: {failure}", file=sys.stderr)
        return 1
    expected_reports, minimum_tests, minimum_passed, reject_skips = (
        SUITE_POLICIES[arguments.suite]
    )
    # Only report locations and provenance come from the caller. Policy never
    # comes from report contents, a generated manifest, or command-line overrides.
    policy_arguments = [
        "--minimum-tests", str(minimum_tests),
        "--minimum-passed", str(minimum_passed),
    ]
    if expected_reports is not None:
        policy_arguments.extend(("--expected-reports", str(expected_reports)))
    if reject_skips:
        policy_arguments.append("--reject-skips")
    for identity in sorted(REQUIRED_TEST_CASES[arguments.suite]):
        policy_arguments.extend(("--require-testcase", identity))
    return verify_test_evidence_main([*argv, *policy_arguments])


def parse_args(argv: list[str] | None = None) -> argparse.Namespace:
    """Parse the required matrix and output path."""
    parser = argparse.ArgumentParser(
        description=(
            "Verify all Durable test evidence belongs to one commit and "
            "covers the exact required JDK, PostgreSQL, MySQL, and example matrix."
        )
    )
    parser.add_argument("--evidence-root", required=True, type=Path)
    parser.add_argument("--commit", required=True)
    parser.add_argument(
        "--expected-java",
        action="append",
        required=True,
        help="Required JDK feature version; repeat for the complete matrix",
    )
    parser.add_argument(
        "--expected-postgres",
        action="append",
        required=True,
        help="Required PostgreSQL major.minor; repeat for the complete matrix",
    )
    parser.add_argument(
        "--expected-mysql",
        action="append",
        required=True,
        help="Required MySQL 8.4 patch version; repeat for the complete matrix",
    )
    parser.add_argument("--output", required=True, type=Path)
    return parser.parse_args(argv)


def require_object(
    value: object,
    field: str,
    path: Path,
) -> dict[str, object]:
    """Require a JSON object."""
    if not isinstance(value, dict):
        raise ReleaseEvidenceError(
            f"{path}: {field} must be an object"
        )
    return value


def require_exact_fields(
    value: dict[str, object],
    fields: Iterable[str],
    name: str,
    path: Path,
) -> None:
    """Reject missing and undeclared evidence fields."""
    expected = set(fields)
    if set(value) != expected:
        raise ReleaseEvidenceError(
            f"{path}: {name} fields must be exactly {sorted(expected)}"
        )


def require_release_metadata(
    suite: str,
    value: object,
    path: Path,
) -> dict[str, object]:
    """Use the same closed metadata contract for suite output and aggregation."""
    metadata = require_object(value, "metadata", path)
    fields = SUITE_METADATA_FIELDS.get(suite)
    if fields is None:
        raise ReleaseEvidenceError(f"{path}: unexpected evidence suite {suite!r}")
    if "source-sha256" in metadata:
        raise ReleaseEvidenceError(
            f"{path}: source-sha256 describes local snapshot evidence; use "
            "scripts/verify_durable_test_evidence.py with --source-root and "
            "--source-manifest, and retain it separately from the release matrix"
        )
    require_exact_fields(metadata, fields, "metadata", path)
    return metadata


def reject_duplicate_json_pairs(
    pairs: list[tuple[str, object]],
) -> dict[str, object]:
    """Reject ambiguous JSON objects instead of taking the last key."""
    result: dict[str, object] = {}
    for key, value in pairs:
        if key in result:
            raise ReleaseEvidenceError(
                f"JSON object contains duplicate key {key!r}"
            )
        result[key] = value
    return result


def require_count(
    value: object,
    field: str,
    path: Path,
) -> int:
    """Require a non-negative integer count."""
    if (
        not isinstance(value, int)
        or isinstance(value, bool)
        or value < 0
    ):
        raise ReleaseEvidenceError(
            f"{path}: {field} must be a non-negative integer"
        )
    return value


def require_text(
    value: object,
    field: str,
    path: Path,
    maximum: int = 1_024,
) -> str:
    """Require bounded non-blank text."""
    if (
        not isinstance(value, str)
        or not value.strip()
        or len(value) > maximum
    ):
        raise ReleaseEvidenceError(
            f"{path}: {field} must contain 1..{maximum} characters"
        )
    return value


def require_list(value: object, field: str, path: Path) -> list[object]:
    """Require a JSON array."""
    if not isinstance(value, list):
        raise ReleaseEvidenceError(f"{path}: {field} must be an array")
    return value


def load_document(path: Path) -> tuple[dict[str, object], str]:
    """Load one JSON manifest and return its content digest."""
    if not path.is_file() or path.is_symlink():
        raise ReleaseEvidenceError(
            f"{path}: evidence manifest must be a real file"
        )
    try:
        size = path.stat().st_size
        if size <= 0 or size > MAXIMUM_MANIFEST_BYTES:
            raise ReleaseEvidenceError(
                f"{path}: evidence manifest must contain "
                "1..1000000 bytes"
            )
        content = read_bounded_bytes(path, size)
        if len(content) != size:
            raise ReleaseEvidenceError(
                f"{path}: evidence manifest size changed while reading"
            )
        document = json.loads(
            content,
            object_pairs_hook=reject_duplicate_json_pairs,
        )
    except (OSError, ValueError) as failure:
        raise ReleaseEvidenceError(
            f"{path}: cannot read evidence JSON: {failure}"
        ) from failure
    return (
        require_object(document, "root", path),
        hashlib.sha256(content).hexdigest(),
    )


def recompute_raw_report(
    manifest_path: Path,
    filename: str,
    expected_digest: str,
) -> dict[str, object]:
    """Find, authenticate, and independently parse one raw JUnit report."""
    if (
        filename != Path(filename).name
        or not filename.startswith("TEST-")
        or not filename.endswith(".xml")
    ):
        raise ReleaseEvidenceError(
            f"{manifest_path}: raw report filename {filename!r} is invalid"
        )
    root = manifest_path.parent.resolve()
    candidates = []
    for candidate in manifest_path.parent.rglob(filename):
        resolved = candidate.resolve()
        if (
            not candidate.is_file()
            or candidate.is_symlink()
            or not resolved.is_relative_to(root)
        ):
            raise ReleaseEvidenceError(
                f"{manifest_path}: raw XML report {candidate} is unsafe"
            )
        candidates.append(resolved)
    matches = []
    for candidate in candidates:
        try:
            size = candidate.stat().st_size
            if size <= 0 or size > MAXIMUM_REPORT_BYTES:
                raise ReleaseEvidenceError(
                    f"{manifest_path}: raw XML report {candidate} must "
                    "contain 1..50000000 bytes"
                )
            content = read_bounded_bytes(candidate, size)
            if len(content) != size:
                raise ReleaseEvidenceError(
                    f"{manifest_path}: raw XML report {candidate} size "
                    "changed while reading"
                )
            digest = hashlib.sha256(content).hexdigest()
        except (OSError, ValueError) as failure:
            raise ReleaseEvidenceError(
                f"{manifest_path}: cannot read raw report {candidate}: "
                f"{failure}"
            ) from failure
        if digest == expected_digest:
            matches.append(candidate)
    if len(matches) != 1:
        raise ReleaseEvidenceError(
            f"{manifest_path}: raw XML report {filename!r} must have "
            "exactly one digest match"
        )
    try:
        return parse_report(matches[0])
    except EvidenceError as failure:
        raise ReleaseEvidenceError(
            f"{manifest_path}: raw XML report {filename!r} is invalid: "
            f"{failure}"
        ) from failure


def validate_test_manifest(
    path: Path,
    document: dict[str, object],
    digest: str,
    expected_commit: str,
) -> dict[str, object]:
    """Validate one test-evidence subject without trusting its summary."""
    require_exact_fields(
        document,
        ("schema", "suite", "policy", "metadata", "summary", "reports"),
        "root",
        path,
    )
    if document.get("schema") != TEST_EVIDENCE_SCHEMA:
        raise ReleaseEvidenceError(
            f"{path}: unsupported test evidence schema "
            f"{document.get('schema')!r}"
        )
    suite = require_text(document.get("suite"), "suite", path, 128)
    metadata = require_release_metadata(suite, document.get("metadata"), path)
    commit = require_text(metadata.get("commit"), "metadata.commit", path)
    if commit != expected_commit:
        raise ReleaseEvidenceError(
            f"{path}: commit {commit!r} does not match "
            f"{expected_commit!r}"
        )

    reports_value = document.get("reports")
    if not isinstance(reports_value, list) or not reports_value:
        raise ReleaseEvidenceError(
            f"{path}: reports must be a non-empty array"
        )
    reports: list[dict[str, object]] = []
    names: list[str] = []
    testcase_statuses: dict[str, str] = {}
    for index, value in enumerate(reports_value):
        report = require_object(value, f"reports[{index}]", path)
        name = require_text(
            report.get("name"),
            f"reports[{index}].name",
            path,
            512,
        )
        filename = require_text(
            report.get("file"),
            f"reports[{index}].file",
            path,
            512,
        )
        xml_sha256 = require_text(
            report.get("xmlSha256"),
            f"reports[{index}].xmlSha256",
            path,
            64,
        )
        if not re.fullmatch(r"[0-9a-f]{64}", xml_sha256):
            raise ReleaseEvidenceError(
                f"{path}: reports[{index}].xmlSha256 is invalid"
            )
        recomputed = recompute_raw_report(path, filename, xml_sha256)
        if set(report) != set(recomputed):
            raise ReleaseEvidenceError(
                f"{path}: reports[{index}] fields do not match raw XML "
                "evidence"
            )
        for field, raw_value in recomputed.items():
            if report.get(field) != raw_value:
                raise ReleaseEvidenceError(
                    f"{path}: reports[{index}].{field} does not match "
                    "the independently parsed raw XML"
                )
        report = recomputed
        counts = {
            field: require_count(
                report.get(field),
                f"reports[{index}].{field}",
                path,
            )
            for field in COUNT_FIELDS
        }
        if (
            counts["passed"]
            + counts["failures"]
            + counts["errors"]
            + counts["skipped"]
            != counts["tests"]
        ):
            raise ReleaseEvidenceError(
                f"{path}: reports[{index}] counts do not add up"
            )
        if counts["flakes"]:
            raise ReleaseEvidenceError(
                f"{path}: reports[{index}] contains flaky tests"
            )
        testcase_values = require_list(
            report.get("testCases"),
            f"reports[{index}].testCases",
            path,
        )
        testcase_counts = {
            "PASSED": 0,
            "FAILURE": 0,
            "ERROR": 0,
            "SKIPPED": 0,
        }
        for case_index, case_value in enumerate(testcase_values):
            testcase = require_object(
                case_value,
                f"reports[{index}].testCases[{case_index}]",
                path,
            )
            identity = require_text(
                testcase.get("id"),
                f"reports[{index}].testCases[{case_index}].id",
                path,
            )
            status = require_text(
                testcase.get("status"),
                f"reports[{index}].testCases[{case_index}].status",
                path,
                16,
            )
            if status not in testcase_counts:
                raise ReleaseEvidenceError(
                    f"{path}: testcase {identity!r} has invalid status"
                )
            if identity in testcase_statuses:
                raise ReleaseEvidenceError(
                    f"{path}: duplicate testcase identity {identity!r}"
                )
            testcase_statuses[identity] = status
            testcase_counts[status] += 1
        expected_case_counts = {
            "PASSED": counts["passed"],
            "FAILURE": counts["failures"],
            "ERROR": counts["errors"],
            "SKIPPED": counts["skipped"],
        }
        if testcase_counts != expected_case_counts:
            raise ReleaseEvidenceError(
                f"{path}: reports[{index}] testcase outcomes do not "
                "match counts"
            )
        reports.append(report)
        names.append(name)

    duplicate_names = sorted(
        name for name, count in Counter(names).items()
        if count > 1
    )
    if duplicate_names:
        raise ReleaseEvidenceError(
            f"{path}: duplicate testsuite names: "
            + ", ".join(duplicate_names)
        )

    calculated = {
        field: sum(int(report[field]) for report in reports)
        for field in COUNT_FIELDS
    }
    calculated["reports"] = len(reports)
    summary = require_object(document.get("summary"), "summary", path)
    require_exact_fields(
        summary,
        (*COUNT_FIELDS, "reports"),
        "summary",
        path,
    )
    for field, value in calculated.items():
        if require_count(summary.get(field), f"summary.{field}", path) != value:
            raise ReleaseEvidenceError(
                f"{path}: summary.{field} does not match report totals"
            )
    if calculated["failures"] or calculated["errors"] or calculated["flakes"]:
        raise ReleaseEvidenceError(
            f"{path}: evidence contains failures or errors: {calculated}"
        )
    if calculated["tests"] == 0:
        raise ReleaseEvidenceError(f"{path}: evidence contains no tests")

    policy = require_object(document.get("policy"), "policy", path)
    require_exact_fields(
        policy,
        (
            "expectedReports",
            "minimumTests",
            "minimumPassed",
            "rejectSkips",
            "requiredTestCases",
        ),
        "policy",
        path,
    )
    expected_reports = policy.get("expectedReports")
    if expected_reports is not None:
        expected_report_count = require_count(
            expected_reports,
            "policy.expectedReports",
            path,
        )
        if expected_report_count <= 0 or expected_report_count != len(reports):
            raise ReleaseEvidenceError(
                f"{path}: expected-reports policy is not satisfied"
            )
    minimum_tests = require_count(
        policy.get("minimumTests"),
        "policy.minimumTests",
        path,
    )
    if minimum_tests <= 0 or calculated["tests"] < minimum_tests:
        raise ReleaseEvidenceError(
            f"{path}: minimum-tests policy is not satisfied"
        )
    minimum_passed = require_count(
        policy.get("minimumPassed"),
        "policy.minimumPassed",
        path,
    )
    if minimum_passed <= 0 or calculated["passed"] < minimum_passed:
        raise ReleaseEvidenceError(
            f"{path}: minimum-passed policy is not satisfied"
        )
    reject_skips = policy.get("rejectSkips")
    if not isinstance(reject_skips, bool):
        raise ReleaseEvidenceError(
            f"{path}: policy.rejectSkips must be boolean"
        )
    if reject_skips and calculated["skipped"]:
        raise ReleaseEvidenceError(
            f"{path}: non-skippable evidence contains skips"
        )
    required_values = require_list(
        policy.get("requiredTestCases"),
        "policy.requiredTestCases",
        path,
    )
    required_testcases = {
        require_text(value, "policy.requiredTestCases[]", path)
        for value in required_values
    }
    if len(required_testcases) != len(required_values):
        raise ReleaseEvidenceError(
            f"{path}: policy.requiredTestCases contains duplicates"
        )
    expected_required = REQUIRED_TEST_CASES.get(suite)
    if expected_required is not None and required_testcases != expected_required:
        raise ReleaseEvidenceError(
            f"{path}: {suite} critical testcase policy mismatch"
        )
    not_passed = unpassed_required_testcases(suite, required_testcases, testcase_statuses)
    if not_passed:
        raise ReleaseEvidenceError(
            f"{path}: critical testcases are missing or not passed: "
            + ", ".join(not_passed)
        )
    expected_policy = SUITE_POLICIES.get(suite)
    if expected_policy is not None:
        (
            required_reports,
            required_minimum,
            required_passed,
            required_reject_skips,
        ) = expected_policy
        if (
            expected_reports != required_reports
            or minimum_tests < required_minimum
            or minimum_passed < required_passed
            or reject_skips is not required_reject_skips
        ):
            raise ReleaseEvidenceError(
                f"{path}: {suite} release policy is weaker than required"
            )

    return {
        "suite": suite,
        "metadata": metadata,
        "summary": calculated,
        "criticalTestCases": sorted(required_testcases),
        "testCaseCount": len(testcase_statuses),
        "inputSha256": digest,
    }


def normalize_unique(
    values: Iterable[str],
    field: str,
    pattern: re.Pattern[str],
) -> tuple[str, ...]:
    """Validate a required matrix dimension without duplicates."""
    result = tuple(values)
    if not result:
        raise ReleaseEvidenceError(f"{field} must not be empty")
    invalid = [value for value in result if not pattern.fullmatch(value)]
    if invalid:
        raise ReleaseEvidenceError(
            f"{field} contains invalid values: {invalid}"
        )
    duplicates = sorted(
        value for value, count in Counter(result).items()
        if count > 1
    )
    if duplicates:
        raise ReleaseEvidenceError(
            f"{field} contains duplicates: {duplicates}"
        )
    return result


def postgres_image(
    metadata: dict[str, object],
    version: str,
    path: Path,
) -> str:
    """Require a version-matching immutable PostgreSQL image digest."""
    image = require_text(
        metadata.get("declared-image"),
        "metadata.declared-image",
        path,
    )
    expected = re.compile(
        rf"postgres:{re.escape(version)}-[^@]+@sha256:[0-9a-f]{{64}}"
    )
    if not expected.fullmatch(image):
        raise ReleaseEvidenceError(
            f"{path}: PostgreSQL {version} image is not an immutable, "
            "version-matching digest"
        )
    return image


def postgres_environment(
    manifest_path: Path,
    version: str,
    declared_image: str,
    expected_commit: str,
) -> dict[str, str]:
    """Bind declared PostgreSQL metadata to the resolved image digest."""
    expected_fields = {
        "commit",
        "declared_postgres",
        "declared_image",
        "resolved_image",
    }
    values, content = load_environment(
        manifest_path,
        "postgres-environment.txt",
        "PostgreSQL",
        expected_fields,
    )
    if values["commit"] != expected_commit:
        raise ReleaseEvidenceError(
            f"{manifest_path}: PostgreSQL environment commit does not match"
        )
    if values["declared_postgres"] != version:
        raise ReleaseEvidenceError(
            f"{manifest_path}: PostgreSQL environment version does not match"
        )
    if values["declared_image"] != declared_image:
        raise ReleaseEvidenceError(
            f"{manifest_path}: PostgreSQL environment declared image does "
            "not match the test manifest"
        )
    resolved = re.fullmatch(
        r"[a-z0-9][a-z0-9._/-]*@sha256:([0-9a-f]{64})",
        values["resolved_image"],
    )
    declared_digest = declared_image.rsplit("@sha256:", 1)[1]
    if resolved is None or resolved.group(1) != declared_digest:
        raise ReleaseEvidenceError(
            f"{manifest_path}: resolved PostgreSQL image digest does not "
            "match the declared image"
        )
    return {
        "resolvedImage": values["resolved_image"],
        "environmentSha256": hashlib.sha256(content).hexdigest(),
    }


def mysql_image(
    metadata: dict[str, object],
    version: str,
    path: Path,
) -> str:
    """Require a version-matching immutable MySQL image digest."""
    image = require_text(
        metadata.get("declared-image"),
        "metadata.declared-image",
        path,
    )
    if re.fullmatch(rf"mysql:{re.escape(version)}@sha256:[0-9a-f]{{64}}", image) is None:
        raise ReleaseEvidenceError(
            f"{path}: MySQL {version} image is not an immutable, version-matching digest"
        )
    return image


def mysql_environment(
    manifest_path: Path,
    version: str,
    declared_image: str,
    expected_commit: str,
) -> dict[str, str]:
    """Bind declared MySQL metadata to the resolved image digest."""
    values, content = load_environment(
        manifest_path,
        "mysql-environment.txt",
        "MySQL",
        {"commit", "declared_mysql", "declared_image", "resolved_image"},
    )
    if values["commit"] != expected_commit:
        raise ReleaseEvidenceError(f"{manifest_path}: MySQL environment commit does not match")
    if values["declared_mysql"] != version:
        raise ReleaseEvidenceError(f"{manifest_path}: MySQL environment version does not match")
    if values["declared_image"] != declared_image:
        raise ReleaseEvidenceError(
            f"{manifest_path}: MySQL environment declared image does not match the test manifest"
        )
    resolved = re.fullmatch(
        r"[a-z0-9][a-z0-9._/-]*@sha256:([0-9a-f]{64})",
        values["resolved_image"],
    )
    declared_digest = declared_image.rsplit("@sha256:", 1)[1]
    if resolved is None or resolved.group(1) != declared_digest:
        raise ReleaseEvidenceError(
            f"{manifest_path}: resolved MySQL image digest does not match the declared image"
        )
    return {
        "resolvedImage": values["resolved_image"],
        "environmentSha256": hashlib.sha256(content).hexdigest(),
    }


def load_environment(
    manifest_path: Path,
    filename: str,
    label: str,
    expected_fields: set[str],
) -> tuple[dict[str, str], bytes]:
    """Load one bounded, exact-field environment evidence file."""
    environment_path = manifest_path.parent / filename
    if not environment_path.is_file() or environment_path.is_symlink():
        raise ReleaseEvidenceError(
            f"{manifest_path}: {label} environment evidence is missing or unsafe"
        )
    try:
        content = read_bounded_bytes(environment_path, 4_096)
    except (OSError, ValueError) as failure:
        raise ReleaseEvidenceError(
            f"{manifest_path}: cannot read {label} environment evidence: {failure}"
        ) from failure
    if not content or len(content) > 4_096:
        raise ReleaseEvidenceError(
            f"{manifest_path}: {label} environment evidence must contain 1..4096 bytes"
        )
    try:
        lines = content.decode("utf-8").splitlines()
    except UnicodeDecodeError as failure:
        raise ReleaseEvidenceError(
            f"{manifest_path}: {label} environment evidence must be UTF-8"
        ) from failure
    values: dict[str, str] = {}
    for line in lines:
        key, separator, value = line.partition("=")
        if (
            not separator
            or re.fullmatch(r"[a-z][a-z0-9_]*", key) is None
            or not value.strip()
            or len(value) > 2_048
            or key in values
            or any(character in value for character in "\r\n\0")
        ):
            raise ReleaseEvidenceError(
                f"{manifest_path}: malformed {label} environment evidence"
            )
        values[key] = value
    if set(values) != expected_fields:
        raise ReleaseEvidenceError(
            f"{manifest_path}: {label} environment fields must be exactly "
            f"{sorted(expected_fields)}"
        )
    return values, content


def java_environment(
    manifest_path: Path,
    declared_java: str,
    expected_commit: str,
) -> dict[str, str]:
    """Bind a subject to its exact Java vendor, VM, runtime, OS, and arch."""
    expected_fields = {
        "commit",
        "declared_java",
        "java_runtime_version",
        "java_specification_version",
        "java_vendor",
        "java_vm_name",
        "java_vm_version",
        "os_arch",
        "os_name",
    }
    values, content = load_environment(
        manifest_path,
        "jdk-environment.txt",
        "Java",
        expected_fields,
    )
    if values["commit"] != expected_commit:
        raise ReleaseEvidenceError(
            f"{manifest_path}: Java environment commit does not match"
        )
    if values["declared_java"] != declared_java:
        raise ReleaseEvidenceError(
            f"{manifest_path}: Java environment feature does not match"
        )
    if values["java_specification_version"] != declared_java:
        raise ReleaseEvidenceError(
            f"{manifest_path}: Java specification version does not match"
        )
    if re.fullmatch(
        rf"{re.escape(declared_java)}(?:[.+_-].*)?",
        values["java_runtime_version"],
    ) is None:
        raise ReleaseEvidenceError(
            f"{manifest_path}: Java runtime version does not match"
        )
    return {
        "declaredJava": declared_java,
        "runtimeVersion": values["java_runtime_version"],
        "specificationVersion": values["java_specification_version"],
        "vendor": values["java_vendor"],
        "vmName": values["java_vm_name"],
        "vmVersion": values["java_vm_version"],
        "osName": values["os_name"],
        "osArch": values["os_arch"],
        "environmentSha256": hashlib.sha256(content).hexdigest(),
    }


def build_release_evidence(
    *,
    paths: Iterable[Path],
    commit: str,
    expected_java: Iterable[str],
    expected_postgres: Iterable[str],
    expected_mysql: Iterable[str] = (),
) -> dict[str, object]:
    """Build a complete same-commit release-evidence manifest."""
    if not COMMIT_PATTERN.fullmatch(commit):
        raise ReleaseEvidenceError(
            "commit must be a lowercase 40-character Git SHA"
        )
    java_matrix = normalize_unique(
        expected_java,
        "expected_java",
        re.compile(r"[0-9]+"),
    )
    postgres_matrix = normalize_unique(
        expected_postgres,
        "expected_postgres",
        POSTGRES_VERSION_PATTERN,
    )
    mysql_values = tuple(expected_mysql)
    mysql_matrix = normalize_unique(
        mysql_values,
        "expected_mysql",
        MYSQL_VERSION_PATTERN,
    ) if mysql_values else ()

    input_paths = tuple(sorted({path.resolve() for path in paths}))
    expected_subjects = len(java_matrix) + len(postgres_matrix) + len(mysql_matrix) + 1
    if len(input_paths) != expected_subjects:
        raise ReleaseEvidenceError(
            f"expected {expected_subjects} evidence manifests, "
            f"found {len(input_paths)}"
        )

    subjects: dict[str, dict[str, object]] = {}
    for path in input_paths:
        document, digest = load_document(path)
        subject = validate_test_manifest(
            path,
            document,
            digest,
            commit,
        )
        suite = str(subject["suite"])
        metadata = require_object(subject["metadata"], "metadata", path)
        java = require_text(
            metadata.get("java"),
            "metadata.java",
            path,
            16,
        )
        subject["javaEnvironment"] = java_environment(
            path,
            java,
            commit,
        )

        if suite == "durable-kernel":
            subject_id = f"kernel-java-{java}"
            if java not in java_matrix:
                raise ReleaseEvidenceError(
                    f"{path}: unexpected kernel JDK {java}"
                )
        elif suite == "postgres-contract":
            version = require_text(
                metadata.get("postgres"),
                "metadata.postgres",
                path,
                32,
            )
            if version not in postgres_matrix:
                raise ReleaseEvidenceError(
                    f"{path}: unexpected PostgreSQL version {version}"
                )
            if java != "17":
                raise ReleaseEvidenceError(
                    f"{path}: PostgreSQL contract must use JDK 17"
                )
            subject_id = f"postgres-{version}"
            declared_image = postgres_image(
                metadata,
                version,
                path,
            )
            subject["declaredImage"] = declared_image
            subject.update(
                postgres_environment(
                    path,
                    version,
                    declared_image,
                    commit,
                )
            )
            if int(subject["summary"]["skipped"]) != 0:
                raise ReleaseEvidenceError(
                    f"{path}: PostgreSQL contract must not skip tests"
                )
        elif suite == "mysql-contract":
            version = require_text(metadata.get("mysql"), "metadata.mysql", path, 32)
            if version not in mysql_matrix:
                raise ReleaseEvidenceError(f"{path}: unexpected MySQL version {version}")
            if java != "17":
                raise ReleaseEvidenceError(f"{path}: MySQL contract must use JDK 17")
            subject_id = f"mysql-{version}"
            declared_image = mysql_image(metadata, version, path)
            subject["declaredImage"] = declared_image
            subject.update(mysql_environment(path, version, declared_image, commit))
            if int(subject["summary"]["skipped"]) != 0:
                raise ReleaseEvidenceError(f"{path}: MySQL contract must not skip tests")
        elif suite == "durable-postgres-example":
            if java != "17":
                raise ReleaseEvidenceError(
                    f"{path}: executable example must use JDK 17"
                )
            subject_id = "postgres-example-java-17"
            if int(subject["summary"]["skipped"]) != 0:
                raise ReleaseEvidenceError(
                    f"{path}: executable example must not skip tests"
                )
        else:
            raise ReleaseEvidenceError(
                f"{path}: unexpected evidence suite {suite!r}"
            )

        if subject_id in subjects:
            raise ReleaseEvidenceError(
                f"duplicate evidence subject {subject_id!r}"
            )
        subject.pop("metadata")
        subject["subjectId"] = subject_id
        subjects[subject_id] = subject

    required_ids = {
        *(f"kernel-java-{java}" for java in java_matrix),
        *(f"postgres-{version}" for version in postgres_matrix),
        *(f"mysql-{version}" for version in mysql_matrix),
        "postgres-example-java-17",
    }
    actual_ids = set(subjects)
    if actual_ids != required_ids:
        raise ReleaseEvidenceError(
            "evidence matrix mismatch; missing="
            f"{sorted(required_ids - actual_ids)}, unexpected="
            f"{sorted(actual_ids - required_ids)}"
        )

    ordered_subjects = [subjects[key] for key in sorted(subjects)]
    totals = {
        field: sum(
            int(subject["summary"][field])
            for subject in ordered_subjects
        )
        for field in COUNT_FIELDS
    }
    totals["subjects"] = len(ordered_subjects)
    return {
        "schema": RELEASE_EVIDENCE_SCHEMA,
        "commit": commit,
        "matrix": {
            "java": list(java_matrix),
            "postgres": list(postgres_matrix),
            "mysql": list(mysql_matrix),
            "executableExample": True,
        },
        "summary": totals,
        "subjects": ordered_subjects,
    }


def discover_manifests(root: Path) -> tuple[Path, ...]:
    """Discover test-evidence inputs below a downloaded-artifact root."""
    if not root.is_dir() or root.is_symlink():
        raise ReleaseEvidenceError(
            f"{root}: evidence root must be a real directory"
        )
    resolved_root = root.resolve()
    result: list[Path] = []
    for path in root.glob("**/*test-evidence.json"):
        resolved = path.resolve()
        if (
            not path.is_file()
            or path.is_symlink()
            or not resolved.is_relative_to(resolved_root)
        ):
            raise ReleaseEvidenceError(
                f"{path}: evidence manifest is missing or unsafe"
            )
        result.append(resolved)
    return tuple(sorted(result))


def main(argv: list[str] | None = None) -> int:
    """Validate one fixed-policy suite or aggregate downloaded release inputs."""
    argv = sys.argv[1:] if argv is None else argv
    if argv[:1] == ["suite"]:
        return verify_suite_evidence(argv[1:])
    arguments = parse_args(argv)
    try:
        evidence = build_release_evidence(
            paths=discover_manifests(arguments.evidence_root),
            commit=arguments.commit,
            expected_java=arguments.expected_java,
            expected_postgres=arguments.expected_postgres,
            expected_mysql=arguments.expected_mysql,
        )
        write_evidence(arguments.output, evidence)
    except ReleaseEvidenceError as failure:
        print(
            f"Durable release evidence failed: {failure}",
            file=sys.stderr,
        )
        return 1

    print(
        "Validated Durable release evidence: "
        f"{evidence['summary']}"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
