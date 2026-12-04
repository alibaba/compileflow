import axios from 'axios'

import apiClient from '@/shared/api/client'
import { isOperateMockMode } from '@/shared/config/buildConfig'
import type {
  CanaryHealthEvaluationRequest,
  CanaryHealthEvaluationResponse,
  Deployment,
  DeploymentControlHealth,
  DeploymentEventListParams,
  DeploymentEventListResponse,
  DeploymentListParams,
  DeploymentListResponse,
  DeploymentRequest,
  DeploymentRoute,
  RequeueDeploymentDeadLettersResponse,
} from '@/shared/contracts'
import { decimalLongSchema } from '@/shared/contracts/decimalLong'
import { createUniqueId } from '@/shared/identifiers'

import { listMockDeployments, mockDeployments } from './mockDeploymentData'
import {
  appendMockDeploymentCreation,
  appendMockDeploymentEvent,
  listMockDeploymentEvents,
} from './mockDeploymentHistory'

const positiveRevisionSchema = decimalLongSchema(1n)

function requireDeploymentIdentity(deployment: Deployment, id: string): Deployment {
  if (deployment?.id !== id) throw new Error('Deployment response identity mismatch')
  return deployment
}

function requireRouteIdentity<T extends { processCode: string; alias: string }>(
  response: T,
  processCode: string,
  alias: string
): T {
  if (response?.processCode !== processCode || response.alias !== alias) {
    throw new Error('Route response identity mismatch')
  }
  return response
}

function nextMockRevision(revision: string): string {
  return positiveRevisionSchema.parse((BigInt(revision) + 1n).toString())
}

const mockDeploymentIntents = new Map<string, { fingerprint: string; deployment: Deployment }>()

function mockDeploymentFingerprint(request: DeploymentRequest): string {
  const parameters = request.targetingParameters ?? {}
  return JSON.stringify([
    request.version,
    request.strategy ?? 'all_at_once',
    request.canaryWeightBps,
    request.expectedRouteRevision,
    request.notes,
    request.targetingPolicy,
    Object.keys(parameters)
      .sort()
      .map((key) => [key, parameters[key]]),
  ])
}

function latestMockDeployment(processCode: string, alias: string): Deployment | undefined {
  return mockDeployments
    .filter((item) => item.processCode === processCode && item.alias === alias)
    .sort((left, right) => {
      const difference = BigInt(right.routeRevision) - BigInt(left.routeRevision)
      return difference > 0n ? 1 : difference < 0n ? -1 : 0
    })[0]
}

function requireMockRouteRevision(processCode: string, alias: string, expectedRevision: string) {
  const revision = latestMockDeployment(processCode, alias)?.routeRevision ?? '0'
  if (revision !== expectedRevision)
    throw new Error(`Route revision mismatch: expected=${expectedRevision}, current=${revision}`)
}

function replayMockIntent(key: string, fingerprint: string): Deployment | undefined {
  const existing = mockDeploymentIntents.get(key)
  if (!existing) return undefined
  if (existing.fingerprint !== fingerprint)
    throw new Error('Idempotency key reused with different content')
  return { ...existing.deployment }
}

function requireMockCanary(id: string, expectedRevision: string): Deployment {
  const found = mockDeployments.find((item) => item.id === id)
  if (!found) throw new Error(`Deployment ${id} not found`)
  if (found.revision !== expectedRevision) throw new Error('Deployment revision mismatch')
  requireMockRouteRevision(found.processCode, found.alias, found.routeRevision)
  if (found.strategy !== 'canary' || found.status !== 'in_progress')
    throw new Error('Deployment is not an active canary')
  return found
}

export async function listDeployments(
  params?: DeploymentListParams
): Promise<DeploymentListResponse> {
  if (isOperateMockMode()) return Promise.resolve(listMockDeployments(params))
  return apiClient.get<DeploymentListResponse>('/api/deployments', { params })
}

export async function getDeployment(id: string): Promise<Deployment> {
  if (isOperateMockMode()) {
    const found = mockDeployments.find((d) => d.id === id)
    return found
      ? Promise.resolve(found)
      : Promise.reject(new Error(`Deployment ${id} not found in mock data`))
  }
  return requireDeploymentIdentity(await apiClient.get<Deployment>(`/api/deployments/${id}`), id)
}

