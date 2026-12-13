import apiClient from '@/shared/api/client'
import { isOperateMockMode } from '@/shared/config/buildConfig'
import type {
  ExecutionLog,
  LogExportParams,
  LogFilterParams,
  LogListResponse,
  LogPurgeParams,
  LogPurgeResult,
} from '@/shared/contracts'

export async function listLogs(params: LogFilterParams = {}): Promise<LogListResponse> {
  if (isOperateMockMode()) {
    const { listMockLogs } = await import('./mockLogData')
    return listMockLogs(params)
  }
  return apiClient.get<LogListResponse>('/api/execution-logs', { params })
}

export async function getLogById(id: string): Promise<ExecutionLog> {
  if (isOperateMockMode()) {
    const { mockLogs } = await import('./mockLogData')
    const found = mockLogs.find((log) => log.id === id)
    if (found) return Promise.resolve(found)
    return Promise.reject(new Error(`Mock: log ${id} not found`))
  }
  const log = await apiClient.get<ExecutionLog>(`/api/execution-logs/${id}`)
  if (log?.id !== id) throw new Error('Log response identity mismatch')
  return log
}

export async function exportLogs(params: LogExportParams): Promise<Blob> {
  if (isOperateMockMode()) {
    const { listMockLogs, mockLogs } = await import('./mockLogData')
    const { data } = listMockLogs({ ...params, page: 1, pageSize: mockLogs.length })
    const header =
      'id,processCode,invocationId,traceId,status,startTime,endTime,durationMs,' +
      'namespace,requestedVersion,effectiveVersion,routingSource,' +
      'routeAlias,routeRevision,errorCode,errorMessage\n'
    const rows = data.map((log) =>
      [
        log.id,
        log.processCode,
        log.invocationId,
        log.traceId,
        log.status,
        log.startTime,
        log.endTime,
        log.durationMs,
        log.namespace,
        log.requestedVersion ?? '',
        log.effectiveVersion ?? '',
        log.routingSource ?? '',
        log.routeAlias ?? '',
        log.routeRevision ?? '',
        log.errorCode ?? '',
        log.errorMessage ?? '',
      ]
        .map(escapeCsvCell)
        .join(',')
    )
    return new Blob([header + rows.join('\n') + '\n'], { type: 'text/csv;charset=utf-8' })
  }
  return apiClient.postBlob('/api/execution-logs/export', params)
}

function escapeCsvCell(value: unknown): string {
  const text = String(value ?? '')
  const firstContent = text.trimStart().charAt(0)
  const protectedText = ['=', '+', '-', '@'].includes(firstContent) ? `'${text}` : text
  if (
    protectedText.includes(',') ||
    protectedText.includes('"') ||
    protectedText.includes('\n') ||
    protectedText.includes('\r')
  ) {
    return `"${protectedText.replace(/"/g, '""')}"`
  }
  return protectedText
}

export async function purgeLogs(params: LogPurgeParams): Promise<LogPurgeResult> {
  if (isOperateMockMode()) {
    const { mockLogs } = await import('./mockLogData')
    const cutoff = Date.parse(params.before)
    if (!Number.isFinite(cutoff)) throw new Error('Mock: invalid log purge cutoff')
    let deletedCount = 0
    for (let index = mockLogs.length - 1; index >= 0; index -= 1) {
      if (Date.parse(mockLogs[index].endTime) >= cutoff) continue
      mockLogs.splice(index, 1)
      deletedCount += 1
    }
    return {
      deletedCount,
      hasMore: false,
      purgedAt: new Date().toISOString(),
    }
  }
  return apiClient.post<LogPurgeResult>('/api/execution-logs/purge', params)
}
