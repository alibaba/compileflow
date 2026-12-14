import type {
  DurableDefinition,
  DurableResult,
  DurableRun,
  DurableWork,
} from '@/shared/api/durable'
import type { ExecutionCapabilities } from '@/shared/api/execution'

import type {
  CanaryHealthEvaluationResponse,
  Deployment,
  DeploymentControlHealth,
  DeploymentEvent,
  DeploymentEventListResponse,
  DeploymentListResponse,
  DeploymentRoute,
  RequeueDeploymentDeadLettersResponse,
} from './deployContract'
import type { ExecutionResponse } from './executionContract'
import type { components, paths } from './generated/workbenchServerOpenApi'
import type {
  AsyncInvocationAttempt,
  AsyncInvocationAttemptListResponse,
  AsyncInvocationDeadLetterRequeueResponse,
  AsyncInvocationHealth,
  AsyncInvocationListResponse,
  AsyncInvocationResponse,
  AsyncInvocationSummary,
  DeploymentRuntimeAvailableDiagnostics,
  ExecutionLog,
  LogListResponse,
  MonitoringMetrics,
} from './runtimeContract'

type Schemas = components['schemas']
type Operations = paths
// Unsupported OpenAPI verbs are emitted as optional never, so keyof alone is insufficient.
type Supports<Path extends keyof Operations, Method extends keyof Operations[Path]> = [
  NonNullable<Operations[Path][Method]>,
] extends [never]
  ? false
  : true
type DeploymentRuntimeAliasState = DeploymentRuntimeAvailableDiagnostics['aliases'][number]
type PreviewOperation = Operations['/api/executions/preview']['post']
type PreviewResponseSchema = PreviewOperation['responses'][200]['content']['application/json']
type PublicationPreviewOperation = Operations['/api/processes/{code}/publication-preview']['post']
type PublishOperation = Operations['/api/processes/{code}/publish']['post']

type Present<T> = T extends readonly (infer Item)[]
  ? Present<Item>[]
  : T extends object
    ? { -readonly [Key in keyof T]-?: Present<Exclude<T[Key], undefined>> }
    : Exclude<T, undefined>

type SameKeys<Left, Right> = [keyof Present<Left>] extends [keyof Present<Right>]
  ? [keyof Present<Right>] extends [keyof Present<Left>]
    ? true
    : false
  : false

type RequiredKeys<Value> = {
  [Key in keyof Value]-?: object extends Pick<Value, Key> ? never : Key
}[keyof Value]

type SameRequiredKeys<Left, Right> = [RequiredKeys<Left>] extends [RequiredKeys<Right>]
  ? [RequiredKeys<Right>] extends [RequiredKeys<Left>]
    ? true
    : false
  : false

type Compatible<Frontend, Schema> =
  Present<Frontend> extends Present<Schema> ? SameRequiredKeys<Frontend, Schema> : false
type WireCompatible<Frontend, Schema> = [Frontend] extends [Schema] ? true : false
type SameWireValue<Left, Right> =
  WireCompatible<Left, Right> extends true ? WireCompatible<Right, Left> : false

type Assert<Condition extends true> = Condition

/**
 * Compile-time proof that refined Workbench domain contracts still match the
 * generated CompileFlow Workbench Server wire schemas.
 */
