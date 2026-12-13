import type {
  CanaryHealthEvaluationRequest,
  CanaryHealthEvaluationResponse,
  Deployment,
  ExecutionLog,
} from '@/shared/contracts'

import { listMockLogs, mockLogs } from './mockLogData'

function stats(logs: ExecutionLog[], version: string) {
  const matches = logs.filter((log) => log.effectiveVersion === version)
  const samples = matches.length
  const failures = matches.filter((log) => log.status !== 'success').length
  const durations = matches.map((log) => log.durationMs).sort((a, b) => a - b)
  return {
    version,
    samples,
    failures,
    errorRate: samples ? failures / samples : 0,
    p95DurationMs: durations[Math.ceil(samples * 0.95) - 1] ?? 0,
  }
}

function healthThresholds(request: CanaryHealthEvaluationRequest) {
  const thresholds = {
    lookbackMs: request.lookbackMs ?? 600_000,
    minCanarySamples: request.minCanarySamples ?? 20,
    maxCanaryErrorRate: request.maxCanaryErrorRate ?? 0.05,
    maxCanaryP95Ms: request.maxCanaryP95Ms ?? 0,
  }
  const { lookbackMs, minCanarySamples, maxCanaryErrorRate, maxCanaryP95Ms } = thresholds
  if (
    !Number.isSafeInteger(lookbackMs) ||
    lookbackMs <= 0 ||
    !Number.isSafeInteger(minCanarySamples) ||
    minCanarySamples < 1 ||
    !Number.isFinite(maxCanaryErrorRate) ||
    maxCanaryErrorRate < 0 ||
    maxCanaryErrorRate > 1 ||
    !Number.isSafeInteger(maxCanaryP95Ms) ||
    maxCanaryP95Ms < 0
  )
    throw new Error('Invalid canary health thresholds')
  return thresholds
}

export function evaluateMockCanaryHealth(
  deployment: Deployment,
  request: CanaryHealthEvaluationRequest
): CanaryHealthEvaluationResponse {
  if (
    deployment.strategy !== 'canary' ||
    deployment.status !== 'in_progress' ||
    !deployment.version ||
    !deployment.baselineVersion
  )
    throw new Error('Canary health evaluation requires an active canary')
  const thresholds = healthThresholds(request)
  const { lookbackMs, minCanarySamples, maxCanaryErrorRate, maxCanaryP95Ms } = thresholds
  const now = Date.now()
  const logs = listMockLogs({
    processCode: deployment.processCode,
    routeAlias: deployment.alias,
    startTime: new Date(now - lookbackMs).toISOString(),
    endTime: new Date(now).toISOString(),
    pageSize: mockLogs.length,
  }).data.filter((log) => {
    // A weight change advances the route revision but belongs to the same rollout.
    if (!log.routeRevision) return false
    const revision = BigInt(log.routeRevision)
    return (
      revision > BigInt(deployment.baseRouteRevision) &&
      revision <= BigInt(deployment.routeRevision)
    )
  })
  const canary = stats(logs, deployment.version)
  const baseline = stats(logs, deployment.baselineVersion)
  const result = {
    deployment: { ...deployment },
    metricsScope: 'workbench_server',
    metricsSource: 'execution_logs',
    canary,
    baseline,
    thresholds,
  } as const
  if (canary.samples < minCanarySamples)
    return {
      ...result,
      decision: 'insufficient_data',
      reason: 'Canary sample count is below minCanarySamples.',
    }
  if (canary.errorRate > maxCanaryErrorRate)
    return {
      ...result,
      decision: 'unhealthy',
      reason: 'Canary error rate breached maxCanaryErrorRate.',
    }
  if (maxCanaryP95Ms > 0 && canary.p95DurationMs > maxCanaryP95Ms)
    return {
      ...result,
      decision: 'unhealthy',
      reason: 'Canary p95 latency breached maxCanaryP95Ms.',
    }
  return {
    ...result,
    decision: 'healthy',
    reason: 'Canary metrics are within configured thresholds.',
  }
}
