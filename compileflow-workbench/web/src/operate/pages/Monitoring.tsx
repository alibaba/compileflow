import { Alert, App, Button, Col, Empty, Pagination, Row, Select, Space, Spin } from 'antd'
import type { TFunction } from 'i18next'
import type { ReactNode } from 'react'
import { useCallback, useEffect, useRef, useState } from 'react'
import { useTranslation } from 'react-i18next'
import { Link, useLocation } from 'react-router-dom'
import {
  Bar,
  BarChart,
  CartesianGrid,
  Legend,
  Line,
  LineChart,
  ResponsiveContainer,
  Tooltip,
  XAxis,
  YAxis,
} from 'recharts'

import { requeueDeploymentDeadLetters } from '@/operate/api/deployments'
import { AsyncInvocationOperations } from '@/operate/components/AsyncInvocationOperations'
import { type MonitoringSource, useMonitoringData } from '@/operate/hooks/useMonitoringData'
import { listAsyncInvocations, requeueAsyncInvocationDeadLetters } from '@/shared/api/processes'
import { FilterBar, MetricGrid, PageHeader } from '@/shared/components/page'
import { useTheme } from '@/shared/contexts/ThemeContext'
import type {
  AsyncInvocationHealth,
  DeploymentControlHealth,
  DeploymentRuntimeAvailableDiagnostics,
  DeploymentRuntimeDiagnostics,
  ErrorSummary,
  ExecutionTrend,
  MonitoringMetrics,
  MonitoringTimeRange,
  TopProcessStats,
  VersionDistributionStats,
} from '@/shared/contracts'
import { toError } from '@/shared/errors'
import { useExecutionCapabilities } from '@/shared/hooks/useExecutionCapabilities'
import { type FilterParsers, useFilterState } from '@/shared/hooks/useFilterState'
import { usePageTitle } from '@/shared/hooks/usePageTitle'
import { formatDateTime } from '@/shared/i18n/dateTime'
import { createLogger } from '@/shared/logging/logger'
import { MONITORING_SECTIONS, ROUTES } from '@/shared/navigation/routes'

import styles from './Monitoring.module.css'

const { Option } = Select
const logger = createLogger('Monitoring')

type RuntimeStatus = 'healthy' | 'degraded' | 'down' | 'stopped' | 'unavailable'

interface ChartColors {
  grid: string
  axis: string
}

const CHART_COLORS_LIGHT: ChartColors = {
  grid: 'var(--border-color)',
  axis: 'var(--text-tertiary)',
}
const CHART_COLORS_DARK: ChartColors = {
  grid: 'rgba(255,255,255,0.12)',
  axis: 'var(--text-tertiary)',
}
const MONITORING_FILTER_DEFAULTS = { timeRange: '24h' as MonitoringTimeRange }
const MONITORING_FILTER_PARSERS: FilterParsers<typeof MONITORING_FILTER_DEFAULTS> = {
  timeRange: (raw) =>
    raw === '1h' || raw === '6h' || raw === '24h' || raw === '7d' || raw === '30d' ? raw : '24h',
}
interface ChartPanelProps {
  title: string
  children: ReactNode
}

interface RuntimeStatProps {
  label: string
  value: ReactNode
}

type OpsAction = () => Promise<unknown>
type ConfirmOpsAction = (
  key: string,
  action: OpsAction,
  success: string,
  title: string,
  content: ReactNode
) => void

interface ChartProps {
  colors: ChartColors
  isDark: boolean
  t: TFunction
}

const tooltipStyle = (isDark: boolean) => ({
  background: isDark ? 'var(--bg-elevated)' : 'var(--bg-primary)',
  border: `1px solid var(--border-color)`,
  borderRadius: 'var(--radius-lg)',
  fontSize: 13,
})

function ChartPanel({ title, children }: ChartPanelProps) {
  return (
    <section className={styles.chartPanel}>
      <header className={styles.chartPanelHeader}>
        <h2 className={styles.chartPanelTitle}>{title}</h2>
      </header>
      <div className={styles.chartPanelBody}>{children}</div>
    </section>
  )
}

function RuntimeStat({ label, value }: RuntimeStatProps) {
  return (
    <div className={styles.runtimeStat}>
      <span>{label}</span>
      <strong>{value}</strong>
    </div>
  )
}

function StatusPill({ status, t }: { status: RuntimeStatus; t: TFunction }) {
  return (
    <span className={`${styles.runtimeStatus} ${styles[`runtimeStatus_${status}`]}`}>
      {t(`monitoring.runtimeStatus.${status}`)}
    </span>
  )
}

function runtimeTopologyLabel(
  topology: DeploymentRuntimeAvailableDiagnostics['topology'],
  t: TFunction
): string {
  return t(`monitoring.runtimeTopology.${topology}`)
}

function StaleDataAlert({ t }: { t: TFunction }) {
  return (
    <Alert
      type="warning"
      showIcon
      title={t('monitoring.staleData')}
      className={styles.runtimeMessage}
    />
  )
}

