import { resolveTrendInterval, type TrendInterval } from '@/operate/monitoring/trendInterval'
import apiClient from '@/shared/api/client'
import { isOperateMockMode } from '@/shared/config/buildConfig'
import type {
  DeploymentRuntimeDiagnostics,
  ErrorSummary,
  ExecutionTrend,
  ExecutionLog,
  MonitoringMetrics,
  MonitoringTimeRange,
  TopProcessStats,
  VersionDistributionStats,
} from '@/shared/contracts'

const MONITORING_RANGE_MS: Record<MonitoringTimeRange, number> = {
  '1h': 60 * 60_000,
  '6h': 6 * 60 * 60_000,
  '24h': 24 * 60 * 60_000,
  '7d': 7 * 24 * 60 * 60_000,
  '30d': 30 * 24 * 60 * 60_000,
}

async function recentLogs(timeRange: MonitoringTimeRange) {
  const { mockLogs } = await import('./mockLogData')
  const end = Date.now()
  const start = end - MONITORING_RANGE_MS[timeRange]
  const logs = mockLogs.filter((log) => {
    const finished = Date.parse(log.endTime)
    return finished >= start && finished <= end
  })
  return { start, end, logs }
}

function stats(logs: ExecutionLog[]) {
  const executions = logs.length
  const success = logs.filter((log) => log.status === 'success').length
  const duration = logs.reduce((sum, log) => sum + log.durationMs, 0)
  return {
    executions,
    success,
    failed: executions - success,
    successRate: executions ? Math.round((success / executions) * 10000) / 100 : 0,
    averageDurationMs: executions ? Math.round(duration / executions) : 0,
  }
}

function groupLogs(logs: ExecutionLog[], key: (log: ExecutionLog) => string) {
  const groups = new Map<string, ExecutionLog[]>()
  for (const log of logs) {
    const id = key(log)
    const group = groups.get(id) ?? []
    group.push(log)
    groups.set(id, group)
  }
  return Array.from(groups.values())
}

async function getMockMetrics(timeRange: MonitoringTimeRange): Promise<MonitoringMetrics> {
  const { listMockDeploymentRoutes } = await import('@/shared/api/mockProcessData')
  const { start, end, logs } = await recentLogs(timeRange)
  const totals = stats(logs)
  return {
    scope: 'workbench_server',
    totalExecutions: totals.executions,
    successExecutions: totals.success,
    failedExecutions: totals.failed,
    averageDurationMs: totals.averageDurationMs,
    processesWithAliases: new Set(listMockDeploymentRoutes().map((route) => route.processCode))
      .size,
    timeRange,
    windowStart: new Date(start).toISOString(),
    windowEnd: new Date(end).toISOString(),
    timestamp: new Date(end).toISOString(),
  }
}

async function getMockTrends(
  timeRange: MonitoringTimeRange,
  interval: TrendInterval
): Promise<ExecutionTrend[]> {
  const { start, end, logs } = await recentLogs(timeRange)
  const step = { '1m': 60_000, '5m': 300_000, '1h': 3600_000, '1d': 86400_000 }[interval]
  const buckets = Array.from({ length: Math.ceil((end - start) / step) }, (_, i) => ({
    time: new Date(start + i * step).toISOString(),
    executions: 0,
    success: 0,
    failed: 0,
  }))
  for (const log of logs) {
    const index = Math.min(buckets.length - 1, Math.floor((Date.parse(log.endTime) - start) / step))
    buckets[index].executions++
    buckets[index][log.status]++
  }
  return buckets
}

async function getMockTopProcesses(
  timeRange: MonitoringTimeRange,
  limit: number
): Promise<TopProcessStats[]> {
  const { logs } = await recentLogs(timeRange)
  return groupLogs(logs, (log) => log.processCode)
    .map((group) => {
      const { executions, averageDurationMs, successRate } = stats(group)
      return {
        processCode: group[0].processCode,
        executionCount: executions,
        averageDurationMs,
        successRate,
      }
    })
    .sort((a, b) => b.executionCount - a.executionCount)
    .slice(0, limit)
}

function scope(log: ExecutionLog) {
  return {
    processCode: log.processCode,
    namespace: log.namespace,
    routeAlias: log.routeAlias ?? '',
    effectiveVersion: log.effectiveVersion ?? '',
    routingSource: log.routingSource ?? '',
  }
}

async function getMockErrors(
  timeRange: MonitoringTimeRange,
  limit: number
): Promise<ErrorSummary[]> {
  const { logs } = await recentLogs(timeRange)
  const failed = logs.filter((log) => log.status === 'failed')
  return groupLogs(failed, (log) =>
    JSON.stringify([scope(log), log.routeRevision, log.errorCode, log.errorMessage])
  )
    .map((group) => {
      const latest = group.reduce((a, b) => (a.endTime > b.endTime ? a : b))
      return {
        ...scope(latest),
        routeRevision: latest.routeRevision,
        requestedVersion: latest.requestedVersion,
        errorCode: latest.errorCode ?? 'EXECUTION_FAILED',
        errorMessage: latest.errorMessage ?? '',
        count: group.length,
        lastOccurred: latest.endTime,
      }
    })
    .sort((a, b) => Date.parse(b.lastOccurred) - Date.parse(a.lastOccurred))
    .slice(0, limit)
}

