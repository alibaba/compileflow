import { isOperateMockMode, isStandaloneMode } from '@/shared/config/buildConfig'
import type {
  AsyncInvocationAttempt,
  AsyncInvocationRequest,
  AsyncInvocationResponse,
  ExecutionLog,
  ExecutionRoutingResult,
} from '@/shared/contracts'

import { prepareMockAsyncInvocation } from './mockAsyncInvocationIdentity'

// One in-memory journal for the lifetime of the demo. Purging the log never erases
// the admission key or attempt history, just as it would not rerun an invocation.
export const mockLogs: ExecutionLog[] = []
export const mockAsyncInvocations = new Map<string, AsyncInvocationResponse>()
export const mockAsyncInvocationAttempts = new Map<string, AsyncInvocationAttempt[]>()
export const mockAsyncInvocationRequests = new Map<
  string,
  { paramsJson: string; identity: string }
>()

type Request = Omit<AsyncInvocationRequest, 'params'> & { invocationId: string }
type Failure = { code: string; message: string }

function finish(
  accepted: AsyncInvocationResponse,
  end: number,
  durationMs: number,
  failure?: Failure
) {
  const { invocationId, processCode, routing = { namespace: 'default' }, redriveCount } = accepted
  const sequence = accepted.totalAttemptCount + 1
  const startedAt = new Date(end - durationMs).toISOString()
  const completedAt = new Date(end).toISOString()
  const traceId = `trace-${invocationId}-${sequence}`
  const metadata = { invocationId, processCode, routing, traceId, durationMs }
  const completed: AsyncInvocationResponse = {
    ...accepted,
    status: failure ? 'dead_letter' : 'succeeded',
    currentAttemptCount: 1,
    totalAttemptCount: sequence,
    nextAttemptAt: undefined,
    startedAt,
    completedAt,
    updatedAt: completedAt,
    error: failure?.message,
    errorCode: failure?.code,
    traceId,
    durationMs,
    response: failure
      ? {
          ...metadata,
          success: false,
          message: failure.message,
          error: failure.message,
          errorCode: failure.code,
        }
      : { ...metadata, success: true, message: 'Simulation completed', result: { async: true } },
  }
  const attempt: AsyncInvocationAttempt = {
    attemptId: `att-${invocationId}-${sequence}`,
    invocationId,
    sequence: String(sequence),
    redriveCount,
    attemptNumber: 1,
    workerId: 'mock-worker',
    outcome: failure ? 'failed' : 'succeeded',
    disposition: failure ? 'dead_lettered' : 'succeeded',
    startedAt,
    finishedAt: completedAt,
    traceId,
    durationMs,
    errorCode: failure?.code,
    error: failure?.message,
  }
  mockAsyncInvocations.set(invocationId, completed)
  const attempts = mockAsyncInvocationAttempts.get(invocationId) ?? []
  attempts.push(attempt)
  mockAsyncInvocationAttempts.set(invocationId, attempts)
  mockLogs.push({
    id: `log-${invocationId}-${sequence}`,
    processCode,
    invocationId,
    traceId,
    durationMs,
    status: failure ? 'failed' : 'success',
    startTime: startedAt,
    endTime: completedAt,
    namespace: routing.namespace,
    requestedVersion: routing.requestedVersion,
    effectiveVersion: routing.effectiveVersion,
    routingSource: routing.alias ? 'alias' : 'version',
    routeAlias: routing.alias,
    routeRevision: routing.routeRevision,
    errorCode: failure?.code,
    errorMessage: failure?.message,
  })
}

function admit(
  processCode: string,
  request: Request,
  routing: ExecutionRoutingResult,
  end: number,
  durationMs: number,
  failure?: Failure
) {
  const createdAt = new Date(end - durationMs).toISOString()
  const accepted: AsyncInvocationResponse = {
    invocationId: request.invocationId,
    processCode,
    status: 'queued',
    currentAttemptCount: 0,
    totalAttemptCount: 0,
    redriveCount: 0,
    maxAttempts: request.maxAttempts ?? 1,
    retryDelayMs: request.retryDelayMs ?? 1000,
    createdAt,
    updatedAt: createdAt,
    nextAttemptAt: createdAt,
    routing,
  }
  finish(accepted, end, durationMs, failure)
  return accepted
}