function metricItems(metrics: MonitoringMetrics | null, t: TFunction) {
  const successRate =
    metrics && metrics.totalExecutions > 0
      ? ((metrics.successExecutions / metrics.totalExecutions) * 100).toFixed(1)
      : '-'

  return [
    {
      key: 'total',
      label: t('monitoring.totalExecutions'),
      value: metrics?.totalExecutions ?? '-',
      accent: 'primary' as const,
    },
    {
      key: 'success',
      label: t('monitoring.successExecutions'),
      value: metrics?.successExecutions ?? '-',
      accent: 'success' as const,
    },
    {
      key: 'failed',
      label: t('monitoring.failedExecutions'),
      value: metrics?.failedExecutions ?? '-',
      accent: 'error' as const,
    },
    {
      key: 'rate',
      label: t('monitoring.successRate'),
      value: successRate,
      suffix: successRate === '-' ? undefined : '%',
      accent:
        successRate !== '-' && Number(successRate) >= 90
          ? ('success' as const)
          : ('warning' as const),
    },
  ]
}

function deployRuntimeStatus(deployRuntime: DeploymentRuntimeDiagnostics): RuntimeStatus {
  if (!deployRuntime.available) return 'unavailable'
  if (deployRuntime.failedAliasCount > 0 || deployRuntime.backedOffVersions.length > 0) {
    return 'degraded'
  }
  return deployRuntime.started ? 'healthy' : 'stopped'
}

function deploymentControlStatus(routingOutboxControl: DeploymentControlHealth): RuntimeStatus {
  if (routingOutboxControl.status === 'UP') return 'healthy'
  if (routingOutboxControl.status === 'DOWN') return 'down'
  return 'degraded'
}

function asyncQueueStatus(asyncHealth: AsyncInvocationHealth): RuntimeStatus {
  return asyncHealth.status === 'healthy' ? 'healthy' : 'degraded'
}

function formatQueueAge(ageMs: number): string {
  if (ageMs < 1000) return `${ageMs} ms`
  if (ageMs < 60000) return `${(ageMs / 1000).toFixed(ageMs < 10000 ? 1 : 0)} s`
  return `${(ageMs / 60000).toFixed(ageMs < 600000 ? 1 : 0)} min`
}

function OpsControlPlanePanel({
  routingOutboxControl,
  asyncHealth,
  staleSources,
  reloadOpsData,
  onAsyncQueueChanged,
  t,
}: {
  routingOutboxControl: DeploymentControlHealth | null
  asyncHealth: AsyncInvocationHealth | null
  staleSources: MonitoringSource[]
  reloadOpsData: () => Promise<void>
  onAsyncQueueChanged: () => void
  t: TFunction
}) {
  const [opsAction, setOpsAction] = useState<string | null>(null)
  const { message, modal } = App.useApp()
  const actionInFlight = useRef(false)
  const confirmationOpen = useRef(false)
  const confirmationDestroy = useRef<(() => void) | undefined>(undefined)
  const mounted = useRef(true)

  useEffect(() => {
    mounted.current = true
    if (!actionInFlight.current) setOpsAction(null)
    return () => {
      mounted.current = false
      confirmationDestroy.current?.()
      confirmationDestroy.current = undefined
      confirmationOpen.current = false
    }
  }, [])

  const runOpsAction = useCallback(
    async (key: string, action: OpsAction, success: string) => {
      if (!mounted.current || actionInFlight.current) return
      actionInFlight.current = true
      try {
        setOpsAction(key)
        await action()
        if (!mounted.current) return
        message.success(success)
        try {
          await reloadOpsData()
        } catch (err) {
          logger.warn('Operation succeeded but monitoring refresh failed', {
            action: key,
            error: toError(err).message,
          })
          message.warning(t('monitoring.opsRefreshFailed'))
        }
      } catch (err) {
        if (!mounted.current) return
        logger.error('Operation control action failed', toError(err), { action: key })
        message.error(
          t(
            key === 'async-requeue'
              ? 'monitoring.invocationRequeueFailed'
              : 'monitoring.opsActionFailed'
          )
        )
        try {
          await reloadOpsData()
        } catch {
          if (mounted.current) message.warning(t('monitoring.opsRefreshFailed'))
        }
      } finally {
        actionInFlight.current = false
        if (mounted.current) setOpsAction(null)
      }
    },
    [message, reloadOpsData, t]
  )

  const confirmOpsAction: ConfirmOpsAction = useCallback(
    (key, action, success, title, content) => {
      if (!mounted.current || confirmationOpen.current || actionInFlight.current) return
      confirmationOpen.current = true
      const confirmation = modal.confirm({
        title,
        content,
        okText: t('common.confirm'),
        cancelText: t('common.cancel'),
        okButtonProps: { danger: true },
        onCancel: () => {
          confirmationOpen.current = false
          confirmationDestroy.current = undefined
        },
        onOk: async () => {
          try {
            await runOpsAction(key, action, success)
          } finally {
            confirmationOpen.current = false
            confirmationDestroy.current = undefined
          }
        },
      })
      confirmationDestroy.current = confirmation.destroy
    },
    [modal, runOpsAction, t]
  )

  return (
    <ChartPanel title={t('monitoring.opsControlPlane')}>
      <Row gutter={[16, 16]}>
        <Col xs={24} lg={12}>
          <DeploymentOutboxCard
            routingOutboxControl={routingOutboxControl}
            stale={staleSources.includes('routingOutboxControl')}
            opsAction={opsAction}
            confirmOpsAction={confirmOpsAction}
            t={t}
          />
        </Col>
        <Col xs={24} lg={12}>
          <AsyncQueueCard
            asyncHealth={asyncHealth}
            stale={staleSources.includes('asyncHealth')}
            opsAction={opsAction}
            confirmOpsAction={confirmOpsAction}
            onAsyncQueueChanged={onAsyncQueueChanged}
            t={t}
          />
        </Col>
      </Row>
    </ChartPanel>
  )
}

