import {
  ArrowRightOutlined,
  ApartmentOutlined,
  FileTextOutlined,
  ClockCircleOutlined,
  DashboardOutlined,
  RocketOutlined,
  ReloadOutlined,
} from '@ant-design/icons'
import { Alert, Button, Empty, Spin } from 'antd'
import { useCallback, useEffect, useState, type ReactNode } from 'react'
import { useTranslation } from 'react-i18next'
import type { NavigateFunction } from 'react-router-dom'
import { useNavigate } from 'react-router-dom'

import { listDeployments } from '@/operate/api/deployments'
import { getMetrics } from '@/operate/api/monitoring'
import ExecutionPulse from '@/operate/components/ExecutionPulse'
import OperationsScenarios from '@/operate/components/OperationsScenarios'
import { listDurableRuns, type DurableRun } from '@/shared/api/durable'
import type { ExecutionCapabilities } from '@/shared/api/execution'
import { LoadErrorAlert } from '@/shared/components/LoadErrorAlert'
import {
  HubPanel,
  HubAction,
  HubActionGrid,
  HubSection,
  HubSurface,
  ListPanel,
  type MetricItem,
  SemanticList,
  SemanticListItem,
  SemanticListMeta,
  SemanticTag,
  statusToTagKind,
} from '@/shared/components/page'
import { StudioStage } from '@/shared/components/page/StudioStage'
import { isStandaloneMode } from '@/shared/config/buildConfig'
import type { Deployment } from '@/shared/contracts'
import { useExecutionCapabilities } from '@/shared/hooks/useExecutionCapabilities'
import { usePageTitle } from '@/shared/hooks/usePageTitle'
import { formatDateTime } from '@/shared/i18n/dateTime'
import {
  executionPath,
  hasProcessObservability,
  type ExecutionTarget,
} from '@/shared/navigation/executionNavigation'
import {
  buildDeploymentDetailPath,
  createOperateDeployWizardPath,
  ROUTES,
} from '@/shared/navigation/routes'

import styles from './OperateHome.module.css'

type Translate = ReturnType<typeof useTranslation>['t']
type RunPage = Awaited<ReturnType<typeof listDurableRuns>>
type RuntimeSnapshot =
  { target: 'PROCESS'; metrics: MetricItem[] } | { target: 'DURABLE'; page: RunPage }

function processMetrics(data: Awaited<ReturnType<typeof getMetrics>>, t: Translate): MetricItem[] {
  const rate =
    data.totalExecutions > 0
      ? ((data.successExecutions / data.totalExecutions) * 100).toFixed(1)
      : '—'
  return [
    { key: 'aliased', label: t('operate.processesWithAliases'), value: data.processesWithAliases },
    { key: 'executions', label: t('operate.processExecutions'), value: data.totalExecutions },
    {
      key: 'success',
      label: t('operate.successRate'),
      value: rate,
      suffix: rate === '—' ? undefined : '%',
    },
    { key: 'failed', label: t('operate.failedExecutions'), value: data.failedExecutions },
  ]
}

async function readRuntimeSnapshot(
  target: ExecutionTarget,
  t: Translate
): Promise<RuntimeSnapshot> {
  if (target === 'DURABLE') return { target, page: await listDurableRuns({ limit: 6 }) }
  return { target, metrics: processMetrics(await getMetrics(), t) }
}