// Match DeterministicAliasSelector: SHA-256 of the length-prefixed UTF-8 fields,
// then the first unsigned big-endian 64 bits modulo 10,000.
export async function routeBucket(code: string, alias: string, version: string, key: string) {
  const encoder = new TextEncoder()
  const bytes = [...encoder.encode('CFROUTE1')]
  for (const field of ['default', code, alias, version, key]) {
    const raw = encoder.encode(field)
    const length = new DataView(new ArrayBuffer(4))
    length.setUint32(0, raw.length)
    bytes.push(...new Uint8Array(length.buffer), ...raw)
  }
  const hash = await crypto.subtle.digest('SHA-256', Uint8Array.from(bytes))
  return Number(new DataView(hash).getBigUint64(0) % 10000n)
}

async function resolveRoute(code: string, request: Request): Promise<ExecutionRoutingResult> {
  const { version, alias, routingKey } = request.routing
  const routing: ExecutionRoutingResult = {
    namespace: 'default',
    requestedVersion: version,
    requestedAlias: alias,
    alias,
    effectiveVersion: version,
  }
  // Connected mock harnesses can be used without the demo catalog.
  if (!isStandaloneMode()) return routing
  const { getMockDeploymentRoute, getMockPublishedProcess } = await import('./mockProcessData')
  if (alias) {
    const route = getMockDeploymentRoute(code, alias)
    if (!route?.stableVersion) throw new Error(`Alias not deployed: ${code} / ${alias}`)
    const candidate =
      route.candidateVersion &&
      (await routeBucket(code, alias, route.candidateVersion, routingKey ?? request.invocationId)) <
        (route.candidateWeightBps ?? 0)
    routing.target = candidate ? 'CANDIDATE' : 'STABLE'
    routing.routeRevision = route.revision
    routing.effectiveVersion = candidate ? route.candidateVersion : route.stableVersion
  }
  getMockPublishedProcess(code, routing.effectiveVersion!)
  return routing
}

export async function admitMockInvocation(
  code: string,
  request: Request,
  paramsJson: string,
  timeout = false
) {
  if (!isOperateMockMode()) throw new Error('Simulation unavailable')
  const prepared = prepareMockAsyncInvocation(code, request, paramsJson)
  const identity = JSON.stringify([prepared.identity, timeout])
  const { invocationId } = request
  function replay() {
    if (mockAsyncInvocationRequests.get(invocationId)?.identity !== identity) {
      throw new Error(`invocationId is already bound to a different async request: ${invocationId}`)
    }
    return undefined
  }
  if (mockAsyncInvocations.has(invocationId)) return replay()
  const routing = await resolveRoute(code, prepared.request)
  // Route hashing can yield. A concurrent admission owns the original route and response.
  if (mockAsyncInvocations.has(invocationId)) return replay()
  mockAsyncInvocationRequests.set(invocationId, { paramsJson, identity })
  return admit(
    code,
    prepared.request,
    routing,
    Date.now(),
    timeout ? 5000 : 12,
    timeout ? { code: 'EXECUTION_TIMEOUT', message: 'Simulated upstream timeout' } : undefined
  )
}

export function redriveMockInvocation(invocation: AsyncInvocationResponse) {
  const end = Date.now()
  const durationMs = Math.min(12, Math.max(0, end - Date.parse(invocation.updatedAt)))
  const now = new Date(end - durationMs).toISOString()
  const accepted: AsyncInvocationResponse = {
    ...invocation,
    status: 'queued',
    currentAttemptCount: 0,
    redriveCount: invocation.redriveCount + 1,
    error: undefined,
    errorCode: undefined,
    traceId: undefined,
    leaseUntil: undefined,
    nextAttemptAt: now,
    durationMs: undefined,
    startedAt: undefined,
    completedAt: undefined,
    updatedAt: now,
    response: undefined,
  }
  finish(accepted, end, durationMs)
  return accepted
}