function DeploymentOutboxCard({
  routingOutboxControl,
  stale,
  opsAction,
  confirmOpsAction,
  t,
}: {
  routingOutboxControl: DeploymentControlHealth | null
  stale: boolean
  opsAction: string | null
  confirmOpsAction: ConfirmOpsAction
  t: TFunction
}) {
  if (!routingOutboxControl) {
    return <UnavailableOpsCard eyebrow={t('monitoring.deploymentOutbox')} t={t} />
  }

  return (
    <div className={styles.opsCard}>
      <div className={styles.runtimeHeader}>
        <div>
          <div className={styles.runtimeEyebrow}>{t('monitoring.deploymentOutbox')}</div>
          <div className={styles.runtimeTitle}>
            {routingOutboxControl.dispatcherRunning
              ? t('monitoring.deploymentRunning')
              : t('monitoring.deploymentStopped')}
          </div>
        </div>
        <StatusPill status={deploymentControlStatus(routingOutboxControl)} t={t} />
      </div>

      <div className={styles.runtimeStats}>
        <RuntimeStat
          label={t('monitoring.outboxPending')}
          value={routingOutboxControl.pendingCount}
        />
        <RuntimeStat
          label={t('monitoring.outboxProcessing')}
          value={routingOutboxControl.processingCount}
        />
        <RuntimeStat
          label={t('monitoring.outboxExpiredClaims')}
          value={routingOutboxControl.expiredClaimCount}
        />
        <RuntimeStat
          label={t('monitoring.outboxDeadLetters')}
          value={routingOutboxControl.failedCount}
        />
        <RuntimeStat
          label={t('monitoring.dispatcherRunning')}
          value={t(routingOutboxControl.dispatcherRunning ? 'common.yes' : 'common.no')}
        />
      </div>

      {stale && <StaleDataAlert t={t} />}

      <Space wrap>
        <Button
          loading={opsAction === 'deployment-requeue'}
          disabled={opsAction !== null}
          onClick={() =>
            confirmOpsAction(
              'deployment-requeue',
              () => requeueDeploymentDeadLetters(),
              t('monitoring.deploymentDeadLettersRequeued'),
              t('monitoring.requeueDeploymentDeadLettersConfirm'),
              t('monitoring.requeueDeploymentDeadLettersWarning')
            )
          }
        >
          {t('monitoring.requeueDeploymentDeadLetters')}
        </Button>
      </Space>
    </div>
  )
}

