import { mockLogs } from '@/shared/api/mockAsyncLedger'
import type { ExecutionLog, LogFilterParams, LogListResponse } from '@/shared/contracts'
import { decimalLongSchema } from '@/shared/contracts/decimalLong'

const routeRevisionSchema = decimalLongSchema(1n)

export { mockLogs }

function matchesKeyword(log: ExecutionLog, keyword: string): boolean {
  return [
    log.processCode,
    log.status,
    log.invocationId,
    log.traceId,
    log.namespace,
    log.requestedVersion,
    log.effectiveVersion,
    log.routingSource,
    log.routeAlias,
    log.errorCode,
    log.errorMessage,
  ].some((value) => value?.toLowerCase().includes(keyword))
}

export function listMockLogs(params: LogFilterParams = {}): LogListResponse {
  if (params.routeRevision != null) routeRevisionSchema.parse(params.routeRevision)
  const { page = 1, pageSize = 20 } = params
  const filtered = mockLogs
    .filter((log) => matchesFilters(log, params))
    .sort(
      (a, b) =>
        Date.parse(b.endTime) - Date.parse(a.endTime) || (a.id < b.id ? -1 : a.id > b.id ? 1 : 0)
    )

  const start = (page - 1) * pageSize
  return {
    data: filtered.slice(start, start + pageSize),
    total: filtered.length,
    page,
    pageSize,
  }
}

function matchesFilters(log: ExecutionLog, params: LogFilterParams): boolean {
  const completedAt = Date.parse(log.endTime)
  if (params.startTime && completedAt < Date.parse(params.startTime)) return false
  if (params.endTime && completedAt > Date.parse(params.endTime)) return false
  const exactMatches = [
    [params.processCode, log.processCode],
    [params.invocationId, log.invocationId],
    [params.traceId, log.traceId],
    [params.namespace, log.namespace],
    [params.requestedVersion, log.requestedVersion],
    [params.effectiveVersion, log.effectiveVersion],
    [params.routingSource, log.routingSource],
    [params.routeAlias, log.routeAlias],
  ] as const
  if (
    exactMatches.some(([expected, actual]) => {
      const value = trimQueryText(expected)
      return value !== undefined && value !== actual
    })
  ) {
    return false
  }
  if (params.routeRevision != null && params.routeRevision !== log.routeRevision) return false
  if (params.status && params.status !== 'all' && params.status !== log.status) return false
  const keyword = trimQueryText(params.keyword)?.toLowerCase()
  return !keyword || matchesKeyword(log, keyword)
}

/** StringUtils.trimToNull removes only UTF-16 code units through U+0020. */
function trimQueryText(value: string | null | undefined): string | undefined {
  if (value == null) return undefined
  let start = 0
  let end = value.length
  while (start < end && value.charCodeAt(start) <= 0x20) start++
  while (start < end && value.charCodeAt(end - 1) <= 0x20) end--
  return value.slice(start, end) || undefined
}