export async function getDeploymentRoute(
  processCode: string,
  alias: Deployment['alias']
): Promise<DeploymentRoute | undefined> {
  if (isOperateMockMode()) {
    const latest = latestMockDeployment(processCode, alias)
    if (!latest) return undefined
    return {
      processCode,
      alias,
      stableVersion:
        latest.status === 'in_progress' || latest.status === 'aborted'
          ? (latest.baselineVersion ?? latest.version)
          : latest.version,
      candidateVersion: latest.status === 'in_progress' ? latest.version : undefined,
      candidateWeightBps: latest.status === 'in_progress' ? latest.canaryWeightBps : undefined,
      revision: latest.routeRevision,
      updatedBy: latest.createdBy,
      updatedAt: Date.parse(latest.deployedAt ?? latest.createdAt),
    }
  }
  try {
    return requireRouteIdentity(
      await apiClient.get<DeploymentRoute>('/api/deployment-routes', {
        params: { processCode, alias },
      }),
      processCode,
      alias
    )
  } catch (error) {
    if (axios.isAxiosError(error) && error.response?.status === 404) return undefined
    throw error
  }
}

export async function createDeployment(request: DeploymentRequest): Promise<Deployment> {
  if (isOperateMockMode()) {
    const intentKey = JSON.stringify([
      'deploy',
      request.processCode,
      request.alias,
      request.idempotencyKey,
    ])
    const strategy = request.strategy ?? 'all_at_once'
    const fingerprint = mockDeploymentFingerprint(request)
    const replay = replayMockIntent(intentKey, fingerprint)
    if (replay) return replay
    requireMockRouteRevision(request.processCode, request.alias, request.expectedRouteRevision)
    const prior = latestMockDeployment(request.processCode, request.alias)
    const isCanary = request.strategy === 'canary'
    if (prior?.status === 'in_progress') throw new Error('An active canary already owns this Alias')
    const baselineVersion = prior?.status === 'aborted' ? prior.baselineVersion : prior?.version
    if (isCanary && !baselineVersion) {
      return Promise.reject(
        new Error(
          `Canary deploy for ${request.processCode}@${request.alias} requires an existing baseline route`
        )
      )
    }
    const mock: Deployment = {
      id: `deploy-mock-${createUniqueId()}`,
      processCode: request.processCode,
      version: request.version,
      baselineVersion,
      alias: request.alias,
      operation: 'deploy',
      status: isCanary ? 'in_progress' : 'completed',
      strategy,
      canaryWeightBps: isCanary ? (request.canaryWeightBps ?? 1_000) : undefined,
      createdAt: new Date().toISOString(),
      deployedAt: new Date().toISOString(),
      createdBy: 'mock-user',
      notes: request.notes,
      revision: '1',
      baseRouteRevision: request.expectedRouteRevision,
      routeRevision: nextMockRevision(request.expectedRouteRevision),
    }
    mockDeployments.unshift(mock)
    appendMockDeploymentCreation(mock)
    mockDeploymentIntents.set(intentKey, { fingerprint, deployment: { ...mock } })
    return Promise.resolve({ ...mock })
  }
  const { idempotencyKey, ...body } = request
  return requireRouteIdentity(
    await apiClient.post<Deployment>('/api/deployments', body, {
      headers: { 'Idempotency-Key': idempotencyKey },
    }),
    request.processCode,
    request.alias
  )
}