function AsyncQueueCard({
  asyncHealth,
  stale,
  opsAction,
  confirmOpsAction,
  onAsyncQueueChanged,
  t,
}: {
  asyncHealth: AsyncInvocationHealth | null
  stale: boolean
  opsAction: string | null
  confirmOpsAction: ConfirmOpsAction
  onAsyncQueueChanged: () => void
  t: TFunction
}) {
  const { message } = App.useApp()
  const [preparingRequeue, setPreparingRequeue] = useState(false)
  const preparing = useRef(false)
  const mounted = useRef(true)
  useEffect(() => {
    mounted.current = true
    if (!preparing.current) setPreparingRequeue(false)
    return () => {
      mounted.current = false
    }
  }, [])

  const prepareRequeue = async () => {
    if (preparing.current || opsAction !== null) return
    preparing.current = true
    setPreparingRequeue(true)
    try {
      const page = await listAsyncInvocations({ status: 'dead_letter', page: 1, pageSize: 100 })
      if (!mounted.current) return
      const invocations = page.data
        .slice(0, 100)
        .filter((invocation) => invocation.status === 'dead_letter')
        .map(({ invocationId, redriveCount }) => ({
          invocationId,
          expectedRedriveCount: redriveCount,
        }))
      if (invocations.length === 0) {
        message.info(t('monitoring.noAsyncDeadLetters'))
        return
      }
      confirmOpsAction(
        'async-requeue',
        async () => {
          try {
            const result = await requeueAsyncInvocationDeadLetters({ invocations })
            if (mounted.current && result.conflictedInvocationIds.length > 0) {
              message.warning(
                t('monitoring.asyncRequeueConflicts', {
                  requeued: result.requeuedInvocationIds.length,
                  conflicts: result.conflictedInvocationIds.length,
                })
              )
            }
            return result
          } finally {
            if (mounted.current) onAsyncQueueChanged()
          }
        },
        t('monitoring.asyncDeadLettersRequeued'),
        t('monitoring.requeueAsyncDeadLettersConfirm', { count: invocations.length }),
        <>
          <p>{t('monitoring.requeueAsyncDeadLettersWarning')}</p>
          <ul style={{ maxHeight: 240, overflowY: 'auto' }}>
            {invocations.map((invocation) => (
              <li key={invocation.invocationId}>
                {t('monitoring.invocationRequeueTarget', {
                  id: invocation.invocationId,
                  redrive: invocation.expectedRedriveCount,
                })}
              </li>
            ))}
          </ul>
        </>
      )
    } catch (error) {
      if (!mounted.current) return
      logger.warn('Failed to prepare async dead-letter redrive', { error: toError(error).message })
      message.error(t('monitoring.asyncRequeuePrepareFailed'))
    } finally {
      preparing.current = false
      if (mounted.current) setPreparingRequeue(false)
    }
  }

  if (!asyncHealth) {
    return <UnavailableOpsCard eyebrow={t('monitoring.asyncInvocationQueue')} t={t} />
  }

  return (
    <div className={styles.opsCard}>
      <div className={styles.runtimeHeader}>
        <div>
          <div className={styles.runtimeEyebrow}>{t('monitoring.asyncInvocationQueue')}</div>
          <div className={styles.runtimeTitle}>{t('monitoring.asyncInvocationQueueTitle')}</div>
        </div>
        <StatusPill status={asyncQueueStatus(asyncHealth)} t={t} />
      </div>

      <div className={styles.runtimeStats}>
        <RuntimeStat label={t('monitoring.asyncReady')} value={asyncHealth.readyQueuedCount} />
        <RuntimeStat
          label={t('monitoring.asyncOldestReady')}
          value={formatQueueAge(asyncHealth.oldestReadyAgeMs)}
        />
        <RuntimeStat label={t('monitoring.asyncDelayed')} value={asyncHealth.delayedQueuedCount} />
        <RuntimeStat label={t('monitoring.asyncRunning')} value={asyncHealth.runningCount} />
        <RuntimeStat label={t('monitoring.asyncExpired')} value={asyncHealth.expiredRunningCount} />
        <RuntimeStat label={t('monitoring.asyncDeadLetters')} value={asyncHealth.deadLetterCount} />
      </div>

      <div className={styles.opsMeta}>
        <span>
          {t('monitoring.asyncWorker')}: {asyncHealth.workerId}
        </span>
        <span>
          {t('monitoring.asyncLease')}: {asyncHealth.leaseDurationMs}ms
        </span>
        <span>
          {t('monitoring.asyncConcurrency')}: {asyncHealth.concurrency}
        </span>
      </div>

      {stale && <StaleDataAlert t={t} />}

      <Space wrap>
        <Button
          loading={preparingRequeue || opsAction === 'async-requeue'}
          disabled={opsAction !== null || preparingRequeue}
          onClick={() => void prepareRequeue()}
        >
          {t('monitoring.requeueAsyncInvocationDeadLetters')}
        </Button>
      </Space>
    </div>
  )
}

function UnavailableOpsCard({ eyebrow, t }: { eyebrow: string; t: TFunction }) {
  return (
    <div className={styles.opsCard}>
      <div className={styles.runtimeHeader}>
        <div>
          <div className={styles.runtimeEyebrow}>{eyebrow}</div>
          <div className={styles.runtimeTitle}>{t('monitoring.statusUnavailable')}</div>
        </div>
        <StatusPill status="unavailable" t={t} />
      </div>
      <Empty description={t('monitoring.noData')} />
    </div>
  )
}