export type ServerContractParity = [
  Assert<SameWireValue<ExecutionCapabilities, Schemas['Capabilities']>>,
  Assert<SameWireValue<DurableDefinition, Schemas['DurableRunDefinitionResponse']>>,
  Assert<SameWireValue<DurableResult, Schemas['DurableRunResultResponse']>>,
  Assert<SameWireValue<DurableWork, Schemas['DurableActiveWorkResponse']>>,
  Assert<SameKeys<DurableRun, Schemas['DurableRunResponse']>>,
  Assert<SameWireValue<DurableRun['status'], Schemas['DurableRunResponse']['status']>>,
  Assert<SameWireValue<DurableRun['activeWork'], Omit<Schemas['ActiveWorkSummary'], 'empty'>>>,
  Assert<SameWireValue<DurableRun['control'], Schemas['DurableRunControl']>>,
  Assert<
    SameWireValue<
      Operations['/api/durable/runs']['post']['responses'][202]['content']['application/json'],
      Schemas['DurableRunResponse']
    >
  >,
  Assert<Supports<'/api/execution-capabilities', 'get'>>,
  Assert<Supports<'/api/published-processes', 'get'>>,
  Assert<Supports<'/api/processes/{code}/publication-preview', 'post'>>,
  Assert<Supports<'/api/processes/{code}/publish', 'post'>>,
  Assert<
    SameWireValue<PublicationPreviewOperation['requestBody'], PublishOperation['requestBody']>
  >,
  Assert<
    SameWireValue<
      PublicationPreviewOperation['parameters']['header'],
      PublishOperation['parameters']['header']
    >
  >,
  Assert<
    SameWireValue<PublicationPreviewOperation['parameters']['header']['Idempotency-Key'], string>
  >,
  Assert<
    SameWireValue<
      PublicationPreviewOperation['requestBody']['content']['application/json'],
      Schemas['PublishProcessRequest']
    >
  >,
  Assert<
    SameWireValue<
      PublicationPreviewOperation['responses'][200]['content']['application/json'],
      Schemas['ProcessPublicationPreviewResponse']
    >
  >,
  Assert<SameWireValue<Schemas['ProcessDefinitionResponse']['revision'], string>>,
  Assert<SameWireValue<Schemas['UpdateProcessRequest']['expectedRevision'], string>>,
  Assert<Supports<'/api/executions/preview', 'post'>>,
  Assert<Supports<'/api/processes/{code}/execute', 'post'>>,
  Assert<Supports<'/api/processes/{code}/async-invocations', 'post'>>,
  Assert<Supports<'/api/async-invocations', 'get'>>,
  Assert<Supports<'/api/async-invocations/{invocationId}/attempts', 'get'>>,
  Assert<Supports<'/api/monitoring/async-invocations', 'get'>>,
  Assert<Supports<'/api/execution-logs', 'get'>>,
  Assert<Supports<'/api/execution-logs/purge', 'post'>>,
  Assert<Supports<'/api/monitoring/deploy-runtime', 'get'>>,
  Assert<WireCompatible<ExecutionResponse, PreviewResponseSchema>>,
  Assert<SameKeys<Deployment, Schemas['DeploymentResponse']>>,
  Assert<Compatible<Deployment, Schemas['DeploymentResponse']>>,
  Assert<SameKeys<DeploymentListResponse, Schemas['DeploymentListResponse']>>,
  Assert<Compatible<DeploymentListResponse, Schemas['DeploymentListResponse']>>,
  Assert<SameKeys<DeploymentRoute, Schemas['DeploymentRouteResponse']>>,
  Assert<Compatible<DeploymentRoute, Schemas['DeploymentRouteResponse']>>,
  Assert<SameKeys<CanaryHealthEvaluationResponse, Schemas['CanaryHealthEvaluationResponse']>>,
  Assert<Compatible<CanaryHealthEvaluationResponse, Schemas['CanaryHealthEvaluationResponse']>>,
  Assert<SameKeys<DeploymentControlHealth, Schemas['DeploymentControlHealthResponse']>>,
  Assert<Compatible<DeploymentControlHealth, Schemas['DeploymentControlHealthResponse']>>,
  Assert<
    SameKeys<RequeueDeploymentDeadLettersResponse, Schemas['RequeueDeploymentDeadLettersResponse']>
  >,
  Assert<
    Compatible<
      RequeueDeploymentDeadLettersResponse,
      Schemas['RequeueDeploymentDeadLettersResponse']
    >
  >,
  Assert<SameKeys<DeploymentEventListResponse, Schemas['DeploymentEventListResponse']>>,
  Assert<Compatible<DeploymentEventListResponse, Schemas['DeploymentEventListResponse']>>,
  Assert<SameWireValue<DeploymentEvent['id'], string>>,
  Assert<SameWireValue<DeploymentEvent['sequence'], string>>,
  Assert<SameWireValue<DeploymentEventListResponse['nextAfterSequence'], string | null>>,
  Assert<SameKeys<DeploymentEvent, Schemas['DeploymentEventView']>>,
  Assert<Compatible<DeploymentEvent, Schemas['DeploymentEventView']>>,
  Assert<SameWireValue<DeploymentEvent['fromPhase'], Schemas['DeploymentEventView']['fromPhase']>>,
  Assert<SameWireValue<DeploymentEvent['reason'], Schemas['DeploymentEventView']['reason']>>,
  Assert<SameKeys<DeploymentRuntimeAliasState, Schemas['DeploymentRuntimeAliasResponse']>>,
  Assert<Compatible<DeploymentRuntimeAliasState, Schemas['DeploymentRuntimeAliasResponse']>>,
  Assert<SameKeys<MonitoringMetrics, Schemas['MonitoringMetricsResponse']>>,
  Assert<Compatible<MonitoringMetrics, Schemas['MonitoringMetricsResponse']>>,
  Assert<SameKeys<ExecutionLog, Schemas['ExecutionLogResponse']>>,
  Assert<Compatible<ExecutionLog, Schemas['ExecutionLogResponse']>>,
  Assert<SameKeys<LogListResponse, Schemas['ExecutionLogListResponse']>>,
  Assert<Compatible<LogListResponse, Schemas['ExecutionLogListResponse']>>,
  Assert<SameKeys<AsyncInvocationResponse, Schemas['AsyncInvocationResponse']>>,
  Assert<Compatible<AsyncInvocationResponse, Schemas['AsyncInvocationResponse']>>,
  Assert<
    SameWireValue<AsyncInvocationResponse['status'], Schemas['AsyncInvocationResponse']['status']>
  >,
  Assert<SameKeys<AsyncInvocationSummary, Schemas['AsyncInvocationSummaryResponse']>>,
  Assert<Compatible<AsyncInvocationSummary, Schemas['AsyncInvocationSummaryResponse']>>,
  Assert<
    SameWireValue<
      AsyncInvocationSummary['status'],
      Schemas['AsyncInvocationSummaryResponse']['status']
    >
  >,
  Assert<SameKeys<AsyncInvocationAttempt, Schemas['AsyncInvocationAttemptResponse']>>,
  Assert<Compatible<AsyncInvocationAttempt, Schemas['AsyncInvocationAttemptResponse']>>,
  Assert<
    SameWireValue<
      AsyncInvocationAttempt['outcome'],
      Schemas['AsyncInvocationAttemptResponse']['outcome']
    >
  >,
  Assert<
    SameWireValue<
      AsyncInvocationAttempt['disposition'],
      Schemas['AsyncInvocationAttemptResponse']['disposition']
    >
  >,
  Assert<
    SameKeys<AsyncInvocationAttemptListResponse, Schemas['AsyncInvocationAttemptListResponse']>
  >,
  Assert<
    Compatible<AsyncInvocationAttemptListResponse, Schemas['AsyncInvocationAttemptListResponse']>
  >,
  Assert<SameKeys<AsyncInvocationListResponse, Schemas['AsyncInvocationListResponse']>>,
  Assert<Compatible<AsyncInvocationListResponse, Schemas['AsyncInvocationListResponse']>>,
  Assert<SameKeys<AsyncInvocationHealth, Schemas['AsyncInvocationHealthResponse']>>,
  Assert<Compatible<AsyncInvocationHealth, Schemas['AsyncInvocationHealthResponse']>>,
  Assert<
    SameKeys<
      AsyncInvocationDeadLetterRequeueResponse,
      Schemas['AsyncInvocationDeadLetterRequeueResponse']
    >
  >,
  Assert<
    Compatible<
      AsyncInvocationDeadLetterRequeueResponse,
      Schemas['AsyncInvocationDeadLetterRequeueResponse']
    >
  >,
]