export function useOperateDashboardData(target: ExecutionTarget | null) {
  const { t } = useTranslation()
  const [recentDeployments, setRecentDeployments] = useState<Deployment[] | null>(null)
  const [recentDeploymentsFailed, setRecentDeploymentsFailed] = useState(false)
  const [snapshot, setSnapshot] = useState<RuntimeSnapshot | null>(null)
  const [metricsFailed, setMetricsFailed] = useState(false)
  const [loading, setLoading] = useState(true)
  const [refreshToken, setRefreshToken] = useState(0)
  const retry = useCallback(() => setRefreshToken((token) => token + 1), [])

  useEffect(() => {
    let cancelled = false
    setRecentDeployments(null)
    setRecentDeploymentsFailed(false)
    listDeployments({ limit: 4 })
      .then((response) => {
        if (!cancelled) setRecentDeployments(response.deployments)
      })
      .catch(() => {
        if (!cancelled) setRecentDeploymentsFailed(true)
      })
    return () => {
      cancelled = true
    }
  }, [refreshToken])

  useEffect(() => {
    let cancelled = false
    setSnapshot(null)
    setMetricsFailed(false)
    setLoading(Boolean(target))
    if (target) {
      readRuntimeSnapshot(target, t)
        .then((value) => {
          if (!cancelled) setSnapshot(value)
        })
        .catch(() => {
          if (!cancelled) setMetricsFailed(true)
        })
        .finally(() => {
          if (!cancelled) setLoading(false)
        })
    }
    return () => {
      cancelled = true
    }
  }, [target, refreshToken, t])

  const current = snapshot?.target === target ? snapshot : null
  return {
    loadFailed: metricsFailed || recentDeploymentsFailed,
    metricsFailed,
    loading,
    metrics: current?.target === 'PROCESS' ? current.metrics : [],
    runPage: current?.target === 'DURABLE' ? current.page : null,
    recentDeployments,
    recentDeploymentsFailed,
    refreshToken,
    retry,
  }
}

type DashboardData = ReturnType<typeof useOperateDashboardData>

function runStatusLabel(run: DurableRun, t: Translate) {
  return t(`studio.runStatus.${run.status}`)
}

function RunState({ run }: { run: DurableRun }) {
  const { t } = useTranslation()
  return (
    <span className={styles.runState} data-state={run.status}>
      {runStatusLabel(run, t)}
    </span>
  )
}

function RunSpotlight({ page, navigate }: { page: RunPage; navigate: NavigateFunction }) {
  const { t } = useTranslation()
  const run = page.items[0]
  if (!run) return <div className={styles.signalEmpty}>{t('studio.noRuns')}</div>
  return (
    <button
      className={styles.spotlight}
      onClick={() =>
        navigate(`${ROUTES.OPERATE_DURABLE_RUNS}?runId=${encodeURIComponent(run.runId)}`)
      }
    >
      <div className={styles.spotlightHead}>
        <span className={styles.signalLabel}>{t('studio.recentRun')}</span>
        <RunState run={run} />
      </div>
      <strong className={styles.spotlightName}>{run.processCode}</strong>
      <div className={styles.workSignal}>
        {[
          { label: t('studio.waits'), value: run.activeWork.waits },
          { label: t('studio.timers'), value: run.activeWork.timers },
          { label: t('studio.effects'), value: run.activeWork.effects },
        ].map((item) => (
          <span key={item.label}>
            <b>{item.value}</b>
            {item.label}
          </span>
        ))}
      </div>
      <div className={styles.spotlightFoot}>
        {t('studio.inspectRun')} <ArrowRightOutlined />
      </div>
    </button>
  )
}

function RuntimeSignal({
  capabilities,
  data,
  navigate,
}: {
  capabilities: ExecutionCapabilities | null
  data: DashboardData
  navigate: NavigateFunction
}) {
  const { t } = useTranslation()
  if (!capabilities)
    return <div className={styles.signalEmpty}>{t('studio.connectionDescription')}</div>
  if (data.loading)
    return (
      <div role="status" className={styles.signalEmpty}>
        <Spin size="small" /> {t('common.loading')}
      </div>
    )
  if (data.metricsFailed)
    return (
      <div role="status" className={styles.signalEmpty}>
        {t('studio.signalUnavailable')}
      </div>
    )
  if (capabilities.target === 'DURABLE' && data.runPage)
    return <RunSpotlight page={data.runPage} navigate={navigate} />
  return (
    <div className={styles.signalMetrics}>
      {data.metrics.map((metric) => (
        <div key={metric.key} className={styles.signalMetric} data-metric={metric.key}>
          <span>{metric.label}</span>
          <strong>
            {metric.value}
            <small>{metric.suffix}</small>
          </strong>
        </div>
      ))}
    </div>
  )
}