function DeploymentRuntimePanel({
  deployRuntime,
  stale,
  t,
}: {
  deployRuntime: DeploymentRuntimeDiagnostics | null
  stale: boolean
  t: TFunction
}) {
  if (!deployRuntime) {
    return (
      <ChartPanel title={t('monitoring.deployRuntime')}>
        <Empty description={t('monitoring.noData')} />
      </ChartPanel>
    )
  }

  const status = deployRuntimeStatus(deployRuntime)
  if (!deployRuntime.available) {
    return (
      <ChartPanel title={t('monitoring.deployRuntime')}>
        <div className={styles.runtimePanel}>
          <div className={styles.runtimeHeader}>
            <div>
              <div className={styles.runtimeEyebrow}>{t('monitoring.deployRuntimeLocalNode')}</div>
              <div className={styles.runtimeTitle}>{t('monitoring.deployRuntimeUnavailable')}</div>
            </div>
            <StatusPill status="unavailable" t={t} />
          </div>
          <Alert
            type="info"
            showIcon
            title={deployRuntime.message}
            className={styles.runtimeMessage}
          />
        </div>
      </ChartPanel>
    )
  }

  return (
    <ChartPanel title={t('monitoring.deployRuntime')}>
      <div className={styles.runtimePanel}>
        <div className={styles.runtimeHeader}>
          <div>
            <div className={styles.runtimeEyebrow}>{t('monitoring.deployRuntimeLocalNode')}</div>
            <div className={styles.runtimeTitle}>
              {deployRuntime.available
                ? t('monitoring.deployRuntimeAvailable')
                : t('monitoring.deployRuntimeUnavailable')}
            </div>
          </div>
          <StatusPill status={status} t={t} />
        </div>

        <div className={styles.runtimeStats}>
          <RuntimeStat
            label={t('monitoring.runtimeStarted')}
            value={deployRuntime.started ? t('common.yes') : t('common.no')}
          />
          <RuntimeStat
            label={t('monitoring.runtimeTopology')}
            value={runtimeTopologyLabel(deployRuntime.topology, t)}
          />
          <RuntimeStat
            label={t('monitoring.runtimeInflight')}
            value={`${deployRuntime.inflightCount}/${deployRuntime.inflightCapacity}`}
          />
          <RuntimeStat
            label={t('monitoring.runtimeDesiredAliases')}
            value={deployRuntime.desiredAliasCount}
          />
          <RuntimeStat
            label={t('monitoring.runtimeLocalReadyAliases')}
            value={deployRuntime.localReadyAliasCount}
          />
          <RuntimeStat
            label={t('monitoring.runtimePendingAliases')}
            value={deployRuntime.pendingAliasCount}
          />
          <RuntimeStat
            label={t('monitoring.runtimeFailedAliases')}
            value={deployRuntime.failedAliasCount}
          />
          <RuntimeStat
            label={t('monitoring.runtimeDemanded')}
            value={deployRuntime.demandedVersions.length}
          />
          <RuntimeStat
            label={t('monitoring.runtimeBackedOff')}
            value={deployRuntime.backedOffVersions.length}
          />
        </div>

        {stale && <StaleDataAlert t={t} />}

        <RuntimeLists deployRuntime={deployRuntime} t={t} />
      </div>
    </ChartPanel>
  )
}

function RuntimeLists({
  deployRuntime,
  t,
}: {
  deployRuntime: DeploymentRuntimeAvailableDiagnostics
  t: TFunction
}) {
  return (
    <Row gutter={[16, 16]}>
      <Col xs={24}>
        <RuntimeList
          title={t('monitoring.runtimeAliases')}
          emptyText={t('monitoring.noData')}
          pageSize={8}
        >
          {deployRuntime.aliases.map((alias) => (
            <div
              key={`${alias.namespace}/${alias.code}@${alias.alias}`}
              className={styles.runtimeListItem}
            >
              <span>
                {alias.code}@{alias.alias}
              </span>
              <strong>{t(`monitoring.runtimeAliasState.${alias.state}`)}</strong>
              <small>
                {t('monitoring.runtimeAliasRevisions', {
                  desired: alias.desiredRevision,
                  localReady: alias.localReadyRevision,
                })}
                {alias.failureReason ? ` | ${alias.failureReason}` : ''}
              </small>
            </div>
          ))}
        </RuntimeList>
      </Col>
      <Col xs={24} lg={8}>
        <RuntimeList title={t('monitoring.runtimeDemandedList')} emptyText={t('monitoring.noData')}>
          {deployRuntime.demandedVersions.map((version) => (
            <div key={version.id} className={styles.runtimeListItem}>
              <span>{version.code}</span>
              <strong>{version.version}</strong>
            </div>
          ))}
        </RuntimeList>
      </Col>
      <Col xs={24} lg={8}>
        <RuntimeList
          title={t('monitoring.runtimeBackedOffList')}
          emptyText={t('monitoring.noErrors')}
        >
          {deployRuntime.backedOffVersions.map((version) => (
            <div key={version.id} className={styles.runtimeListItem}>
              <span>
                {version.code}@{version.version}
              </span>
              <strong>{Math.ceil(version.remainingMs / 1000)}s</strong>
              <small>{version.reason}</small>
            </div>
          ))}
        </RuntimeList>
      </Col>
      <Col xs={24} lg={8}>
        <RuntimeList title={t('monitoring.runtimeDeployedList')} emptyText={t('monitoring.noData')}>
          {deployRuntime.deployedVersions.map((process) => (
            <div key={`${process.namespace}/${process.code}`} className={styles.runtimeListItem}>
              <span>
                {process.namespace}/{process.code}
              </span>
              <strong>{process.versions.join(', ')}</strong>
            </div>
          ))}
        </RuntimeList>
      </Col>
    </Row>
  )
}

function RuntimeList({
  title,
  emptyText,
  children,
  pageSize = 6,
}: {
  title: string
  emptyText: string
  children: ReactNode[]
  pageSize?: number
}) {
  const { t } = useTranslation()
  const [page, setPage] = useState(1)
  const current = Math.min(page, Math.max(1, Math.ceil(children.length / pageSize)))
  const visible = children.slice((current - 1) * pageSize, current * pageSize)

  return (
    <section className={styles.runtimeList} aria-label={title}>
      <div className={styles.runtimeListTitle}>{title}</div>
      {children.length > 0 ? (
        <>
          {visible}
          <Pagination
            aria-label={title}
            current={current}
            pageSize={pageSize}
            total={children.length}
            onChange={setPage}
            showSizeChanger={false}
            size="small"
            showTotal={(total, range) =>
              t('monitoring.runtimeListRange', { start: range[0], end: range[1], total })
            }
          />
        </>
      ) : (
        <div className={styles.runtimeEmpty}>{emptyText}</div>
      )}
    </section>
  )
}