function seedHistory() {
  const routes = [
    ['order-approval-bpmn', 'production', '1.2.0', '1'],
    ['payment-process-tbbpm', 'production', '2.0.0', '8'],
    ['user-registration-bpmn', 'staging', '1.0.5', '4'],
    ['refund-workflow-tbbpm', 'production', '1.0.9', '13'],
    ['agent-research-tbbpm', 'production', '1.0.0', '1'],
  ]
  const failures = new Map<number, Failure>([
    [0, { code: 'LEASE_EXPIRED', message: 'Async invocation lease expired' }],
    [16, { code: 'EXECUTION_TIMEOUT', message: 'Payment gateway timeout' }],
    [42, { code: 'UPSTREAM_UNAVAILABLE', message: 'Email service unavailable' }],
  ])
  const now = Date.now()
  // Precomputed routeBucket('payment-process-tbbpm', 'production', '2.0.1', id) < 2000.
  // Keep startup synchronous. mockAsyncEvidence verifies both ID ranges against the live selector.
  const paymentCandidates = new Set([
    8, 13, 15, 19, 25, 27, 34, 47, 48, 56, 63, 64, 68, 69, 71, 75, 78, 89, 94, 96, 103, 108, 111,
    119,
  ])
  const demoCandidates = new Set([
    1, 21, 36, 56, 121, 161, 181, 201, 236, 246, 281, 301, 311, 326, 351, 401, 406, 426, 436, 456,
    466, 471, 476, 501, 516, 641, 711, 766, 791, 811, 831, 836, 861, 876, 881, 901, 931, 941, 961,
    976, 991, 1026, 1036, 1046, 1121, 1131, 1141, 1191, 1206, 1216, 1231, 1306, 1311, 1326, 1336,
    1341, 1351, 1361, 1366, 1381, 1386, 1396, 1406, 1411, 1441, 1496, 1531, 1571, 1611, 1671, 1681,
    1691, 1711, 1726, 1756, 1761, 1781, 1821, 1826, 1831, 1876, 1886, 1891, 1896, 1906, 2006,
  ])
  // The initial 20% canary has a complete ten-minute evaluation window.
  for (let i = 0; i < 120; i++) {
    const candidate = paymentCandidates.has(i)
    const alias = 'production'
    admit(
      'payment-process-tbbpm',
      { invocationId: 'payment-' + i, routing: { alias } },
      {
        namespace: 'default',
        requestedAlias: alias,
        alias,
        routeRevision: '8',
        effectiveVersion: candidate ? '2.0.1' : '2.0.0',
        target: candidate ? 'CANDIDATE' : 'STABLE',
      },
      now - (125 + i * 2) * 1000,
      37 + ((i * 13) % 79)
    )
  }
  function sample(i: number, ageMinutes: number) {
    const [code, alias, stableVersion, routeRevision] = routes[i % routes.length]
    const candidate = demoCandidates.has(i)
    const version = candidate ? '2.0.1' : stableVersion
    const invocationId = i === 0 ? 'order-async-42' : `demo-${String(i).padStart(3, '0')}`
    const duration = failures.has(i) ? 5000 : 18 + ((i * 37) % 211)
    const direct = i % 8 === 7
    admit(
      code,
      { invocationId, routing: direct ? { version } : { alias } },
      {
        namespace: 'default',
        effectiveVersion: version,
        ...(direct
          ? { requestedVersion: version }
          : {
              requestedAlias: alias,
              alias,
              routeRevision,
              target: candidate ? 'CANDIDATE' : 'STABLE',
            }),
      },
      now - ageMinutes * 60_000,
      duration,
      failures.get(i)
    )
  }

  // Morning and evening peaks use local wall time, with a quieter overnight window.
  // Each point remains traceable to individual invocations, even after a purge.
  const traffic = [
    38, 26, 18, 12, 15, 23, 39, 58, 94, 129, 147, 119, 84, 66, 96, 107, 89, 114, 138, 152, 124, 91,
    70, 47,
  ]
  let sequence = 126
  for (let hoursAgo = 1; hoursAgo < 24; hoursAgo++) {
    const hour = new Date(now - hoursAgo * 3600000).getHours()
    const count = traffic[hour]
    for (let item = 0; item < count; item++) {
      sample(sequence++, (hoursAgo + (item + 0.5) / count) * 60)
    }
  }
  for (let i = 125; i >= 0; i--) {
    sample(i, i < 96 ? 2 + i * 11 + Math.floor(i / 8) ** 2 : (i - 95) * 1440 + 120)
  }
}
seedHistory()