function OperateStage({
  capabilities,
  data,
  navigate,
  refresh,
}: {
  capabilities: ExecutionCapabilities | null
  data: DashboardData
  navigate: NavigateFunction
  refresh: () => void
}) {
  const { t } = useTranslation()
  const path = executionPath(capabilities?.target)
  const process = capabilities?.target === 'PROCESS'
  const local = isStandaloneMode()
  return (
    <StudioStage className={styles.stage} variant="workspace">
      <div className={styles.stageCopy}>
        <h1>{t('studio.runCenter')}</h1>
        <p>
          {t(
            local
              ? 'standalone.demoIntro'
              : capabilities?.target === 'DURABLE'
                ? 'studio.durableIntro'
                : capabilities
                  ? 'studio.processIntro'
                  : 'studio.connectionDescription'
          )}
        </p>
        <div className={styles.stageActions}>
          {path && (
            <Button type="primary" size="large" onClick={() => navigate(path)}>
              {t(local ? 'standalone.execution' : 'studio.execution')} <ArrowRightOutlined />
            </Button>
          )}
          <Button
            size="large"
            onClick={() => navigate(createOperateDeployWizardPath({ source: 'operate-home' }))}
            icon={<RocketOutlined />}
          >
            {t('operate.deploy')}
          </Button>
          <Button
            icon={<ReloadOutlined />}
            aria-label={t('studio.refreshConnection')}
            onClick={refresh}
          />
        </div>
        {capabilities && !local && (
          <div className={styles.hostLabel}>
            {t('studio.runtime')}{' '}
            <span>
              {capabilities.target === 'DURABLE' ? 'Durable' : 'Process'} ·{' '}
              {t(capabilities.environment === 'PREVIEW' ? 'studio.preview' : 'studio.production')}
            </span>
          </div>
        )}
      </div>
      {process && <ExecutionPulse key={data.refreshToken} />}
      <div className={process ? styles.metricStrip : styles.signalFrame}>
        <RuntimeSignal capabilities={capabilities} data={data} navigate={navigate} />
      </div>
    </StudioStage>
  )
}

function ExploreSection({
  navigate,
  target,
}: {
  navigate: NavigateFunction
  target?: ExecutionTarget
}) {
  const { t } = useTranslation()
  const items: { icon: ReactNode; title: string; desc: string; path: string }[] = [
    {
      icon: <ApartmentOutlined />,
      title: 'operate.processMgmt',
      desc: 'operate.processMgmtDesc',
      path: ROUTES.OPERATE_PROCESSES,
    },
    {
      icon: <RocketOutlined />,
      title: 'operate.deployMgmt',
      desc: 'operate.deployMgmtDesc',
      path: ROUTES.OPERATE_DEPLOYMENTS,
    },
    ...(hasProcessObservability(target)
      ? [
          {
            icon: <DashboardOutlined />,
            title: 'operate.realtimeMonitor',
            desc: 'operate.realtimeMonitorDesc',
            path: ROUTES.OPERATE_MONITORING,
          },
          {
            icon: <FileTextOutlined />,
            title: 'operate.logQuery',
            desc: 'operate.logQueryDesc',
            path: ROUTES.OPERATE_LOGS,
          },
        ]
      : []),
  ]
  return (
    <HubSection title={t('operate.explore')}>
      <HubActionGrid>
        {items.map((item) => (
          <HubAction
            key={item.path}
            icon={item.icon}
            accent="primary"
            title={t(item.title)}
            description={t(item.desc)}
            action={
              <>
                {t('common.open')} <ArrowRightOutlined />
              </>
            }
            onClick={() => navigate(item.path)}
          />
        ))}
      </HubActionGrid>
    </HubSection>
  )
}