function ExecutionTrendsChart({
  trends,
  colors,
  isDark,
  t,
}: ChartProps & { trends: ExecutionTrend[] }) {
  const axisTickProps = { fill: colors.axis, fontSize: 12 }
  const title = t('monitoring.executionTrends')
  const formatter = new Intl.DateTimeFormat(
    undefined,
    trends.length > 1 && Date.parse(trends[1].time) - Date.parse(trends[0].time) >= 86400_000
      ? { month: 'short', day: 'numeric' }
      : { hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }
  )
  const tick = (time: string) =>
    Number.isNaN(Date.parse(time)) ? time : formatter.format(new Date(time))
  const chartLabel = [
    title,
    ...trends.map(
      (point) =>
        `${point.time}: ${t('monitoring.success')} ${point.success}, ${t('monitoring.failed')} ${point.failed}`
    ),
  ].join('. ')

  return (
    <ChartPanel title={title}>
      {trends.length > 0 ? (
        <div role="img" aria-label={chartLabel}>
          <ResponsiveContainer width="100%" height={300}>
            <LineChart data={trends} accessibilityLayer={false}>
              <CartesianGrid strokeDasharray="3 4" vertical={false} stroke={colors.grid} />
              <XAxis
                dataKey="time"
                tickFormatter={tick}
                minTickGap={32}
                stroke={colors.axis}
                tick={axisTickProps}
              />
              <YAxis width={38} allowDecimals={false} stroke={colors.axis} tick={axisTickProps} />
              <Tooltip
                labelFormatter={(value) => formatDateTime(String(value))}
                contentStyle={tooltipStyle(isDark)}
              />
              <Legend />
              <Line
                type="monotone"
                dot={false}
                strokeWidth={2.3}
                isAnimationActive={false}
                dataKey="success"
                stroke="var(--success-main)"
                name={t('monitoring.success')}
              />
              <Line
                type="monotone"
                dot={false}
                strokeWidth={2.3}
                isAnimationActive={false}
                dataKey="failed"
                stroke="var(--error-main)"
                name={t('monitoring.failed')}
              />
            </LineChart>
          </ResponsiveContainer>
        </div>
      ) : (
        <Empty description={t('monitoring.noData')} />
      )}
    </ChartPanel>
  )
}

function VersionDistributionChart({
  versionDistribution,
  colors,
  isDark,
  t,
}: ChartProps & { versionDistribution: VersionDistributionStats[] }) {
  const axisTickProps = { fill: colors.axis, fontSize: 12 }
  const title = t('monitoring.versionDistribution')
  const chartData = versionDistribution.map((version) => ({
    ...version,
    routeLabel: [
      `${t('logs.namespace')}: ${version.namespace}`,
      `${t('logs.processCode')}: ${version.processCode}`,
      `${t('logs.routeAlias')}: ${version.routeAlias}`,
      `${t('logs.effectiveVersion')}: ${version.effectiveVersion}`,
      `${t('logs.routingSource')}: ${t(`logs.routingSource.${version.routingSource}`, {
        defaultValue: version.routingSource,
      })}`,
    ].join(' | '),
  }))
  const chartLabel = [
    title,
    ...chartData.map(
      (version) =>
        `${version.routeLabel}; ${t('monitoring.success')} ${version.success}, ${t('monitoring.failed')} ${version.failed}`
    ),
  ].join('. ')

  return (
    <ChartPanel title={title}>
      {versionDistribution.length > 0 ? (
        <div role="img" aria-label={chartLabel}>
          <ResponsiveContainer width="100%" height={260}>
            <BarChart data={chartData} accessibilityLayer={false}>
              <CartesianGrid strokeDasharray="3 4" vertical={false} stroke={colors.grid} />
              <XAxis dataKey="effectiveVersion" stroke={colors.axis} tick={axisTickProps} />
              <YAxis width={38} allowDecimals={false} stroke={colors.axis} tick={axisTickProps} />
              <Tooltip
                contentStyle={tooltipStyle(isDark)}
                labelFormatter={(_, payload) => payload[0]?.payload.routeLabel}
                labelStyle={{ maxWidth: 320, whiteSpace: 'normal', overflowWrap: 'anywhere' }}
              />
              <Legend />
              <Bar
                isAnimationActive={false}
                maxBarSize={42}
                dataKey="success"
                fill="var(--success-main)"
                name={t('monitoring.success')}
              />
              <Bar
                isAnimationActive={false}
                maxBarSize={42}
                dataKey="failed"
                fill="var(--error-main)"
                name={t('monitoring.failed')}
              />
            </BarChart>
          </ResponsiveContainer>
        </div>
      ) : (
        <Empty description={t('monitoring.noData')} />
      )}
    </ChartPanel>
  )
}

