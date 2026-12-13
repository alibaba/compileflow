const enOperate = {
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
  'monitoring.sectionNavigation': 'Monitoring sections',
  'monitoring.runtimeListRange': '{{start}}–{{end}} of {{total}}',
  'executions.simulateTimeout': 'Simulate a timeout on the first attempt (retry in the ledger)',
  'executions.simulated': 'Simulation recorded',
  'executions.simulationHint':
    'Choose a published version or alias. Simulated results appear in monitoring and logs.',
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
  'executions.title': 'Published executions',
  'executions.description':
    'Execute an immutable Version or an explicit Alias and inspect its persisted invocation.',
  'executions.namespace': 'Workbench namespace: default',
  'executions.attempts':
    'Each submission allows one whole-process attempt. Review side effects before explicitly requeueing a dead letter in the invocation ledger.',
  'executions.submit': 'Execute published flow',
  'executions.ledger': 'Open invocation ledger',
  'executions.reserved': 'Invocation ID allocated. Server acceptance has not yet been confirmed.',
  'executions.observed': 'Persisted invocation found',
  'executions.unknown':
    'Acceptance is uncertain. Query this same invocation ID. A missing record does not prove the original request cannot still be accepted; creating another invocation may repeat its work.',
  'executions.readFailed': 'The latest invocation state could not be confirmed.',
  'executions.query': 'Query this invocation',
  'executions.new': 'Create another execution',
  'executions.response': 'View exact execution response',
  'executions.durable': 'This Server uses Durable. Start a persistent Run from Durable Runs.',

  'durable.loadingList': 'Loading…',
  'durable.refreshingList': 'Refreshing…',
  'durable.noResults': 'No matching records',
  'durable.listUnavailable': 'Could not load records. Please retry.',
  'durable.workUnavailable': 'Could not read active work. The full list is unavailable.',
  'durable.timelineUnavailable': 'Could not read run events.',
  'durable.lastSuccessfulPage':
    'The last successfully read page is shown below. The next page is unavailable.',

  'durable.dueAt': 'Wake / deadline time',
  'durable.requiredFields': 'Complete the required fields',
  'studio.runCenter': 'Releases & execution',
  'studio.durableIntro':
    'Manage versions and deployments, and inspect run progress, active work, and failures.',
  'studio.processIntro':
    'Manage versions and deployments, and inspect invocation results, metrics, and logs.',
  'studio.recentRun': 'Recent run',
  'studio.recentRuns': 'Runs',
  'studio.noRuns': 'No runs yet',
  'studio.signalUnavailable': 'Could not load run status. Refresh the connection to try again.',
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
  'durable.start': 'Start Run',
  'durable.code': 'Process code',
  'durable.version': 'Exact version',
  'durable.status': 'Run status',
  'durable.control': 'Execution control',
  'durable.retryDiagnostic': 'Execution diagnostic',
  'durable.retryReason': 'Cause',
  'durable.retryCode': 'Diagnostic code',
  'durable.retryFaults': 'Consecutive faults',
  'durable.retryObservedAt': 'Observed at',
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
    'The server reported an execution diagnostic. Use the diagnostic code to investigate.',
  'durable.created': 'Time',
  'durable.more': 'Next page',
  'durable.selector': 'Version selector',
  'durable.target': 'Version or Alias',
  'durable.params': 'Input JSON',
  'durable.objectParams': 'Input must be a JSON object',
  'durable.authority':
    'Deployment saves the Alias route. Check the Runs page to see whether a Run started and how far it progressed.',
  'durable.retention':
    'Queries cover retained Runs. A 404 does not prove an ID was never executed; never reuse Run IDs.',
  'durable.ambiguous':
    'If the response is uncertain, query the same Run ID. Start requests are never automatically retried.',
  'durable.unavailable':
    'This Server uses ProcessEngine. Connect to a Server configured for Durable.',
  'durable.loadingCapabilities': 'Reading Server execution capabilities…',
  'durable.previewTitle': 'Durable draft Run',
  'durable.previewExplanation': 'Run this draft and save its progress in the preview environment.',
  'durable.previewDisabled':
    'Durable draft Runs are disabled here. Connect to a separate preview Server with draft Runs enabled.',
  'durable.previewAdmissionDisabled': 'This preview Server is not accepting new Runs.',
  'durable.startPreview': 'Start preview Run',
  'durable.accepted': 'Run created:',
  'durable.reserved': 'Allocated Run ID:',
  'durable.newRun': 'Create another Run',
  'durable.backToRuns': 'Back to Runs',
  'durable.readResult': 'Read result',
  'durable.result': 'Run result',
  'durable.pause': 'Pause',
  'durable.resume': 'Resume',
  'durable.cancel': 'Request cancellation',
  'durable.inline': 'Inline definition',
  'durable.termination': 'Termination intent',
  'durable.active': 'Active work',
  'durable.stopPolicy': 'Stop policy',
  'durable.waitConfirmed': 'Wait for confirmed outcomes',
  'durable.boundedDrain': 'Bounded wait, then end execution',
  'durable.drainDeadline': 'Original drain deadline',
  'durable.unresolvedAtSeal': 'Unresolved operations at execution end',
  'durable.sealHistory':
    'The unresolved count at execution end is historical. Current uncertain outcomes are shown separately and may decrease after verification.',
  'durable.sealedUncertain': 'Execution ended; external outcomes remain uncertain',
  'durable.sealedUncertainExplanation':
    'This status does not prove that external operations were cancelled. Verify the original operations before making related business changes.',
  'durable.unknownEffects': 'Effects with uncertain outcomes',
  'durable.unknownSince': 'External outcome uncertain since',
  'durable.draining': 'Termination is requested; previously issued work is still settling.',
  'durable.kind': 'Kind',
  'durable.element': 'Element',
  'durable.review': 'Review required',
  'durable.actions': 'Actions',
  'durable.resolve': 'Reconcile and resolve',
  'durable.decision': 'Resolution decision',
  'durable.reason': 'Reason',
  'durable.confirmedResult': 'Confirmed successful result JSON',
  'durable.effectExplanation':
    'Verify the external outcome first. Request retry only after confirming non-execution. This does not override Run termination; a terminated Run settles the Effect without re-executing it. The current review revision guards the decision.',
  'durable.controlExplanation':
    'Control requests converge through persisted state. Pause and cancellation do not undo external effects.',
  'durable.outboxExplanation':
    'Only delivery state is shown. Wait capabilities are delivered to backend integrations, never to this browser.',
  'durable.attempts': 'Delivery attempts',
  'durable.timeline': 'Run events',
  'durable.event': 'Event',
  'durable.timelineExplanation':
    'Persisted events in a frozen snapshot, not a complete node trace. Refresh to read a newer snapshot.',
  'durable.actualDefinition': 'Inspect stored root definition and admission origin',
  'durable.rootDefinitionExplanation':
    'This is the stored root Process. Work in called Processes can reuse the same element names; identify an occurrence by its frontier and sequence, or its Effect ID.',
  'durable.occurrence': 'Occurrence · frontier / sequence',
  'durable.reviewRevision': 'Review revision',
  'durable.controlRevision': 'Control revision',
  'durable.operationViewChanged':
    'Run details changed during confirmation. Review the current state and open the operation again.',

  // Process management

  'process.management': 'Processes',

  'process.managementDesc': 'Create, edit, and publish process definitions.',

  'process.publish': 'Publish',

  'process.code': 'Code',

  'process.name': 'Name',

  'process.type': 'Type',

  'process.updatedAt': 'Updated',

  'process.allTypes': 'All types',

  'process.create': 'Create process',

  'process.import': 'Import',

  'process.deleteSuccess': 'Editable draft deleted',

  'process.duplicateSuccess': 'Process duplicated',

  'process.createdBy': 'Created by',

  'process.deleteError': 'Could not delete the process. Try again.',

  'process.duplicateError': 'Could not duplicate the process. Try again.',

  'process.createError': 'Could not create the process. Try again.',

  'process.newProcessDefaultName': 'Untitled process',

  'process.duplicateSuffix': ' (copy)',

  'process.publishSuccess': 'Process published',

  'process.publishError': 'Publication failed. Review the diagnostics.',

  'process.preflightNextSteps':
    'First review node, connection and property checks in the Designer. If the cause is still unclear, ask the host maintainer to reproduce the failure locally with the exact rejected definition, engine configuration and dependencies to obtain detailed diagnostics.',

  'process.importSuccess': 'Process imported',

  'process.importError': 'Import failed. Check the XML and try again.',

  // Monitoring

  'monitoring.partialLoadError': 'Some monitoring sources could not be refreshed',

  'monitoring.partialLoadErrorDescription':
    'Unavailable sources: {{sources}}. Other panels will continue to refresh; affected panels show their latest available data.',

  'monitoring.staleData': 'Could not refresh; showing the latest available data',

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
    'New executions by this Alias will be rejected after routing converges. Published versions and already admitted executions are retained.',
  'deployment.retireSuccess': 'Alias retirement committed',
  'deployment.retireError':
    'Alias retirement could not be confirmed. Review the current route and rollout history.',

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

  'deployment.rollbackSuccess': 'Rolled back',

  'deployment.rollbackConfirm': 'Confirm rollback',

  'deployment.rollbackWarning': 'Restore the baseline version for this deployment?',

  'deployment.routeChanged': 'The active route changed. Deployment data has been refreshed.',

  'deployment.routeSuperseded':
    'A newer deployment changed this route. Further changes are disabled.',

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

  'deployment.abortSuccess': 'Canary aborted',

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
    'Review traffic metrics, adjust the canary weight, promote the candidate, or restore the stable version.',

  'deployment.updateCanary': 'Adjust weight',

  'deployment.canaryUpdated': 'Canary weight updated',

  'deployment.canaryUpdateError': 'Could not update the canary weight.',

  'deployment.evaluateHealth': 'Evaluate health',

  'deployment.healthEvaluationError': 'Could not evaluate canary health.',

  'deployment.health.healthy': 'Canary is healthy',

  'deployment.health.unhealthy': 'Canary is unhealthy',

  'deployment.health.insufficient_data': 'More canary samples are required',

  'deployment.health.candidateSamples': 'Candidate samples',

  'deployment.health.baselineSamples': 'Baseline samples',

  'deployment.health.candidateErrorRate': 'Candidate error rate',

  'deployment.health.candidateP95': 'Candidate P95 latency',

  'deployment.promoteCanary': 'Promote to full traffic',

  'deployment.canaryPromoted': 'Full traffic route committed for candidate',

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

  'deployment.wizard.subtitle': 'Route an alias to a published process version in three steps.',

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

  'deployment.wizard.step2.warningTitle': 'Before changing an active alias',

  'deployment.wizard.step2.warningDesc':
    'Confirm that the selected version is ready for traffic on this alias.',

  'deployment.wizard.confirmTitle': 'Confirm deployment',

  'deployment.wizard.processType': 'Process type',

  'deployment.wizard.readyTitle': 'Ready to deploy',

  'deployment.wizard.readyDesc': 'Review the details above, then deploy.',

  'deployment.wizard.deployFailed':
    'Deployment could not be confirmed. Check the current route or retry without changing the form.',

  'deployment.wizard.routeConflict': 'The active route changed',
  'deployment.wizard.routeConflictDescription':
    'This deployment was not committed. Read the latest route, review it, then confirm deployment again.',
  'deployment.wizard.reloadRoute': 'Read latest route',
  'deployment.wizard.routeReloadFailed':
    'Could not read the route. The original deployment request is retained. Retry reading before confirming.',
  'deployment.wizard.refreshedRouteRevision': 'Current route revision: {{revision}}',
  'deployment.wizard.reviewRefreshedRoute':
    'Review the current route below. No deployment has been submitted; click Deploy to confirm this change.',
  'deployment.wizard.currentStableVersion': 'Current stable version',
  'deployment.wizard.currentCandidateVersion': 'Current candidate version',
  'deployment.wizard.noCandidate': 'No candidate version',
  'deployment.wizard.routeAbsent': 'This alias has no current route. Deployment will create it.',

  'deployment.wizard.deploySuccess': 'Deployed',

  'deployment.wizard.deploySuccessDesc':
    'The deployment of {{process}} to {{alias}} was committed. Runtime routing may still be converging.',

  'deployment.wizard.viewDeployment': 'View deployment',

  'deployment.wizard.continueDeploy': 'Deploy another',

  'deployment.wizard.deploying': 'Deploying…',

  'monitoring.title': 'Monitoring',

  'monitoring.subtitle': 'Execution metrics and runtime health for this Workbench server.',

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

  'monitoring.asyncInvocationQueueTitle': 'Persistent queue for async invocation retries',

  'monitoring.asyncReady': 'Ready',

  'monitoring.asyncOldestReady': 'Longest wait',

  'monitoring.asyncDelayed': 'Delayed',

  'monitoring.asyncRunning': 'Running',

  'monitoring.asyncExpired': 'Expired leases',

  'monitoring.asyncDeadLetters': 'Dead letters',

  'monitoring.asyncWorker': 'Worker',

  'monitoring.asyncLease': 'Lease',

  'monitoring.asyncConcurrency': 'Concurrency limit',

  'monitoring.asyncDeadLettersRequeued': 'Selected redrive requests processed',

  'monitoring.requeueAsyncInvocationDeadLetters': 'Requeue dead-lettered async invocations',

  'monitoring.requeueAsyncDeadLettersConfirm':
    'Requeue these {{count}} async invocation dead letters?',

  'monitoring.requeueAsyncDeadLettersWarning':
    'These invocations may execute business actions again. Only the listed invocations and redrive generations will be submitted. Changed invocations will be skipped.',
  'monitoring.noAsyncDeadLetters': 'No dead-lettered invocations to requeue.',
  'monitoring.asyncRequeuePrepareFailed':
    'Could not load the invocations to review. No redrive was submitted.',
  'monitoring.asyncRequeueConflicts':
    '{{requeued}} requeued; {{conflicts}} changed or unavailable. Review the refreshed state before trying again.',
  'monitoring.invocationRequeueTarget': '{{id}} · redrive generation {{redrive}}',
  'monitoring.invocationRequeueFailed':
    'Redrive was not confirmed. State is being refreshed; review it before submitting again.',

  'monitoring.invocationLedgerEyebrow': 'Persistent async execution',

  'monitoring.invocationLedger': 'Async invocation history',

  'monitoring.invocationLedgerDescription':
    'Review each invocation, its execution attempts, retry decisions, and engine traces.',

  'monitoring.invocationLedgerStale':
    'Could not refresh invocations; showing the latest available data',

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
    '{{total}} total · {{current}}/{{maximum}} this run · {{redrives}} requeues',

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

  'monitoring.runtimeLocalReadyAliases': 'Aliases ready locally',

  'monitoring.runtimePendingAliases': 'Aliases syncing',

  'monitoring.runtimeFailedAliases': 'Aliases with sync errors',

  'monitoring.runtimeDemanded': 'Required versions',

  'monitoring.runtimeBackedOff': 'Versions waiting to retry',

  'monitoring.runtimeAliases': 'Alias sync status',

  'monitoring.runtimeAliasState.local_ready': 'Local ready',

  'monitoring.runtimeAliasState.pending': 'Syncing',

  'monitoring.runtimeAliasState.failed': 'Failed',

  'monitoring.runtimeAliasRevisions': 'target r{{desired}}, local ready r{{localReady}}',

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

  'logs.subtitle': 'Search and review process execution history.',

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

  'logs.purgeWarning': 'Execution logs before the cutoff will be permanently deleted.',

  'logs.purgeConfirm': 'Purge logs',

  'logs.purgeSuccess': 'Purged {{count}} execution logs',

  'logs.purgeFailed': 'Failed to purge logs',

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

  'process.deleteConfirm':
    'Delete this editable draft? Published versions and deployments will remain.',

  // Deployment filters and validation

  'deployment.management': 'Deployments',

  'deployment.managementDesc': 'Manage published versions and their route aliases.',

  'deployment.canaryRange': 'Canary weight must be between 1 and 9,999 basis points.',
  'deployment.canaryInteger': 'Canary weight must be a whole number of basis points.',

  'deployment.canaryRequired': 'Enter a canary traffic weight.',

  'deployment.health.reason.withinThresholds':
    'Canary metrics are within the configured thresholds.',

  'deployment.health.metricsScope': 'Metrics scope',

  'deployment.health.metricsScope.workbench_server': 'This Workbench server',

  'deployment.health.metricsSource': 'Metrics source',

  'deployment.health.metricsSource.execution_logs': 'Execution logs',

  'deployment.deploy': 'Deploy',

  'deployment.searchPlaceholder': 'Search by process code or deployment ID',

  'deployment.filterStatus': 'Status',

  'deployment.filterAlias': 'Alias',

  // Operate overview

  'operate.hourly': '{{total}} calls · {{failed}} failed',
  'operate.noSamples': 'No execution data',
  'operate.canaryShare': '{{share}}% canary',
  'operate.title': 'Operate',

  'operate.subtitle':
    'Manage process versions and releases, monitor execution health, and review logs.',

  'operate.deploy': 'Deploy process',

  'operate.monitor': 'Monitoring',

  'operate.explore': 'Quick access',

  'monitoring.runtimeTopology': 'Runtime topology',

  'monitoring.runtimeTopology.embedded': 'Embedded',

  'monitoring.runtimeTopology.distributed': 'Distributed',

  'operate.processMgmt': 'Processes',

  'operate.processMgmtDesc': 'Browse and manage process definitions.',

  'operate.deployMgmt': 'Deployments',

  'operate.deployMgmtDesc': 'Manage published versions and alias routing.',

  'operate.realtimeMonitor': 'Monitoring',

  'operate.realtimeMonitorDesc': 'Execution status and performance metrics.',

  'operate.logQuery': 'Logs',

  'operate.logQueryDesc': 'Search and review execution logs.',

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