function RecentRunsPanel({
  page,
  failed,
  navigate,
}: {
  page: RunPage | null
  failed: boolean
  navigate: NavigateFunction
}) {
  const { t } = useTranslation()
  return (
    <ListPanel
      title={t('studio.recentRuns')}
      icon={<ClockCircleOutlined />}
      action={
        <Button type="link" size="small" onClick={() => navigate(ROUTES.OPERATE_DURABLE_RUNS)}>
          {t('operate.viewAll')}
        </Button>
      }
    >
      {failed ? (
        <Alert type="warning" title={t('studio.signalUnavailable')} />
      ) : (
        <Spin spinning={page === null}>
          {page?.items.length === 0 ? (
            <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('studio.noRuns')} />
          ) : (
            <SemanticList>
              {(page?.items ?? []).map((run) => (
                <SemanticListItem
                  key={run.runId}
                  onActivate={() =>
                    navigate(
                      `${ROUTES.OPERATE_DURABLE_RUNS}?runId=${encodeURIComponent(run.runId)}`
                    )
                  }
                  actions={<RunState run={run} />}
                >
                  <SemanticListMeta
                    title={run.processCode}
                    description={formatDateTime(run.createdAt)}
                  />
                </SemanticListItem>
              ))}
            </SemanticList>
          )}
        </Spin>
      )}
    </ListPanel>
  )
}

function RecentDeploymentsPanel({
  deployments,
  failed,
  navigate,
}: {
  deployments: Deployment[] | null
  failed: boolean
  navigate: NavigateFunction
}) {
  const { t } = useTranslation()

  return (
    <ListPanel
      icon={<ClockCircleOutlined />}
      title={t('operate.recentDeploys')}
      action={
        <Button type="link" size="small" onClick={() => navigate(ROUTES.OPERATE_DEPLOYMENTS)}>
          {t('operate.viewAll')}
        </Button>
      }
    >
      {failed ? (
        <Alert type="warning" showIcon title={t('operate.recentDeploymentsUnavailable')} />
      ) : (
        <Spin spinning={deployments === null}>
          {deployments !== null && deployments.length === 0 ? (
            <Empty
              description={t('operate.noRecentDeployments')}
              image={Empty.PRESENTED_IMAGE_SIMPLE}
            />
          ) : (
            <SemanticList>
              {(deployments ?? []).map((item) => (
                <SemanticListItem
                  key={item.id}
                  actions={
                    <SemanticTag kind={statusToTagKind(item.status)}>
                      {t(`deployment.status.${item.status}`)}
                    </SemanticTag>
                  }
                  onActivate={() => navigate(buildDeploymentDetailPath(item.id))}
                >
                  <SemanticListMeta
                    title={
                      <span className={styles.deployedVersion}>
                        {item.processCode} <small>v{item.version}</small>
                      </span>
                    }
                    description={
                      <span className={styles.deployMeta}>
                        {item.alias}{' '}
                        {item.strategy === 'canary' && item.canaryWeightBps != null && (
                          <>· {t('operate.canaryShare', { share: item.canaryWeightBps / 100 })} </>
                        )}
                        · {formatDateTime(item.deployedAt ?? item.createdAt)}
                      </span>
                    }
                  />
                </SemanticListItem>
              ))}
            </SemanticList>
          )}
        </Spin>
      )}
    </ListPanel>
  )
}

function OperateHome() {
  usePageTitle('pageTitle.operate')
  const navigate = useNavigate()
  const { capabilities, error, refresh } = useExecutionCapabilities()
  const data = useOperateDashboardData(capabilities?.target ?? null)
  const retry = () => {
    void refresh()
    data.retry()
  }

  return (
    <HubSurface className={styles.page}>
      <OperateStage capabilities={capabilities} data={data} navigate={navigate} refresh={retry} />
      {(data.loadFailed || error) && <LoadErrorAlert onRetry={retry} />}
      <div
        className={styles.dashboardGrid}
        data-split={isStandaloneMode() || capabilities?.target === 'DURABLE' || undefined}
      >
        {isStandaloneMode() && <OperationsScenarios />}
        {capabilities?.target === 'DURABLE' && (
          <HubPanel>
            <RecentRunsPanel page={data.runPage} failed={data.metricsFailed} navigate={navigate} />
          </HubPanel>
        )}
        <HubPanel>
          <RecentDeploymentsPanel
            deployments={data.recentDeployments}
            failed={data.recentDeploymentsFailed}
            navigate={navigate}
          />
        </HubPanel>
      </div>
      {!isStandaloneMode() && <ExploreSection navigate={navigate} target={capabilities?.target} />}
    </HubSurface>
  )
}

export default OperateHome