export async function retireDeploymentAlias(
  processCode: string,
  alias: string,
  expectedRouteRevision: string,
  idempotencyKey: string,
  reason?: string
): Promise<Deployment> {
  if (isOperateMockMode()) {
    positiveRevisionSchema.parse(expectedRouteRevision)
    const intentKey = JSON.stringify(['retire', processCode, alias, idempotencyKey])
    const fingerprint = JSON.stringify([expectedRouteRevision, reason])
    const replay = replayMockIntent(intentKey, fingerprint)
    if (replay) return replay
    requireMockRouteRevision(processCode, alias, expectedRouteRevision)
    const prior = latestMockDeployment(processCode, alias)
    const stableVersion = prior?.status === 'aborted' ? prior.baselineVersion : prior?.version
    if (!prior || !stableVersion || prior.status === 'in_progress') {
      throw new Error('Retirement requires a live stable Alias without an active canary')
    }
    const now = new Date().toISOString()
    const retired: Deployment = {
      id: `retire-mock-${createUniqueId()}`,
      processCode,
      alias,
      operation: 'retire',
      status: 'completed',
      strategy: 'all_at_once',
      baselineVersion: stableVersion,
      revision: '1',
      baseRouteRevision: expectedRouteRevision,
      routeRevision: nextMockRevision(expectedRouteRevision),
      createdBy: 'mock-user',
      createdAt: now,
      deployedAt: now,
      notes: reason,
    }
    mockDeployments.unshift(retired)
    appendMockDeploymentCreation(retired)
    mockDeploymentIntents.set(intentKey, { fingerprint, deployment: { ...retired } })
    return { ...retired }
  }
  return requireRouteIdentity(
    await apiClient.post<Deployment>(
      '/api/deployments/retire',
      { processCode, alias, expectedRouteRevision, reason },
      { headers: { 'Idempotency-Key': idempotencyKey } }
    ),
    processCode,
    alias
  )
}

export async function rollbackDeployment(
  id: string,
  expectedRouteRevision: string,
  idempotencyKey: string
): Promise<Deployment> {
  if (isOperateMockMode()) {
    const found = mockDeployments.find((d) => d.id === id)
    if (!found) return Promise.reject(new Error(`Deployment ${id} not found`))
    const intentKey = JSON.stringify(['rollback', found.processCode, found.alias, idempotencyKey])
    const fingerprint = JSON.stringify([id, found.baselineVersion, expectedRouteRevision])
    const replay = replayMockIntent(intentKey, fingerprint)
    if (replay) return replay
    requireMockRouteRevision(found.processCode, found.alias, expectedRouteRevision)
    if (!found.baselineVersion) {
      return Promise.reject(new Error(`Deployment ${id} has no rollback baseline`))
    }
    const now = new Date().toISOString()
    const rollback: Deployment = {
      ...found,
      id: `rollback-mock-${createUniqueId()}`,
      version: found.baselineVersion,
      baselineVersion: found.version,
      operation: 'rollback',
      status: 'completed',
      strategy: 'all_at_once',
      canaryWeightBps: undefined,
      revision: '1',
      baseRouteRevision: expectedRouteRevision,
      routeRevision: nextMockRevision(expectedRouteRevision),
      createdAt: now,
      deployedAt: now,
      notes: `Rollback of ${id}`,
    }
    // Persist so subsequent route/list reads stay consistent with detail mutations.
    mockDeployments.unshift(rollback)
    appendMockDeploymentCreation(rollback)
    mockDeploymentIntents.set(intentKey, { fingerprint, deployment: { ...rollback } })
    return Promise.resolve({ ...rollback })
  }
  return apiClient.post<Deployment>(
    `/api/deployments/${id}/rollback`,
    { expectedRouteRevision },
    { headers: { 'Idempotency-Key': idempotencyKey } }
  )
}

export async function abortCanary(
  id: string,
  expectedRevision: string,
  reason?: string
): Promise<Deployment> {
  if (isOperateMockMode()) {
    const found = requireMockCanary(id, expectedRevision)
    const revision = nextMockRevision(found.revision)
    const routeRevision = nextMockRevision(found.routeRevision)
    found.status = 'aborted'
    found.canaryWeightBps = undefined
    found.revision = revision
    found.routeRevision = routeRevision
    found.deployedAt = new Date().toISOString()
    appendMockDeploymentEvent(found, 'ABORTED', 'in_progress', reason ?? null)
    return Promise.resolve({ ...found })
  }
  return requireDeploymentIdentity(
    await apiClient.post<Deployment>(`/api/deployments/${id}/abort`, {
      expectedRevision,
      reason,
    }),
    id
  )
}

