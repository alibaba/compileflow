import {
  createOperateMonitoringPath,
  MONITORING_SECTIONS,
  ROUTES,
} from '@/shared/navigation/routes'

export function invocationLedgerPath(invocationId?: string): string {
  if (!invocationId) return createOperateMonitoringPath('invocations')
  return (
    ROUTES.OPERATE_MONITORING +
    '?' +
    new URLSearchParams({ invocationId }) +
    '#' +
    MONITORING_SECTIONS.invocations
  )
}

export function invocationLogsPath(invocationId: string): string {
  return ROUTES.OPERATE_LOGS + '?' + new URLSearchParams({ invocationId })
}