async function getMockVersionDistribution(
  timeRange: MonitoringTimeRange,
  limit: number,
  code?: string
): Promise<VersionDistributionStats[]> {
  const { logs } = await recentLogs(timeRange)
  return groupLogs(
    logs.filter((log) => !code || log.processCode === code),
    (log) => JSON.stringify(scope(log))
  )
    .map((group) => ({ ...scope(group[0]), ...stats(group) }))
    .sort((a, b) => b.executions - a.executions)
    .slice(0, limit)
}

async function getMockDeploymentRuntimeDiagnostics(): Promise<DeploymentRuntimeDiagnostics> {
  const { listMockDeploymentRoutes } = await import('@/shared/api/mockProcessData')
  const deployed = new Map<string, Set<string>>()
  const aliases = listMockDeploymentRoutes().map((route) => {
    const versions = deployed.get(route.processCode) ?? new Set<string>()
    if (route.stableVersion) versions.add(route.stableVersion)
    if (route.candidateVersion) versions.add(route.candidateVersion)
    deployed.set(route.processCode, versions)
    return {
      namespace: 'default',
      code: route.processCode,
      alias: route.alias,
      desiredRevision: route.revision,
      desiredDeleted: false,
      localReadyRevision: route.revision,
      localReadyDeleted: false,
      state: 'local_ready' as const,
    }
  })
  const deployedVersions = Array.from(deployed, ([code, versions]) => ({
    namespace: 'default',
    code,
    versions: [...versions],
  }))
  const demandedVersions = deployedVersions.flatMap(({ namespace, code, versions }) =>
    versions.map((version) => ({
      namespace,
      code,
      version,
      id: namespace + '/' + code + '@' + version,
    }))
  )
  return {
    timestamp: new Date().toISOString(),
    available: true,
    started: true,
    topology: 'embedded',
    desiredAliasCount: aliases.length,
    localReadyAliasCount: aliases.length,
    pendingAliasCount: 0,
    failedAliasCount: 0,
    aliases,
    inflightCount: 0,
    inflightCapacity: 1000,
    inflightAvailablePermits: 1000,
    failureBackoffMs: 300000,
    retainedRuntimeCount: demandedVersions.length,
    inflightVersions: [],
    demandedVersions,
    pendingReleaseVersions: [],
    backedOffVersions: [],
    deployedVersions,
  }
}

export async function getMetrics(
  timeRange: MonitoringTimeRange = '24h'
): Promise<MonitoringMetrics> {
  if (isOperateMockMode()) return getMockMetrics(timeRange)
  return apiClient.get<MonitoringMetrics>('/api/monitoring/metrics', {
    params: { timeRange },
  })
}

export async function getExecutionTrends(params: {
  timeRange: MonitoringTimeRange
  interval?: '1m' | '5m' | '1h' | '1d'
}): Promise<ExecutionTrend[]> {
  if (isOperateMockMode())
    return getMockTrends(
      params.timeRange,
      params.interval ?? resolveTrendInterval(params.timeRange)
    )
  return apiClient.get<ExecutionTrend[]>('/api/monitoring/trends', { params })
}

export async function getTopProcesses(
  params: { timeRange?: MonitoringTimeRange; limit?: number } = {}
): Promise<TopProcessStats[]> {
  const { timeRange = '24h', limit = 10 } = params
  if (isOperateMockMode()) return getMockTopProcesses(timeRange, limit)
  return apiClient.get<TopProcessStats[]>('/api/monitoring/top-processes', {
    params: { timeRange, limit },
  })
}

export async function getRecentErrors(
  params: { timeRange?: MonitoringTimeRange; limit?: number } = {}
): Promise<ErrorSummary[]> {
  const { timeRange = '24h', limit = 20 } = params
  if (isOperateMockMode()) return getMockErrors(timeRange, limit)
  return apiClient.get<ErrorSummary[]>('/api/monitoring/errors', {
    params: { timeRange, limit },
  })
}

export async function getVersionDistribution(
  params: {
    processCode?: string
    timeRange?: MonitoringTimeRange
    limit?: number
  } = {}
): Promise<VersionDistributionStats[]> {
  const resolvedParams = {
    ...params,
    timeRange: params.timeRange ?? '24h',
    limit: params.limit ?? 20,
  }
  if (isOperateMockMode())
    return getMockVersionDistribution(
      resolvedParams.timeRange,
      resolvedParams.limit,
      params.processCode
    )
  return apiClient.get<VersionDistributionStats[]>('/api/monitoring/version-distribution', {
    params: resolvedParams,
  })
}

export async function getDeploymentRuntimeDiagnostics(): Promise<DeploymentRuntimeDiagnostics> {
  if (isOperateMockMode()) return getMockDeploymentRuntimeDiagnostics()
  return apiClient.get<DeploymentRuntimeDiagnostics>('/api/monitoring/deploy-runtime')
}
