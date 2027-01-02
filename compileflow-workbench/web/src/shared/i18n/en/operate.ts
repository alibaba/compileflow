const enOperate = {
  'executions.simulateTimeout': 'Simulate a timeout on the first attempt (retry in the ledger)',
  'executions.simulated': 'Simulation recorded',
  'executions.simulationHint':
    'Choose a published version or alias. Simulated results appear in monitoring and logs.',
  'process.demoManagementDesc':
    'Edit drafts, explore simulated releases, or review a local comparison report in your browser.',
  'process.history': 'Version history',
  'process.unpublished': 'Unpublished',
  'process.snapshot': 'Published definition',
  'process.publishFirst': 'Publish this draft to deploy or run a version.',
  'process.publishDraft': 'Publish draft',
  'deployment.needStable': 'Deploy a stable version to this alias before starting a canary.',
  'deployment.activeCanary': 'Promote or abort the active canary before deploying to this alias.',
  'deployment.sameCanary': 'Select a version different from the stable one for the canary.',
  'deployment.health.reason.insufficient': 'Canary sample count is below the configured minimum.',
  'deployment.health.reason.errorRate': 'Canary error rate exceeds the threshold.',
  'deployment.health.reason.latency': 'Canary P95 latency exceeds the threshold.',
  'executions.byAlias': 'Execute by alias',
  'executions.byVersion': 'Execute by version',
  'operate.hourly': '{{total}} calls · {{failed}} failed',
  'operate.noSamples': 'No execution data',
  'operate.canaryShare': '{{share}}% canary',
  'executions.demoLedger': 'Open invocation ledger',
  'deployment.health.demoHealthy': 'Canary is healthy',
  'deployment.health.demoUnhealthy': 'Canary is unhealthy',
  'deployment.demoCanaryUpdated': 'Canary weight updated',

  'executions.title': 'Execute published workflows',
  'executions.description':
    'Run a published version or alias. Use the invocation ID to check whether the request was accepted and inspect its status and result.',
  'executions.namespace': 'Workbench namespace: default',
  'executions.attempts':
    'Each submission allows one whole-flow attempt. Before requeueing a dead letter, check its invocation record and verify any business side effects.',
  'executions.submit': 'Execute published flow',
  'executions.browse': 'Choose',
  'executions.chooseProcess': 'Choose a published flow',
  'executions.chooseVersion': 'Choose a published version',
  'executions.publishedOnly':
    'Only published flows are listed, including flows whose draft has been deleted.',
  'executions.catalogSearch': 'Search by prefix',
  'executions.catalogUnavailable':
    'Could not load published flows or versions. Try again or enter the exact identifier.',
  'executions.catalogEmpty': 'No matching published flows or versions.',
  'executions.moreChoices': 'Load more',

  'executions.ledger': 'View invocation records',
  'executions.reserved': 'Invocation ID assigned. Server acceptance is not yet confirmed.',
  'executions.observed': 'Invocation record found',
  'executions.unknown':
    'Server acceptance is uncertain. Keep querying the same invocation ID. A missing record does not rule out later acceptance; creating another invocation may repeat business operations.',
  'executions.readFailed': 'Could not confirm the latest invocation status.',
  'executions.query': 'Check invocation status',
  'executions.new': 'New invocation',
  'executions.response': 'View execution response',
  'executions.durable': 'This Server uses Durable. Start a persistent Run from Durable Runs.',

  'durable.loadingList': 'Loading…',
  'durable.refreshingList': 'Refreshing…',
  'durable.noResults': 'No matching records',
  'durable.listUnavailable': 'Could not load records. Please retry.',
  'durable.workUnavailable': 'Could not load active work. The full list is not confirmed.',
  'durable.timelineUnavailable': 'Could not read run events.',
  'durable.lastSuccessfulPage':
    'Showing the last loaded page. The next page has not been retrieved yet.',

  'durable.dueAt': 'Wake / deadline time',
  'durable.requiredFields': 'Complete the required fields',
  'durable.lensCallAmbiguity':
    'This flow can call other processes. The current data does not identify which definition owns each occurrence, so node states are not inferred. Use the Active work list below.',

  'durable.lensOccurrenceMissing':
    'The selected occurrence is no longer on this page. That does not establish its outcome. Select another occurrence to inspect.',
  'durable.lensEffectStatus': 'Effect status',
  'durable.lensSelection': 'Selected node details',
  'durable.lensNoNodeEvidence':
    'No confirmed active occurrence for this node on the current page. This does not establish success or failure.',
  'durable.lensWaitReason': 'Active wait',
  'durable.lensTimerReason': 'Active timer',
  'durable.lensEffectReason': 'Active effect',
  'durable.lensEffectOperations': 'Verify the external outcome before resolving an Effect.',
  'durable.lensFrontier': 'Frontier ID',
  'durable.lensSequence': 'Occurrence sequence',
  'durable.lensCreatedAt': 'Created at',
  'durable.lensEffectId': 'Effect ID',
  'durable.lensReadiness': 'Readiness diagnostic',
  'durable.lensDispatchAttempts': 'Dispatch attempts',
  'durable.lensReconcileAttempts': 'Reconciliation attempts',
  'durable.lensNextAttempt': 'Next attempt at',
  'durable.lensReviewAt': 'Review required at',
  'durable.lensTitle': 'Execution view',

  'durable.lensDescription':
    'The definition used by this run and the active occurrences confirmed on this page.',

  'durable.lensFrozen': 'Run definition',

  'durable.lensTopology': 'Workflow diagram',
  'durable.lensContextTopology': 'Selected node and neighbors',

  'durable.lensContextNotice':
    'Showing {{shown}} of {{total}} nodes in this scope: the selected node and some of its immediate neighbors.',

  'durable.lensLocateNode': 'Locate in diagram',

  'durable.lensLocateHint': 'Select a node to inspect its immediate connections.',

  'durable.lensContextEdges': 'Connections: {{shown}} of {{total}}',

  'durable.lensScope': 'Scope',

  'durable.lensRoot': 'Root scope',

  'durable.lensGraphUnavailable':
    'The diagram is unavailable for this definition or scope. The original source is still available below.',

  'durable.lensNeutral':
    'This is not a historical trace. Unhighlighted nodes do not establish an execution outcome.',

  'durable.lensActive': 'Active occurrences',

  'durable.lensRefreshing': 'Refreshing run details…',

  'durable.lensWorkUnavailable':
    'Could not confirm active work, so no node states are highlighted.',

  'durable.lensPageOnly': 'Select an occurrence on this page to locate its node in the diagram.',

  'durable.lensUnmapped': '{{count}} occurrences could not be located in the run definition.',

  'durable.lensNone': 'No active occurrences to locate on this page.',

  'durable.lensLoading': 'Loading the run definition…',

  'studio.runCenter': 'Releases & execution',
  'studio.durableIntro':
    'Manage versions and deployments, and inspect run progress, active work, and failures.',
  'studio.processIntro':
    'Manage versions and deployments, and inspect invocation results, metrics, and logs.',
  'studio.recentRun': 'Recent run',
  'studio.recentRuns': 'Runs',
  'studio.noRuns': 'No runs yet',
  'studio.signalUnavailable': 'Could not load run status. Refresh the connection to try again.',
  'studio.processEvidenceOnly': 'This host uses Durable.',
  'studio.durableEvidenceDescription':
    'Open Durable Runs to inspect events, waits, and results. ProcessEngine invocation metrics and logs do not describe Durable runs.',

  'studio.waits': 'Waits',
  'studio.timers': 'Timers',
  'studio.effects': 'Effects',
  'studio.inspectRun': 'View run details',
  'studio.runStatus.RUNNABLE': 'Runnable',
  'studio.runStatus.RUNNING': 'Running',
  'studio.runStatus.WAITING': 'Waiting',
  'studio.runStatus.SUCCEEDED': 'Succeeded',
  'studio.runStatus.FAILED': 'Failed',
  'studio.runStatus.CANCELLED': 'Cancelled',

  'durable.title': 'Durable Runs',
  'durable.run': 'Run ID',
  'durable.refresh': 'Refresh',
  'durable.start': 'Start run',
  'durable.code': 'Process code',
  'durable.version': 'Exact version',
  'durable.status': 'Run status',
  'durable.control': 'Execution control',
  'durable.retryDiagnostic': 'Execution diagnostic',
  'durable.retryReason': 'Cause',
  'durable.retryCode': 'Diagnostic code',
  'durable.retryFaults': 'Consecutive faults',
  'durable.retryObservedAt': 'Recorded at',
  'durable.retryUnavailable': 'Unavailable',
  'durable.retryTurnFault': 'This execution turn or its commit encountered a fault.',
  'durable.retryContinuationInvalid': 'The saved execution state could not be validated.',
  'durable.retryOccurrenceResultInvalid':
    'A committed Wait, Timer, or Effect result could not be validated.',
  'durable.retryPublicationSealUnsupported':
    'The configured store does not support the early publication seal requested by this execution.',
  'durable.retryPublicationClosed':
    'This execution attempted to append publication records after publication was sealed.',
  'durable.retryUnknown':
    'The server reported an execution fault. Check the diagnostic code for details.',
  'durable.created': 'Created at',
  'durable.more': 'Next page',
  'durable.selector': 'Version selector',
  'durable.target': 'Version or Alias',
  'durable.params': 'Input parameters (JSON)',
  'durable.objectParams': 'Input must be a JSON object',
  'durable.authority':
    'Deployment updates the alias route; it does not start a Run. Use the list to check execution status.',
  'durable.retention':
    'Only retained Runs can be queried. A missing record (404) does not mean the ID was never executed. Do not reuse Run IDs.',
  'durable.ambiguous':
    'The start result is uncertain. Query the same Run ID; start requests are not retried automatically.',
  'durable.unavailable':
    'This server uses ProcessEngine. Connect to a server configured for Durable.',
  'durable.loadingCapabilities': 'Checking server execution capabilities…',
  'durable.previewTitle': 'Durable draft preview',
  'durable.previewExplanation':
    'Run the current draft in the isolated preview environment and persist its progress.',
  'durable.previewDisabled':
    'Durable draft preview is disabled here. Connect to a separate preview server with it enabled.',
  'durable.previewAdmissionDisabled': 'This preview Server is not accepting new Runs.',
  'durable.startPreview': 'Start preview run',
  'durable.accepted': 'Run created:',
  'durable.reserved': 'Allocated Run ID:',
  'durable.newRun': 'New preview',
  'durable.backToRuns': 'Back to runs',
  'durable.readResult': 'Read result',
  'durable.result': 'Run result',
  'durable.pause': 'Pause',
  'durable.resume': 'Resume',
  'durable.cancel': 'Request cancellation',
  'durable.inline': 'Inline definition',
  'durable.termination': 'Termination intent',
  'durable.active': 'Active work',
  'durable.sectionNavigation': 'Run detail navigation',
  'durable.reviewCount': '{{count}} to review',
  'durable.runDetails': 'Run details',
  'durable.stopPolicy': 'Stop policy',
  'durable.waitConfirmed': 'Wait for confirmed outcomes',
  'durable.boundedDrain': 'Bounded wait, then end execution',
  'durable.drainDeadline': 'Original drain deadline',
  'durable.unresolvedAtSeal': 'Unresolved operations at execution end',
  'durable.sealHistory':
    'The unresolved count at execution end is historical. Current uncertain Effects are listed separately and may decrease after reconciliation.',
  'durable.sealedUncertain': 'Execution ended; external outcomes remain uncertain',
  'durable.sealedUncertainExplanation':
    'This status does not prove that external operations were cancelled. Verify the original operations before making related business changes.',
  'durable.unknownEffects': 'Effects with uncertain outcomes',
  'durable.unknownSince': 'Outcome uncertain since',
  'durable.draining': 'Termination requested. Waiting for previously dispatched work to settle.',
  'durable.kind': 'Kind',
  'durable.element': 'Element',
  'durable.review': 'Review required',
  'durable.actions': 'Actions',
  'durable.resolve': 'Reconcile and resolve',
  'durable.decision': 'Resolution decision',
  'durable.decision.CONFIRM_SUCCEEDED': 'Confirm external success',
  'durable.decision.CONFIRM_NOT_EXECUTED_RETRY': 'Confirm not executed and retry',
  'durable.decision.FAIL_RUN': 'Resolve as failed',
  'durable.reason': 'Reason',
  'durable.confirmedResult': 'Confirmed successful result (JSON)',
  'durable.effectExplanation':
    'Verify the external outcome first. Retry only after confirming non-execution. This does not override termination. A terminated Run settles the Effect without running again. The review revision must still match when you submit.',
  'durable.controlExplanation':
    'Pause and cancellation may take time to apply. They do not undo external effects.',
  'durable.outboxExplanation':
    'This shows delivery status only. Wait credentials go to backend integrations, not the browser.',
  'durable.deliveryStatus': 'Delivery status',
  'durable.outboxEventId': 'Event ID',
  'durable.outboxRevision': 'Delivery revision',
  'durable.outboxDecision.RETRY': 'Retry delivery',
  'durable.outboxDecision.ABANDON': 'Abandon delivery',
  'durable.outboxWaitReview':
    'This wait notification can only be retried. Retrying neither reruns the workflow nor completes the wait.',
  'durable.outboxDeliveryReview':
    'This changes message delivery only. It does not restart or cancel the original run.',
  'durable.attempts': 'Delivery attempts',
  'durable.timeline': 'Run events',
  'durable.event': 'Event',
  'durable.timelineExplanation':
    'These are persisted events from this query, not a complete node trace. Refresh to load a newer snapshot.',
  'durable.actualDefinition': 'Run definition and source',
  'durable.rootDefinitionExplanation':
    'This is the root definition used by the run. Called workflows may reuse node names. Identify an occurrence by its Frontier ID and sequence, or by its Effect ID.',
  'durable.occurrence': 'Frontier / occurrence sequence',
  'durable.reviewRevision': 'Review revision',
  'durable.controlRevision': 'Control revision',
  'durable.operationViewChanged':
    'Run state changed during confirmation. Review the latest state before trying again.',

  // Process management

  'process.management': 'Processes',

  'process.managementDesc':
    'Create and edit drafts, check release readiness, and inspect published versions.',

  'process.publish': 'Publish',
  'comparison.title': 'Review changes',
  'comparison.choose': 'Choose report',
  'comparison.replace': 'Replace report',
  'comparison.local':
    'Read JSON locally in this browser (up to 5 MiB). No uploads, workflow runs or publishing changes.',
  'comparison.reading': 'Reading comparison report…',
  'comparison.error': 'Could not read comparison report',
  'comparison.invalid': 'Choose a complete UTF-8 report generated with ./cf compare --json.',
  'comparison.size':
    'The file exceeds 5 MiB. Regenerate it with fewer cases or omit output values.',
  'comparison.example': 'Generate a sample report locally or in CI',
  'comparison.counterexample':
    'Try the same six cases with stricter rules. All six meet expectations, but the business checks find a counterexample. The command writes the report and exits with code 1.',
  'comparison.inputDigests': 'Input file digests · SHA-256',
  'comparison.verify.hint':
    'Choose independently maintained originals (up to 1 MiB each). Files stay in this browser. A match only confirms the digest shown here and does not authenticate the report or approve publication.',
  'comparison.verify.unavailable':
    'To compare local files, use a browser with Web Crypto over HTTPS or on localhost.',
  'comparison.verify.contract': 'Check rules file',
  'comparison.verify.cases': 'Check cases file',
  'comparison.verify.idle': 'Not checked',
  'comparison.verify.reading': 'Checking…',
  'comparison.verify.match': 'Digest matches',
  'comparison.verify.mismatch': 'Digest differs',
  'comparison.verify.oversized': 'File exceeds 1 MiB',
  'comparison.verify.error': 'Could not check file. Select it again.',
  'comparison.casesDigest': 'Regression cases',
  'comparison.overall.PASS': 'Checks passed',
  'comparison.overall.FAIL': 'Checks failed',
  'comparison.overall.INCOMPLETE': 'Checks incomplete',
  'comparison.contract': 'Independent business checks',
  'comparison.noContract':
    'No acceptance rules were provided. Business requirements were not checked.',
  'comparison.ruleCounts': '{{passed}} / {{total}} rules passed',
  'comparison.independent':
    'These checks use separate samples. They do not count toward regression cases or call coverage.',
  'comparison.rule.PASS': 'Passed',
  'comparison.rule.FAIL': 'Failed',
  'comparison.rule.INCOMPLETE': 'Incomplete',
  'comparison.rule.MAX_INCREASE': 'Increase from baseline',
  'comparison.rule.MAX_DECREASE': 'Decrease from baseline',
  'comparison.rule.NON_DECREASING': 'As input increases, the new output must not decrease',
  'comparison.rule.UNCHANGED': 'Must match the baseline',
  'comparison.samples': 'Samples · {{total}}',
  'comparison.violations': 'Violations · {{total}}',
  'comparison.incomplete': 'Incomplete checks · {{total}}',
  'comparison.firstViolation': 'First counterexample · Sample #{{sample}}',
  'comparison.conflictingCases':
    'Case expectations ({{cases}}) conflict with this rule. Confirm the business requirement first.',
  'comparison.firstIncomplete': 'First incomplete check · Sample #{{sample}}',
  'comparison.baselineAtSample': 'Baseline for the current sample',
  'comparison.masked':
    'Values are hidden. To inspect them, rerun with --show-values in an isolated environment.',
  'comparison.reason.NO_OUTPUT': 'Could not get complete output from both versions',
  'comparison.reason.MISSING_FIELD': 'The field is missing from the output',
  'comparison.reason.NOT_NUMERIC': 'The value is nonnumeric or exceeds the supported decimal range',
  'comparison.actions':
    'The built-in demo is safe to try. Comparing your own workflows executes their actions. Use an isolated test environment.',
  'comparison.root': 'Root source digest',
  'comparison.changedCalls': 'Changed call sites',
  'comparison.gaps': 'Coverage gaps',
  'comparison.changed': 'Changed outputs',
  'comparison.checks': 'Passed on both sides',
  'comparison.visible': 'Check names and values before sharing',
  'comparison.hidden': 'Case names and values hidden',
  'comparison.limits':
    'Local preflight and dual-backend runs used the same inputs. These cases cannot establish production coverage or application compatibility.',
  'comparison.calls': 'Child process calls',
  'comparison.toCases': 'Jump to cases',
  'comparison.noCalls': 'No child process calls on either side.',
  'comparison.gateFailed': 'Call coverage check failed. Changed sites missing evidence: {{total}}',
  'comparison.gapsFound': 'Changed sites missing coverage evidence: {{total}}',
  'comparison.gapExplanation':
    'Each changed call site needs a hit on both sides. Added sites only need a hit after the change, removed sites only before.',
  'comparison.evidence':
    'Hits count only cases with verified paths on that side. A hit and an output change in the same case do not establish cause.',
  'comparison.search': 'Search caller, node or child process',
  'comparison.onlyGaps': 'Only coverage gaps',
  'comparison.gap': 'Coverage gap',
  'comparison.hits': 'Hits among verified cases · {{hits}} / {{verified}}',
  'comparison.unknownPaths': 'Unverified paths · {{total}}',
  'comparison.matching': 'Show matching cases',
  'comparison.cases': 'Case results · {{total}} total',
  'comparison.clear': 'Clear call filter',
  'comparison.correlation':
    'Showing cases that hit this call site on either side. A hit does not prove this call caused an output change.',
  'comparison.all': 'All',
  'comparison.unexpected': 'Unexpected results',
  'comparison.unverified': 'Unverified',
  'comparison.noMatch': 'No matches for this filter.',
  'comparison.output.CHANGED': 'Output changed',
  'comparison.output.UNCHANGED': 'Output unchanged',
  'comparison.output.INCOMPLETE': 'Output unverified',
  'comparison.before': 'Before',
  'comparison.after': 'After',
  'comparison.CHANGED': 'Changed',
  'comparison.UNCHANGED': 'Unchanged',
  'comparison.ADDED': 'Added',
  'comparison.REMOVED': 'Removed',
  'comparison.PASS': 'Passed',
  'comparison.OUTPUT_MISMATCH': 'Output mismatch',
  'comparison.EXECUTION_FAILED': 'Execution failed',
  'comparison.TRIGGER': 'Awaiting trigger',
  'comparison.INVALID_OUTPUT': 'Invalid output',
  'comparison.MODES_DISAGREE': 'Backends disagree',
  'comparison.hit': 'Hit',
  'comparison.notHit': 'Not hit',
  'comparison.absent': 'No call',
  'comparison.showFields': 'View field changes',
  'comparison.hideFields': 'Hide field changes',
  'comparison.missing': 'Field absent',

  'publicationCheck.title': 'Publication check',
  'publicationCheck.readOnly': 'This check does not publish a version or change any routes.',
  'publicationCheck.revision': 'Draft revision',
  'publicationCheck.pending': 'Checking the draft and its child process versions…',
  'publicationCheck.passed': 'Publication check passed',
  'publicationCheck.existing': 'This publication request already has a saved version.',
  'publicationCheck.readiness':
    'Verify runtime readiness separately. This check does not confirm installation or routing.',
  'publicationCheck.saved': 'Saved version',
  'publicationCheck.planned': 'Proposed version',
  'publicationCheck.noBindings': 'This version has no child process calls.',
  'publicationCheck.failed': 'Could not confirm publication readiness',
  'publicationCheck.stale': 'The draft has changed. Refresh the list and check the new revision.',
  'publicationCheck.exactVersion':
    'Select an exact published version for the child process. A classpath reference cannot be published.',
  'publicationCheck.missingDependency':
    'The specified child process version was not found. Publish the child first or select an existing version in this namespace.',
  'publicationCheck.dependency': 'Child process · {{dependency}}',
  'publicationCheck.unsupported': 'This server does not support publication checks.',
  'publicationCheck.unverified':
    'No verified result is available for this revision. Refresh the list and try again. If this persists, check that the server supports publication checks.',
  'publicationCheck.reload': 'Refresh draft list',
  'publicationCheck.back': 'Back to drafts',

  'process.code': 'Code',

  'process.name': 'Name',

  'process.type': 'Type',

  'process.updatedAt': 'Updated',

  'process.allTypes': 'All types',

  'process.create': 'Create process',

  'process.import': 'Import',

  'process.deleteSuccess': 'Draft deleted',

  'process.duplicateSuccess': 'Process duplicated',

  'process.createdBy': 'Created by',

  'process.deleteError':
    'Draft deletion could not be confirmed. Refresh the list before trying again.',

  'process.duplicateError':
    'Could not confirm the duplicate. Refresh the list before trying again.',

  'process.createError': 'Could not confirm creation. Refresh the list before trying again.',

  'process.newProcessDefaultName': 'Untitled process',

  'process.duplicateSuffix': ' (copy)',

  'process.publishSuccess': 'Process published',

  'process.projectionPending': 'Version saved. Artifact projection is incomplete.',
  'process.projectionRetry':
    'Retry publication of this draft revision on this page to reuse the saved version. Wait for projection to complete before changing the route.',
  'process.publishCommitted': 'Version saved. Check runtime readiness.',
  'process.publishUnknown': 'Publication could not be confirmed.',
  'process.publishRecovery':
    'Check published versions. Publishing the same draft revision again retries the original request.',
  'process.discardPending': 'Forget request',
  'process.discardPendingWarning':
    'This does not cancel a saved version. Publishing this revision again may create another version.',
  'process.publishError': 'Publication failed. Review the diagnostics.',

  'process.preflightNextSteps':
    'Check nodes, connections, and properties in the designer. If the cause is unclear, ask the host maintainer to reproduce it using the same rejected definition, engine configuration, and dependencies.',

  'process.importSuccess': 'Process imported',

  'process.importError': 'Import failed. Check the XML and try again.',

  // Monitoring

  'monitoring.partialLoadError': 'Some monitoring sources could not be refreshed',

  'monitoring.partialLoadErrorDescription':
    'Unavailable: {{sources}}. Other panels continue to refresh. Affected panels retain their last loaded data.',

  'monitoring.staleData': 'Refresh failed. Showing the last loaded data.',

  'monitoring.source.metrics': 'execution metrics',

  'monitoring.source.trends': 'execution trends',

  'monitoring.source.topProcesses': 'top processes',

  'monitoring.source.errors': 'recent errors',

  'monitoring.source.versionDistribution': 'version distribution',

  'monitoring.source.deployRuntime': 'deployment runtime',

  'monitoring.source.routingOutboxControl': 'deployment delivery queue',

  'monitoring.source.asyncHealth': 'async invocation queue',

  // Deployment management

  'deployment.processName': 'Process',

  'deployment.version': 'Version',

  'deployment.alias': 'Alias',

  'deployment.alias.dev': 'Development (DEV)',

  'deployment.alias.staging': 'Staging (STAGING)',

  'deployment.alias.production': 'Production (PRODUCTION)',

  'deployment.loadDetailError': 'Could not load deployment details.',

  'deployment.operation': 'Operation',

  'deployment.operation.deploy': 'Deploy',

  'deployment.operation.rollback': 'Rollback',
  'deployment.operation.retire': 'Retire Alias',
  'deployment.retiredAlias': 'Retired',
  'deployment.retireAlias': 'Retire Alias',
  'deployment.retireConfirm': 'Retire this Alias?',
  'deployment.retireWarning':
    'Once retirement takes effect, new executions through this alias are rejected. Published versions and admitted executions are retained.',
  'deployment.retireSuccess': 'Alias retirement committed',
  'deployment.retireError':
    'Alias retirement is not confirmed. Check the current route and deployment history.',

  'deployment.strategy': 'Strategy',

  'deployment.strategy.all_at_once': 'All at once',

  'deployment.strategy.canary': 'Canary rollout',

  'deployment.status': 'Status',

  'deployment.detail': 'Deployment details',

  'deployment.baselineVersion': 'Baseline version',

  'deployment.baseRouteRevision': 'Starting route revision',

  'deployment.routeRevision': 'Applied route revision',

  'deployment.deployedAt': 'Deployed at',

  'deployment.newDeployment': 'New deployment',

  'deployment.deploySuccess': 'Deployed',

  'deployment.rollback': 'Rollback',

  'deployment.rollbackSuccess': 'Rollback route committed',

  'deployment.rollbackConfirm': 'Confirm rollback',

  'deployment.rollbackWarning': 'Restore the baseline version for this deployment?',

  'deployment.routeChanged': 'The active route changed. Deployment data has been refreshed.',

  'deployment.routeSuperseded':
    'A newer deployment changed the route. This deployment can no longer be changed.',

  'deployment.abortMissingBaseline':
    'Cannot abort the canary because its baseline version is unavailable.',

  'deployment.rollbackMissingBaseline':
    'Cannot roll back because the baseline version is unavailable.',

  'deployment.routeControl': 'Route control',

  'deployment.rollbackHint':
    'Rollback creates a deployment record and restores the baseline version.',

  'deployment.partialRefresh':
    'The operation completed, but route or event data could not be refreshed.',

  'deployment.abort': 'Abort canary',

  'deployment.abortSuccess': 'Canary abort committed',

  'deployment.abortConfirm': 'Abort canary',

  'deployment.abortWarning': 'Stop the canary and return all traffic to the stable version?',

  'deployment.processCode': 'Process code',

  'deployment.selectProcessPlaceholder': 'Select a process',

  'deployment.canaryWeightBps': 'Canary traffic weight',

  'deployment.notes': 'Notes',

  'deployment.notesPlaceholder': 'Add a deployment note…',

  'deployment.status.in_progress': 'In progress',

  'deployment.status.completed': 'Completed',

  'deployment.status.aborted': 'Aborted',

  'deployment.history': 'Deployment history',

  'deployment.noEvents': 'No deployment events',

  'deployment.event.CANARY_STARTED': 'Canary started',

  'deployment.event.COMPLETED': 'Deployment completed',

  'deployment.event.CANARY_WEIGHT_UPDATED': 'Canary weight updated',

  'deployment.event.PROMOTED': 'Promoted to full traffic',

  'deployment.event.ABORTED': 'Canary aborted',
  'deployment.event.RETIRED': 'Alias retired',

  'deployment.event.enteredPhase': 'Status changed to {{phase}}',

  'deployment.event.phaseTransition': '{{from}} → {{to}}',

  'deployment.event.targetWeight': 'Configured target weight: {{weight}}%',

  'deployment.event.actor': 'Changed by: {{actor}}',

  'deployment.phase.in_progress': 'In progress',

  'deployment.phase.completed': 'Completed',

  'deployment.phase.aborted': 'Aborted',

  'deployment.canaryControl': 'Canary release',

  'deployment.canaryControlHint':
    'Review canary metrics, adjust candidate traffic, or move all traffic to the candidate or stable version.',

  'deployment.updateCanary': 'Adjust weight',

  'deployment.canaryUpdated': 'Canary weight change committed',

  'deployment.canaryUpdateError': 'Could not update the canary weight.',

  'deployment.evaluateHealth': 'Evaluate health',

  'deployment.healthEvaluationError': 'Could not evaluate canary health.',

  'deployment.health.healthy': 'Canary health check passed',

  'deployment.health.unhealthy': 'Canary health check failed',

  'deployment.health.insufficient_data': 'Insufficient canary samples',

  'deployment.health.candidateSamples': 'Candidate samples',

  'deployment.health.baselineSamples': 'Baseline samples',

  'deployment.health.candidateErrorRate': 'Candidate error rate',

  'deployment.health.candidateP95': 'Candidate P95 latency',

  'deployment.promoteCanary': 'Promote to full traffic',

  'deployment.canaryPromoted': 'Full-traffic route committed for the candidate',

  'deployment.commitPending': 'Route saved. Check the current route and runtime readiness.',
  'deployment.commitUnknown':
    'Route change unconfirmed. Check deployment history and the current route before retrying.',
  'deployment.canaryPromoteError': 'Could not promote the candidate.',

  'deployment.promoteConfirm': 'Confirm full rollout',

  'deployment.promoteWarning.healthy':
    'The latest health evaluation passed. Move all traffic to the candidate version?',

  'deployment.promoteWarning.unhealthy':
    'The latest health evaluation failed. Continue and move all traffic to the candidate version?',

  'deployment.promoteWarning.insufficient_data':
    'The latest evaluation does not have enough samples. Promote the candidate anyway?',

  'deployment.promoteWarning.notEvaluated':
    'The current candidate has not been evaluated. Promote it anyway?',

  // Deployment wizard

  'deployment.wizard.title': 'Deploy',

  'deployment.wizard.subtitle':
    'Choose a published version, configure its alias route, then review and deploy.',

  'deployment.wizard.selectProcess': 'Select process',

  'deployment.wizard.selectAlias': 'Select alias',

  'deployment.wizard.confirm': 'Review',

  'deployment.wizard.step1.desc': 'Choose the process to deploy',

  'deployment.wizard.step2.desc': 'Choose the route alias',

  'deployment.wizard.step3.desc': 'Review and deploy',

  'deployment.wizard.selectProcessLabel': 'Process',

  'deployment.wizard.selectProcessRequired': 'Select a process to deploy',

  'deployment.wizard.versionRequired': 'Select a published version',

  'deployment.wizard.versionPlaceholder': 'Select a published version',

  'deployment.wizard.noPublishedVersions': 'No published versions',

  'deployment.wizard.versionLoadFailed': 'Could not load published versions',

  'deployment.wizard.selectAliasRequired': 'Enter a route alias',

  'deployment.wizard.selectAliasPlaceholder': 'Alias',

  'deployment.wizard.aliasInvalid':
    'Use 1–64 letters, digits, dots, underscores, or hyphens; start with a letter or digit.',

  'deployment.wizard.step1.hint': 'Make sure the process has been tested before deployment.',

  'deployment.wizard.step2.warningTitle': 'This alias may be in use',

  'deployment.wizard.step2.warningDesc':
    'Make sure this version is ready to handle the alias traffic.',

  'deployment.wizard.confirmTitle': 'Confirm deployment',

  'deployment.wizard.processType': 'Process type',

  'deployment.wizard.readyTitle': 'Ready to deploy',

  'deployment.wizard.readyDesc':
    'Review the version, alias, and traffic allocation before deploying.',

  'deployment.wizard.deployFailed':
    'Deployment result is uncertain. Check the current route or retry without changing the form.',

  'process.preflightNode': 'Node: {{nodeId}}',
  'process.preflightLocate': 'Locate {{nodeId}} in designer',
  'process.preflightField': 'Field: {{fieldPath}}',

  'publishedVersion.review': 'Review version',
  'publishedVersion.title': 'Published version: {{code}} @ {{version}}',
  'publishedVersion.immutable':
    'This published version is immutable. Later draft or alias changes do not affect it.',
  'publishedVersion.digest': 'Artifact digest',
  'publishedVersion.publishedAt': 'Published at',
  'publishedVersion.publishedBy': 'Published by',
  'publishedVersion.sourceRevision': 'Draft revision at publication',
  'publishedVersion.noSourceRevision': 'Not recorded',
  'publishedVersion.changelog': 'Release notes',
  'publishedVersion.topology': 'Workflow diagram (read-only)',
  'publishedVersion.callBindings': 'Pinned child process calls',
  'publishedVersion.source': 'Published XML source',
  'publishedVersion.unavailable': 'Could not load or verify this version. Try again.',
  'publishedVersion.demoUnavailable': 'Published source is not available in demo mode.',
  'deployment.wizard.routeReview': 'Review current route',
  'deployment.wizard.routeReading': 'Loading current route…',
  'deployment.wizard.initialRouteFailed':
    'Could not read the current route. Retry before confirming deployment.',
  'deployment.wizard.submittedRoute':
    'This is the route revision used for the submitted request. If the outcome is uncertain, retrying uses the same request.',
  'deployment.wizard.currentCandidateWeight': 'Current candidate weight',
  'deployment.wizard.targetStableVersion': 'Stable version after change',
  'deployment.wizard.targetCandidateVersion': 'Candidate version after change',
  'deployment.wizard.targetCandidateWeight': 'Candidate weight after change',
  'deployment.wizard.canaryNeedsStable':
    'Canary rollout requires a stable version. For the first deployment to this alias, choose All at once.',

  'deployment.wizard.notCommitted':
    'This attempt did not commit. Check earlier requests before retrying.',
  'deployment.wizard.originalRoute': 'Original request revision {{revision}}',
  'deployment.wizard.retryReceipt': 'Retrieve deployment',
  'deployment.wizard.alreadyStable': 'This version already receives all traffic for this alias.',
  'deployment.wizard.routeConflict': 'The active route changed',
  'deployment.wizard.routeConflictDescription':
    'The route changed, so this deployment was not committed. Load and review the latest route before deploying.',
  'deployment.wizard.reloadRoute': 'Refresh route',
  'deployment.wizard.routeReloadFailed':
    'Could not read the route. No new deployment was submitted. Retry reading before confirming.',
  'deployment.wizard.refreshedRouteRevision': 'Current route revision: {{revision}}',
  'deployment.wizard.reviewRefreshedRoute':
    'Review the latest route below. The change is submitted only when you click Deploy.',
  'deployment.wizard.currentStableVersion': 'Current stable version',
  'deployment.wizard.currentCandidateVersion': 'Current candidate version',
  'deployment.wizard.noCandidate': 'No candidate version',
  'deployment.wizard.routeAbsent': 'This alias has no route yet. Deployment will create one.',

  'deployment.wizard.deploySuccess': 'Deployment submitted',

  'deployment.wizard.deploySuccessDesc':
    'The route change for {{process}} to {{alias}} is committed. Execution nodes may not all be ready yet.',

  'deployment.wizard.viewDeployment': 'View deployment',

  'deployment.wizard.continueDeploy': 'Deploy another',

  'deployment.wizard.deploying': 'Deploying…',

  'monitoring.sectionNavigation': 'Monitoring sections',
  'monitoring.title': 'Monitoring',

  'monitoring.subtitle':
    'Inspect invocation counts, failure rates, task backlog, and deployment status.',

  'monitoring.totalExecutions': 'Executions',

  'monitoring.successExecutions': 'Succeeded',

  'monitoring.failedExecutions': 'Failed',

  'monitoring.successRate': 'Success rate',

  'monitoring.executionTrends': 'Trends',

  'monitoring.topProcesses': 'Process ranking',

  'monitoring.recentErrors': 'Recent errors',

  'monitoring.noData': 'No data',

  'monitoring.noErrors': 'No errors',

  'monitoring.success': 'Success',

  'monitoring.failed': 'Failed',

  'monitoring.opsControlPlane': 'Operations',

  'monitoring.opsActionFailed': 'Operation failed',

  'monitoring.opsRefreshFailed': 'Operation completed, but status could not be refreshed',

  'monitoring.deploymentOutbox': 'Deployment delivery queue',

  'monitoring.deploymentRunning': 'Deployment delivery is running',

  'monitoring.deploymentStopped': 'Deployment delivery is stopped',

  'monitoring.outboxPending': 'Pending',

  'monitoring.outboxProcessing': 'Processing',

  'monitoring.outboxExpiredClaims': 'Expired claims',

  'monitoring.outboxDeadLetters': 'Dead letters',

  'monitoring.dispatcherRunning': 'Delivery worker',

  'monitoring.deploymentDeadLettersRequeued': 'Dead-lettered deployment tasks requeued',

  'monitoring.requeueDeploymentDeadLetters': 'Requeue dead-lettered deployment tasks',

  'monitoring.requeueDeploymentDeadLettersConfirm': 'Requeue all deployment dead letters?',

  'monitoring.requeueDeploymentDeadLettersWarning':
    'These deployment tasks will be attempted again.',

  'monitoring.asyncInvocationQueue': 'Async invocation queue',

  'monitoring.asyncInvocationQueueTitle': 'Persistent async invocation retry queue',

  'monitoring.asyncReady': 'Ready',

  'monitoring.asyncOldestReady': 'Longest wait',

  'monitoring.asyncDelayed': 'Delayed',

  'monitoring.asyncRunning': 'Running',

  'monitoring.asyncExpired': 'Expired leases',

  'monitoring.asyncDeadLetters': 'Dead letters',

  'monitoring.asyncWorker': 'Worker',

  'monitoring.asyncLease': 'Lease',

  'monitoring.asyncConcurrency': 'Concurrency limit',

  'monitoring.asyncDeadLettersRequeued': 'Requeue requests processed for the selected invocations',

  'monitoring.requeueAsyncInvocationDeadLetters': 'Requeue dead-lettered async invocations',

  'monitoring.requeueAsyncDeadLettersConfirm':
    'Requeue these {{count}} async invocation dead letters?',

  'monitoring.requeueAsyncDeadLettersWarning':
    'These invocations may repeat business operations. Only the listed invocations and redrive generations are submitted. Changed invocations are skipped.',
  'monitoring.noAsyncDeadLetters': 'No dead-lettered invocations to requeue.',
  'monitoring.asyncRequeuePrepareFailed':
    'Could not load the invocations for review. No requeue request has been submitted.',
  'monitoring.asyncRequeueConflicts':
    '{{requeued}} requeued; {{conflicts}} changed or unavailable. Review the current state before trying again.',
  'monitoring.invocationRequeueTarget': '{{id}} · redrive generation {{redrive}}',
  'monitoring.invocationRequeueFailed':
    'Requeue result is uncertain. Refreshing state; review it before submitting again.',

  'monitoring.invocationLedgerEyebrow': 'Persistent async execution',

  'monitoring.invocationLedger': 'Async invocation history',

  'monitoring.invocationLedgerDescription':
    'Inspect invocation attempts, retry decisions, and engine traces.',

  'monitoring.invocationLedgerStale':
    'Could not refresh invocations. Showing the last loaded data.',

  'monitoring.invocationProcessFilter': 'Process code',

  'monitoring.invocationStatusFilter': 'Invocation status',

  'monitoring.invocationProcess': 'Process',

  'monitoring.invocationId': 'Invocation ID',

  'monitoring.invocationTraceId': 'Trace ID',

  'monitoring.invocationStatus': 'Status',

  'monitoring.invocationStatus.queued': 'Queued',

  'monitoring.invocationStatus.running': 'Running',

  'monitoring.invocationStatus.succeeded': 'Succeeded',

  'monitoring.invocationStatus.dead_letter': 'Dead letter',

  'monitoring.invocationAttempts': 'Execution attempts',

  'monitoring.invocationAttemptSummary':
    '{{total}} attempts · {{current}}/{{maximum}} this generation · {{redrives}} requeues',

  'monitoring.invocationVersion': 'Effective version',

  'monitoring.invocationUpdatedAt': 'Updated',

  'monitoring.invocationDetail': 'Async invocation detail',

  'monitoring.invocationDetailFailed': 'Could not load invocation details',

  'monitoring.invocationAttemptHistory': 'Execution history',

  'monitoring.invocationAttemptGeneration': 'Requeues: {{redrive}} · Attempt: {{attempt}}',

  'monitoring.invocationWorker': 'Worker',

  'monitoring.invocationStartedAt': 'Started',

  'monitoring.invocationFinishedAt': 'Finished',

  'monitoring.invocationNextAttemptAt': 'Next attempt',

  'monitoring.invocationDuration': 'Duration',

  'monitoring.invocationAttemptFailed': 'Execution attempt failed',

  'monitoring.invocationOutcome.running': 'Running',

  'monitoring.invocationOutcome.succeeded': 'Succeeded',

  'monitoring.invocationOutcome.failed': 'Failed',

  'monitoring.invocationOutcome.lease_expired': 'Lease expired',

  'monitoring.invocationDisposition.succeeded': 'Completed',

  'monitoring.invocationDisposition.retry_scheduled': 'Retry scheduled',

  'monitoring.invocationDisposition.dead_lettered': 'Moved to dead-letter queue',

  'monitoring.noInvocations': 'No async invocations',

  'monitoring.noInvocationAttempts': 'No execution attempts',

  'monitoring.requeueInvocation': 'Requeue',

  'monitoring.invocationRequeued': 'Invocation requeued',

  'monitoring.invocationRequeueConfirm': 'Requeue this dead-lettered invocation?',

  'monitoring.invocationRequeueWarning':
    'Resolve the underlying issue first. Requeuing uses at-least-once delivery and may repeat external operations.',

  'monitoring.statusUnavailable': 'Status unavailable',

  'monitoring.unavailable': 'Unavailable',

  'monitoring.runtimeStatus.healthy': 'Healthy',

  'monitoring.runtimeStatus.degraded': 'Degraded',

  'monitoring.runtimeStatus.down': 'Down',

  'monitoring.runtimeStatus.stopped': 'Stopped',

  'monitoring.runtimeStatus.unavailable': 'Unavailable',

  'monitoring.deployRuntime': 'Deployment runtime',

  'monitoring.deployRuntimeLocalNode': 'Local node diagnostics',

  'monitoring.deployRuntimeAvailable': 'Runtime hot deploy is available',

  'monitoring.deployRuntimeUnavailable': 'Runtime hot deploy is unavailable',

  'monitoring.runtimeStarted': 'Started',

  'monitoring.runtimeInflight': 'Concurrent installs',

  'monitoring.runtimeDesiredAliases': 'Target aliases',

  'monitoring.runtimeLocalReadyAliases': 'Aliases ready on this node',

  'monitoring.runtimePendingAliases': 'Aliases syncing',

  'monitoring.runtimeFailedAliases': 'Aliases with sync errors',

  'monitoring.runtimeDemanded': 'Required versions',

  'monitoring.runtimeBackedOff': 'Versions waiting to retry',

  'monitoring.runtimeListRange': '{{start}}–{{end}} of {{total}}',

  'monitoring.runtimeAliases': 'Alias sync status',

  'monitoring.runtimeAliasState.local_ready': 'Ready on this node',

  'monitoring.runtimeAliasState.pending': 'Syncing',

  'monitoring.runtimeAliasState.failed': 'Failed',

  'monitoring.runtimeAliasRevisions': 'Target r{{desired}}, ready on this node r{{localReady}}',

  'monitoring.runtimeDemandedList': 'Required versions',

  'monitoring.runtimeBackedOffList': 'Waiting to retry',

  'monitoring.runtimeDeployedList': 'Installed locally',

  'monitoring.versionDistribution': 'Version distribution',

  'monitoring.version': 'Version',

  'monitoring.timeRange.1h': '1h',
  'monitoring.timeRangeLabel': 'Time range',

  'monitoring.timeRange.6h': '6h',

  'monitoring.timeRange.24h': '24h',

  'monitoring.timeRange.7d': '7d',

  'monitoring.timeRange.30d': '30d',

  // Operate Module - Logs

  'logs.title': 'Logs',

  'logs.subtitle': 'Filter logs by flow, time, and status to inspect results and failures.',

  'logs.namespace': 'Namespace',

  'logs.requestedVersion': 'Requested version',

  'logs.effectiveVersion': 'Effective version',

  'logs.routingSource': 'Routing source',

  'logs.routingSource.alias': 'Alias route',

  'logs.routingSource.version': 'Explicit version',

  'logs.routingSource.definition': 'Current definition',

  'logs.routeAlias': 'Route alias',

  'logs.routeRevision': 'Route revision',

  'logs.endTime': 'Ended',

  'logs.dateRange': 'Execution date range',

  'logs.startDatePlaceholder': 'Start date',

  'logs.endDatePlaceholder': 'End date',

  'logs.processCode': 'Process code',

  'logs.invocationId': 'Invocation ID',

  'logs.traceId': 'Trace ID',

  'logs.status': 'Status',

  'logs.duration': 'Duration',

  'logs.startTime': 'Started',

  'logs.searchPlaceholder': 'Search logs…',

  'logs.selectStatus': 'Select status',

  'logs.export': 'Export',

  'logs.purge': 'Purge logs',

  'logs.purgeTitle': 'Purge historical execution logs',

  'logs.purgeBefore': 'Purge logs before this time',

  'logs.purgeWarning':
    'This permanently deletes execution logs before the cutoff and cannot be undone.',

  'logs.purgeConfirm': 'Purge logs',

  'logs.purgeSuccess': 'Purged {{count}} execution logs',

  'logs.purgeFailed':
    'Cleanup interrupted. Confirmed deletions in this attempt: {{count}}. The last batch is unconfirmed. Check the refreshed list before retrying.',

  'logs.noData': 'No execution logs',

  // Shared filters

  'filters.clear': 'Clear filters',

  'filters.active': 'Active filters:',

  'filters.difficulty': 'Difficulty',

  'filters.category': 'Category',

  'filters.search': 'Search',

  'filters.resultCount': '{{count}} examples found',

  // Sorting

  'sort.name': 'Name',

  'sort.difficulty': 'Difficulty',

  'sort.duration': 'Duration',

  // Log details

  'logs.detail': 'Log detail',

  'logs.errorCode': 'Error code',

  'logs.errorMessage': 'Error message',

  'logs.exportSuccess': 'Exported',

  'logs.status.success': 'Success',

  'logs.status.failed': 'Failed',

  // Process actions

  'process.searchPlaceholder': 'Search processes…',

  'process.deleteConfirm': 'Delete this draft? Published versions and deployments will remain.',

  // Deployment filters and validation

  'deployment.management': 'Deployments',

  'deployment.managementDesc':
    'Review versions, aliases, and traffic allocation. Track deployments and route changes.',

  'deployment.canaryRange': 'Canary weight must be between 1 and 9,999 basis points.',
  'deployment.canaryInteger': 'Canary weight must be a whole number of basis points.',

  'deployment.canaryRequired': 'Enter a canary traffic weight.',

  'deployment.health.reason.withinThresholds': 'Canary metrics meet the configured thresholds.',

  'deployment.health.metricsScope': 'Metrics scope',

  'deployment.health.metricsScope.workbench_server': 'This Workbench server',

  'deployment.health.metricsSource': 'Metrics source',

  'deployment.health.metricsSource.execution_logs': 'Execution logs',

  'deployment.deploy': 'Deploy',

  'deployment.searchPlaceholder': 'Search by process code or deployment ID',

  'deployment.filterStatus': 'Status',

  'deployment.filterAlias': 'Alias',

  // Operate overview

  'operate.title': 'Operate',

  'operate.subtitle': 'Manage versions and deployments, and inspect execution records and status.',

  'operate.deploy': 'Deploy process',

  'operate.monitor': 'Monitoring',

  'operate.explore': 'Operations',

  'monitoring.runtimeTopology': 'Runtime topology',

  'monitoring.runtimeTopology.embedded': 'Embedded',

  'monitoring.runtimeTopology.distributed': 'Distributed',

  'operate.processMgmt': 'Processes',

  'operate.processMgmtDesc': 'Edit drafts, check release readiness, and view published versions.',

  'operate.deployMgmt': 'Deployments',

  'operate.deployMgmtDesc':
    'Deploy published versions to aliases, manage canary traffic, and switch versions.',

  'operate.realtimeMonitor': 'Monitoring',

  'operate.realtimeMonitorDesc': 'View invocation metrics, task backlog, and deployment status.',

  'operate.logQuery': 'Logs',

  'operate.logQueryDesc': 'Find execution logs by flow, time, or status.',

  'operate.processesWithAliases': 'Processes with aliases',

  'operate.unit.process': '',

  'operate.unit.items': '',

  'operate.unit.times': '',

  'operate.processExecutions': 'Executions (last 24 hours)',

  'operate.successRate': 'Success rate',

  'operate.failedExecutions': 'Failures',

  'operate.recentDeploys': 'Recent deployments',

  'operate.noRecentDeployments': 'No deployments yet',

  'operate.recentDeploymentsUnavailable': 'Recent deployments unavailable',

  'operate.viewAll': 'View all',

  'operate.deploying': 'Deploying',

  'operate.failed': 'Failed',

  'operate.pending': 'Pending',

  // Monitoring error details

  'monitoring.errorCount': 'Count',

  'monitoring.lastOccurred': 'Last seen',

  // Designer

  'process.editInDesigner': 'Edit in designer',
} as const

export default enOperate