function TopProcessesPanel({
  topProcesses,
  colors,
  isDark,
  t,
}: ChartProps & { topProcesses: TopProcessStats[] }) {
  const axisTickProps = { fill: colors.axis, fontSize: 12 }
  const topProcessesTitle = t('monitoring.topProcesses')
  const topProcessesLabel = [
    topProcessesTitle,
    ...topProcesses.map(
      (process) =>
        `${process.processCode}: ${t('monitoring.totalExecutions')} ${process.executionCount}`
    ),
  ].join('. ')

  return (
    <ChartPanel title={topProcessesTitle}>
      {topProcesses.length > 0 ? (
        <div role="img" aria-label={topProcessesLabel}>
          <ResponsiveContainer width="100%" height={300}>
            <BarChart layout="vertical" data={topProcesses} accessibilityLayer={false}>
              <CartesianGrid strokeDasharray="3 4" vertical={false} stroke={colors.grid} />
              <XAxis
                type="number"
                allowDecimals={false}
                stroke={colors.axis}
                tick={axisTickProps}
              />
              <YAxis
                dataKey="processCode"
                type="category"
                width={140}
                stroke={colors.axis}
                tick={axisTickProps}
                tickFormatter={(value: string) =>
                  value.length > 21 ? value.slice(0, 19) + '…' : value
                }
              />
              <Tooltip contentStyle={tooltipStyle(isDark)} />
              <Bar
                isAnimationActive={false}
                maxBarSize={42}
                dataKey="executionCount"
                fill="var(--primary-500)"
                radius={[0, 5, 5, 0]}
              />
            </BarChart>
          </ResponsiveContainer>
        </div>
      ) : (
        <Empty description={t('monitoring.noData')} />
      )}
    </ChartPanel>
  )
}

function RecentErrorsPanel({ errors, t }: { errors: ErrorSummary[]; t: TFunction }) {
  return (
    <ChartPanel title={t('monitoring.recentErrors')}>
      {errors.length > 0 ? (
        <ul className={styles.errorListContainer}>
          {errors.map((error, index) => (
            <li key={`${error.processCode}-${index}`} className={styles.errorItem}>
              <Link
                className={styles.errorFlowCode}
                to={
                  ROUTES.OPERATE_LOGS +
                  '?' +
                  new URLSearchParams({
                    processCode: error.processCode,
                    ...(error.effectiveVersion && { effectiveVersion: error.effectiveVersion }),
                    keyword: error.errorCode,
                    status: 'failed',
                  })
                }
              >
                {error.processCode}
                <span>{t('logs.title')} ↗</span>
              </Link>
              <div className={styles.errorMessage}>{error.errorMessage}</div>
              <div className={styles.errorMeta}>{formatErrorMeta(error, t)}</div>
            </li>
          ))}
        </ul>
      ) : (
        <Empty description={t('monitoring.noErrors')} />
      )}
    </ChartPanel>
  )
}

function formatErrorMeta(error: ErrorSummary, t: TFunction) {
  const version = error.effectiveVersion
    ? `${t('monitoring.version')}: ${error.effectiveVersion} | `
    : ''
  return `${error.errorCode} | ${version}${t('monitoring.errorCount')}: ${error.count} | ${t('monitoring.lastOccurred')}: ${formatDateTime(error.lastOccurred)}`
}

function MonitoringSections({
  processRuntimeEnabled,
  loading,
}: {
  processRuntimeEnabled: boolean
  loading: boolean
}) {
  const { t } = useTranslation()
  const { pathname, search, hash, key } = useLocation()
  const lastLocatedNavigation = useRef<string | null>(null)
  // A route may arrive before its lazy page and initial monitoring data are ready.
  // Locate once per navigation, including repeated clicks on the same link; ordinary data refreshes must not move the user's viewport.
  useEffect(() => {
    if (!hash) {
      lastLocatedNavigation.current = null
      return
    }
    if (
      loading ||
      lastLocatedNavigation.current === key ||
      new URLSearchParams(search).has('invocationId')
    )
      return
    const section = Object.values(MONITORING_SECTIONS).find((id) => `#${id}` === hash)
    if (!section) return
    const element = document.getElementById(section)
    if (!element) return
    lastLocatedNavigation.current = key
    element.focus({ preventScroll: true })
    element.scrollIntoView({ block: 'start', behavior: 'instant' })
  }, [hash, key, loading, search])

  return (
    <nav className={styles.sectionNav} aria-label={t('monitoring.sectionNavigation')}>
      <Link to={{ pathname, search, hash: '#' + MONITORING_SECTIONS.trends }}>
        {t('monitoring.executionTrends')}
      </Link>
      {processRuntimeEnabled && (
        <>
          <Link to={{ pathname, search, hash: '#' + MONITORING_SECTIONS.queues }}>
            {t('monitoring.opsControlPlane')}
          </Link>
          <Link to={{ pathname, search, hash: '#' + MONITORING_SECTIONS.invocations }}>
            {t('monitoring.invocationLedger')}
          </Link>
          <Link to={{ pathname, search, hash: '#' + MONITORING_SECTIONS.runtime }}>
            {t('monitoring.deployRuntime')}
          </Link>
        </>
      )}
    </nav>
  )
}