export async function updateCanaryWeightBps(
  id: string,
  weightBps: number,
  expectedRevision: string
): Promise<Deployment> {
  if (isOperateMockMode()) {
    const found = requireMockCanary(id, expectedRevision)
    const revision = nextMockRevision(found.revision)
    const routeRevision = nextMockRevision(found.routeRevision)
    found.canaryWeightBps = weightBps
    found.revision = revision
    found.routeRevision = routeRevision
    appendMockDeploymentEvent(found, 'CANARY_WEIGHT_UPDATED', 'in_progress')
    return Promise.resolve({ ...found })
  }
  return requireDeploymentIdentity(
    await apiClient.put<Deployment>(`/api/deployments/${id}/canary`, {
      weightBps,
      expectedRevision,
    }),
    id
  )
}

export async function promoteCanary(id: string, expectedRevision: string): Promise<Deployment> {
  if (isOperateMockMode()) {
    const found = requireMockCanary(id, expectedRevision)
    const revision = nextMockRevision(found.revision)
    const routeRevision = nextMockRevision(found.routeRevision)
    found.status = 'completed'
    found.canaryWeightBps = undefined
    found.revision = revision
    found.routeRevision = routeRevision
    appendMockDeploymentEvent(found, 'PROMOTED', 'in_progress')
    return Promise.resolve({ ...found })
  }
  return requireDeploymentIdentity(
    await apiClient.post<Deployment>(`/api/deployments/${id}/promote`, { expectedRevision }),
    id
  )
}

export async function evaluateCanaryHealth(
  id: string,
  request: CanaryHealthEvaluationRequest = {}
): Promise<CanaryHealthEvaluationResponse> {
  if (isOperateMockMode()) {
    const found = mockDeployments.find((d) => d.id === id)
    if (!found) return Promise.reject(new Error(`Deployment ${id} not found`))
    if (found.strategy !== 'canary' || found.status !== 'in_progress' || !found.version) {
      throw new Error('Canary health evaluation requires an active canary')
    }
    const thresholds = {
      lookbackMs: request.lookbackMs ?? 600_000,
      minCanarySamples: request.minCanarySamples ?? 20,
      maxCanaryErrorRate: request.maxCanaryErrorRate ?? 0.05,
      maxCanaryP95Ms: request.maxCanaryP95Ms ?? 0,
    }
    return Promise.resolve({
      deployment: { ...found },
      metricsScope: 'workbench_server',
      metricsSource: 'execution_logs',
      decision: 'healthy',
      reason: 'Canary metrics are within configured thresholds.',
      canary: {
        version: found.version,
        samples: Math.max(thresholds.minCanarySamples, 24),
        failures: 0,
        errorRate: 0,
        p95DurationMs: 42,
      },
      baseline: {
        version: found.baselineVersion ?? 'baseline',
        samples: 120,
        failures: 1,
        errorRate: 1 / 120,
        p95DurationMs: 48,
      },
      thresholds,
    })
  }
  const response = await apiClient.post<CanaryHealthEvaluationResponse>(
    `/api/deployments/${id}/canary/evaluate`,
    request
  )
  requireDeploymentIdentity(response?.deployment, id)
  return response
}

export async function getDeploymentControlHealth(): Promise<DeploymentControlHealth> {
  if (isOperateMockMode()) return Promise.resolve(mockDeploymentControlHealth())
  return apiClient.get<DeploymentControlHealth>('/api/deployment-control/health')
}

export async function requeueDeploymentDeadLetters(): Promise<RequeueDeploymentDeadLettersResponse> {
  if (isOperateMockMode()) {
    return Promise.resolve({
      requeued: 0,
      requeuedAt: new Date().toISOString(),
      health: mockDeploymentControlHealth(),
    })
  }
  return apiClient.post<RequeueDeploymentDeadLettersResponse>(
    '/api/deployment-control/dead-letters/requeue'
  )
}

export async function listDeploymentEvents(
  id: string,
  params: DeploymentEventListParams = {}
): Promise<DeploymentEventListResponse> {
  if (isOperateMockMode()) {
    return Promise.resolve(listMockDeploymentEvents(id, params))
  }
  return apiClient.get<DeploymentEventListResponse>(`/api/deployments/${id}/events`, { params })
}

function mockDeploymentControlHealth(): DeploymentControlHealth {
  return {
    status: 'UP',
    pendingCount: 0,
    processingCount: 0,
    expiredClaimCount: 0,
    failedCount: 0,
    dispatcherRunning: true,
    outboxStateAvailable: true,
    checkedAt: new Date().toISOString(),
  }
}