const Monitoring: React.FC = () => {
  usePageTitle('pageTitle.operate.monitoring')
  const { t } = useTranslation()
  const { theme } = useTheme()
  const [filters, updateFilter] = useFilterState(
    MONITORING_FILTER_DEFAULTS,
    MONITORING_FILTER_PARSERS
  )
  const timeRange = filters.timeRange
  const {
    capabilities,
    error: capabilityError,
    refresh: refreshCapabilities,
  } = useExecutionCapabilities()
  const processRuntimeEnabled = capabilities?.target === 'PROCESS'
  const [asyncLedgerRevision, setAsyncLedgerRevision] = useState(0)
  const { data, failedSources, loading, reloadAllData, reloadOpsData } = useMonitoringData(
    timeRange,
    capabilities?.target
  )
  const refreshAsyncLedger = useCallback(
    () => setAsyncLedgerRevision((revision) => revision + 1),
    []
  )

  const isDark = theme === 'dark'
  const chartProps = { colors: isDark ? CHART_COLORS_DARK : CHART_COLORS_LIGHT, isDark, t }
  const failedSourceNames = failedSources.map((source) => t(`monitoring.source.${source}`))

  return (
    <div className={styles.page}>
      {capabilityError && (
        <Alert
          type="warning"
          showIcon
          title={capabilityError.message}
          action={
            <Button size="small" onClick={() => void refreshCapabilities()}>
              {t('common.retry')}
            </Button>
          }
          className={styles.loadError}
        />
      )}
      {failedSources.length > 0 && (
        <Alert
          type="warning"
          showIcon
          title={t('monitoring.partialLoadError')}
          description={t('monitoring.partialLoadErrorDescription', {
            sources: failedSourceNames.join(', '),
          })}
          action={
            <Button size="small" loading={loading} onClick={() => void reloadAllData()}>
              {t('common.retry')}
            </Button>
          }
          className={styles.loadError}
        />
      )}

      <PageHeader
        accent="operate"
        eyebrow={t('nav.ops.monitoring')}
        title={t('monitoring.title')}
        subtitle={t('monitoring.subtitle')}
      />

      <FilterBar>
        <Select<MonitoringTimeRange>
          value={timeRange}
          onChange={(value) => updateFilter('timeRange', value)}
          style={{ minWidth: 140 }}
          aria-label={t('monitoring.timeRangeLabel')}
        >
          <Option value="1h">{t('monitoring.timeRange.1h')}</Option>
          <Option value="6h">{t('monitoring.timeRange.6h')}</Option>
          <Option value="24h">{t('monitoring.timeRange.24h')}</Option>
          <Option value="7d">{t('monitoring.timeRange.7d')}</Option>
          <Option value="30d">{t('monitoring.timeRange.30d')}</Option>
        </Select>
        <MonitoringSections processRuntimeEnabled={processRuntimeEnabled} loading={loading} />
      </FilterBar>

      <Spin spinning={loading && !capabilityError}>
        <MetricGrid metrics={metricItems(data.metrics, t)} columns={4} />
        <div
          id={MONITORING_SECTIONS.trends}
          tabIndex={-1}
          className={styles.anchorSection + ' ' + styles.trends}
        >
          <Row gutter={20}>
            <Col xs={24} xl={15}>
              <ExecutionTrendsChart trends={data.trends} {...chartProps} />
            </Col>
            <Col xs={24} xl={9}>
              <RecentErrorsPanel errors={data.errors} t={t} />
            </Col>
          </Row>
        </div>
        {processRuntimeEnabled && (
          <>
            <div id={MONITORING_SECTIONS.queues} tabIndex={-1} className={styles.anchorSection}>
              <OpsControlPlanePanel
                routingOutboxControl={data.routingOutboxControl}
                asyncHealth={data.asyncHealth}
                staleSources={failedSources}
                reloadOpsData={reloadOpsData}
                onAsyncQueueChanged={refreshAsyncLedger}
                t={t}
              />
            </div>
            <div
              id={MONITORING_SECTIONS.invocations}
              tabIndex={-1}
              className={styles.anchorSection}
            >
              <AsyncInvocationOperations
                onQueueChanged={reloadOpsData}
                refreshToken={asyncLedgerRevision}
              />
            </div>
            <div id={MONITORING_SECTIONS.runtime} tabIndex={-1} className={styles.anchorSection}>
              <DeploymentRuntimePanel
                deployRuntime={data.deployRuntime}
                stale={failedSources.includes('deployRuntime')}
                t={t}
              />
            </div>
          </>
        )}
        <Row gutter={20} className={styles.chartsRow}>
          <Col xs={24} xl={14}>
            <VersionDistributionChart
              versionDistribution={data.versionDistribution}
              {...chartProps}
            />
          </Col>
          <Col xs={24} xl={10}>
            <TopProcessesPanel topProcesses={data.topProcesses} {...chartProps} />
          </Col>
        </Row>
      </Spin>
    </div>
  )
}

export default Monitoring
