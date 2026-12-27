import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { ConfigProvider } from 'antd'
import { Activity } from 'react'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { getDeploymentControlHealth, requeueDeploymentDeadLetters } from '@/operate/api/deployments'
import {
  getDeploymentRuntimeDiagnostics,
  getExecutionTrends,
  getMetrics,
  getRecentErrors,
  getTopProcesses,
  getVersionDistribution,
} from '@/operate/api/monitoring'
import { getExecutionCapabilities, type ExecutionCapabilities } from '@/shared/api/execution'
import {
  getAsyncInvocation,
  getAsyncInvocationHealth,
  listAsyncInvocationAttempts,
  listAsyncInvocations,
  requeueAsyncInvocation,
  requeueAsyncInvocationDeadLetters,
} from '@/shared/api/processes'
import { ThemeProvider } from '@/shared/contexts/ThemeContext'
import type { AsyncInvocationResponse } from '@/shared/contracts'
import i18n from '@/shared/i18n'

import Monitoring from '../Monitoring'

vi.mock('@/shared/api/execution', () => ({ getExecutionCapabilities: vi.fn() }))
vi.mock('@/operate/api/deployments', () => ({
  getDeploymentControlHealth: vi.fn(),
  requeueDeploymentDeadLetters: vi.fn(),
}))
vi.mock('@/shared/api/processes', () => ({
  getAsyncInvocation: vi.fn(),
  getAsyncInvocationHealth: vi.fn(),
  listAsyncInvocationAttempts: vi.fn(),
  listAsyncInvocations: vi.fn(),
  requeueAsyncInvocation: vi.fn(),
  requeueAsyncInvocationDeadLetters: vi.fn(),
}))
vi.mock('@/operate/api/monitoring', () => ({
  getDeploymentRuntimeDiagnostics: vi.fn(),
  getExecutionTrends: vi.fn(),
  getMetrics: vi.fn(),
  getRecentErrors: vi.fn(),
  getTopProcesses: vi.fn(),
  getVersionDistribution: vi.fn(),
}))

const deploymentHealth = {
  status: 'UP' as const,
  pendingCount: 7,
  processingCount: 1,
  expiredClaimCount: 0,
  failedCount: 2,
  dispatcherRunning: true,
  outboxStateAvailable: true,
  checkedAt: '2026-08-02T00:00:00Z',
}

const processCapabilities: ExecutionCapabilities = {
  target: 'PROCESS',
  environment: 'PRODUCTION',
  admissionEnabled: false,
  previewEnabled: false,
  resultsEnabled: false,
  operatorEnabled: false,
  routeCompletion: 'LOCAL_EXECUTABLE',
}

const asyncHealth = {
  status: 'healthy' as const,
  queuedCount: 3,
  readyQueuedCount: 2,
  oldestReadyAgeMs: 2500,
  delayedQueuedCount: 1,
  runningCount: 1,
  succeededCount: 10,
  deadLetterCount: 0,
  expiredRunningCount: 0,
  localRunningCount: 1,
  dispatchedCount: 1,
  workerId: 'worker-test',
  leaseDurationMs: 30000,
  concurrency: 4,
  checkedAt: '2026-08-02T00:00:00Z',
}

const deadLetterInvocation: AsyncInvocationResponse = {
  invocationId: 'order-async-42',
  processCode: 'order.fulfill',
  status: 'dead_letter',
  currentAttemptCount: 1,
  totalAttemptCount: 1,
  redriveCount: 0,
  maxAttempts: 1,
  retryDelayMs: 1000,
  createdAt: '2026-08-02T00:00:00Z',
  updatedAt: '2026-08-02T00:01:00Z',
  startedAt: '2026-08-02T00:00:10Z',
  completedAt: '2026-08-02T00:01:00Z',
  routing: {
    namespace: 'default',
    requestedAlias: 'PROD',
    effectiveVersion: '17',
  },
  errorCode: 'LEASE_EXPIRED',
  error: 'Async invocation lease expired',
}

const queuedRedrive: AsyncInvocationResponse = {
  ...deadLetterInvocation,
  status: 'queued',
  currentAttemptCount: 0,
  redriveCount: 1,
  updatedAt: '2026-08-02T00:02:00Z',
  nextAttemptAt: '2026-08-02T00:02:00Z',
  startedAt: undefined,
  completedAt: undefined,
  errorCode: undefined,
  error: undefined,
}

function monitoringPage(initialEntry = '/operate/monitoring') {
  return (
    <ConfigProvider theme={{ token: { motion: false } }}>
      <MemoryRouter initialEntries={[initialEntry]}>
        <ThemeProvider>
          <Monitoring />
        </ThemeProvider>
      </MemoryRouter>
    </ConfigProvider>
  )
}

function renderMonitoring() {
  return render(monitoringPage())
}

async function confirmOperation(title: string) {
  expect((await screen.findAllByText(title)).length).toBeGreaterThan(0)
  await act(async () => {
    const dialogs = screen
      .getAllByRole('dialog')
      .filter((dialog) => within(dialog).queryAllByText(title).length > 0)
    expect(dialogs).toHaveLength(1)
    fireEvent.click(within(dialogs[0]).getByRole('button', { name: /确\s*认/ }))
  })
}

function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((accept) => {
    resolve = accept
  })
  return { promise, resolve }
}

describe('Monitoring operations control plane', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.mocked(getExecutionCapabilities).mockResolvedValue(processCapabilities)
    vi.mocked(getMetrics).mockResolvedValue({
      scope: 'workbench_server',
      totalExecutions: 10,
      successExecutions: 9,
      failedExecutions: 1,
      averageDurationMs: 12,
      processesWithAliases: 2,
      timeRange: '24h',
      windowStart: '2026-08-01T00:00:00Z',
      windowEnd: '2026-08-02T00:00:00Z',
      timestamp: '2026-08-02T00:00:00Z',
    })
    vi.mocked(getExecutionTrends).mockResolvedValue([])
    vi.mocked(getTopProcesses).mockResolvedValue([])
    vi.mocked(getRecentErrors).mockResolvedValue([])
    vi.mocked(getVersionDistribution).mockResolvedValue([])
    vi.mocked(getDeploymentRuntimeDiagnostics).mockResolvedValue({
      available: false,
      started: false,
      message: 'Deploy runtime is not configured',
      timestamp: '2026-08-02T00:00:00Z',
    })
    vi.mocked(getDeploymentControlHealth).mockResolvedValue(deploymentHealth)
    vi.mocked(getAsyncInvocationHealth).mockResolvedValue(asyncHealth)
    vi.mocked(listAsyncInvocations).mockResolvedValue({
      data: [deadLetterInvocation],
      total: 1,
      page: 1,
      pageSize: 10,
    })
    vi.mocked(getAsyncInvocation).mockResolvedValue(deadLetterInvocation)
    vi.mocked(listAsyncInvocationAttempts).mockResolvedValue({
      data: [
        {
          attemptId: 'attempt-1',
          invocationId: deadLetterInvocation.invocationId,
          sequence: '1',
          redriveCount: 0,
          attemptNumber: 1,
          workerId: 'worker-crashed',
          outcome: 'lease_expired',
          disposition: 'dead_lettered',
          startedAt: '2026-08-02T00:00:10Z',
          finishedAt: '2026-08-02T00:01:00Z',
          errorCode: 'LEASE_EXPIRED',
          error: 'Async invocation lease expired',
        },
      ],
      hasMore: false,
    })
    vi.mocked(requeueAsyncInvocation).mockResolvedValue(queuedRedrive)
    vi.mocked(requeueDeploymentDeadLetters).mockResolvedValue({
      requeued: 2,
      requeuedAt: '2026-08-02T00:00:01Z',
      health: deploymentHealth,
    })
    vi.mocked(requeueAsyncInvocationDeadLetters).mockResolvedValue({
      requeuedInvocationIds: ['order-async-42'],
      conflictedInvocationIds: [],
    })
  })

  it('preserves a default-filter fragment, refocuses on repeated navigation and ignores refreshes', async () => {
    const original = Object.getOwnPropertyDescriptor(Element.prototype, 'scrollIntoView')
    const scroll = vi.fn()
    Object.defineProperty(Element.prototype, 'scrollIntoView', {
      configurable: true,
      value: scroll,
    })
    try {
      render(monitoringPage('/operate/monitoring?timeRange=24h#monitoring-invocations'))
      const link = await screen.findByRole('link', { name: i18n.t('monitoring.invocationLedger') })
      await waitFor(() =>
        expect(link).toHaveAttribute('href', '/operate/monitoring#monitoring-invocations')
      )
      const section = document.getElementById('monitoring-invocations')
      await waitFor(() => expect(section).toHaveFocus())
      link.focus()
      fireEvent.click(link)
      await waitFor(() => expect(section).toHaveFocus())
      const count = scroll.mock.calls.length
      link.focus()
      await act(async () => {
        fireEvent.click(screen.getByRole('button', { name: /刷新/ }))
      })
      expect(link).toHaveFocus()
      expect(scroll).toHaveBeenCalledTimes(count)
    } finally {
      if (original) Object.defineProperty(Element.prototype, 'scrollIntoView', original)
      else Reflect.deleteProperty(Element.prototype, 'scrollIntoView')
    }
  })

  it('keeps every runtime diagnostic reachable beyond the first page', async () => {
    vi.mocked(getDeploymentRuntimeDiagnostics).mockResolvedValue({
      available: true,
      started: true,
      topology: 'embedded',
      inflightCount: 0,
      inflightCapacity: 10,
      inflightAvailablePermits: 10,
      failureBackoffMs: 300_000,
      retainedRuntimeCount: 7,
      desiredAliasCount: 9,
      localReadyAliasCount: 8,
      pendingAliasCount: 0,
      failedAliasCount: 1,
      aliases: Array.from({ length: 9 }, (_, index) => ({
        namespace: 'default',
        code: `flow-${index}`,
        alias: 'production',
        desiredRevision: '2',
        localReadyRevision: index === 8 ? '1' : '2',
        desiredDeleted: false,
        localReadyDeleted: false,
        state: index === 8 ? 'failed' : 'local_ready',
        failureReason: index === 8 ? 'Only failure on the last page' : undefined,
      })),
      demandedVersions: Array.from({ length: 7 }, (_, index) => ({
        id: `required-${index}`,
        namespace: 'default',
        code: `required-${index}`,
        version: 'v1',
      })),
      backedOffVersions: Array.from({ length: 7 }, (_, index) => ({
        id: `retry-${index}`,
        namespace: 'default',
        code: `retry-${index}`,
        version: 'v1',
        blockedUntil: '2026-08-02T00:01:00Z',
        remainingMs: 10_000,
        reason: `retry reason ${index}`,
      })),
      deployedVersions: Array.from({ length: 7 }, (_, index) => ({
        namespace: 'default',
        code: `installed-${index}`,
        versions: ['v1'],
      })),
      inflightVersions: [],
      pendingReleaseVersions: [],
      timestamp: '2026-08-02T00:00:00Z',
    })
    renderMonitoring()
    const aliases = await screen.findByRole('region', { name: i18n.t('monitoring.runtimeAliases') })
    expect(
      within(aliases).getByText(
        i18n.t('monitoring.runtimeListRange', { start: 1, end: 8, total: 9 })
      )
    ).toBeVisible()
    fireEvent.click(within(within(aliases).getByTitle('2')).getByRole('button'))
    expect(within(aliases).getByText('flow-8@production')).toBeVisible()
    expect(within(aliases).getByText(/Only failure on the last page/)).toBeVisible()

    for (const [key, finalItem] of [
      ['monitoring.runtimeDemandedList', 'required-6'],
      ['monitoring.runtimeBackedOffList', 'retry-6@v1'],
      ['monitoring.runtimeDeployedList', 'default/installed-6'],
    ]) {
      const region = screen.getByRole('region', { name: i18n.t(key) })
      expect(
        within(region).getByText(
          i18n.t('monitoring.runtimeListRange', { start: 1, end: 6, total: 7 })
        )
      ).toBeVisible()
      fireEvent.click(within(within(region).getByTitle('2')).getByRole('button'))
      expect(within(region).getByText(finalItem)).toBeVisible()
    }
  })

  it('distinguishes version distribution groups by process, namespace, alias and routing source', async () => {
    const common = {
      effectiveVersion: '1.0',
      executions: 10,
      success: 9,
      failed: 1,
      averageDurationMs: 12,
      successRate: 90,
    }
    vi.mocked(getVersionDistribution).mockResolvedValue([
      {
        ...common,
        namespace: 'default',
        processCode: 'orders',
        routeAlias: 'production',
        routingSource: 'alias',
      },
      {
        ...common,
        namespace: 'payments',
        processCode: 'refunds',
        routeAlias: 'staging',
        routingSource: 'alias',
      },
      {
        ...common,
        namespace: 'default',
        processCode: 'orders',
        routeAlias: 'unattributed',
        routingSource: 'version',
      },
      {
        ...common,
        namespace: 'default',
        processCode: 'orders',
        routeAlias: 'production',
        routingSource: 'alias',
        effectiveVersion: 'unresolved',
        success: 0,
        failed: 10,
        successRate: 0,
      },
    ])

    renderMonitoring()

    const chart = await screen.findByRole('img', { name: /^版本分布/ })
    expect(chart).toHaveAccessibleName(
      /命名空间: default.*流程编码: orders.*路由别名: production.*实际版本: 1\.0.*路由来源: 别名路由/
    )
    expect(chart).toHaveAccessibleName(
      /命名空间: payments.*流程编码: refunds.*路由别名: staging.*实际版本: 1\.0.*路由来源: 别名路由/
    )
    expect(chart).toHaveAccessibleName(
      /流程编码: orders.*路由别名: unattributed.*实际版本: 1\.0.*路由来源: 指定版本/
    )
    expect(chart).toHaveAccessibleName(/流程编码: orders.*实际版本: unresolved.*成功 0.*失败 10/)
  })

  it('keeps PROCESS-only monitoring requests and controls unavailable until capabilities are known', async () => {
    const pendingCapabilities = deferred<ExecutionCapabilities>()
    vi.mocked(getExecutionCapabilities).mockReturnValueOnce(pendingCapabilities.promise)
    renderMonitoring()
    await waitFor(() => expect(getExecutionCapabilities).toHaveBeenCalledOnce())
    expect(getDeploymentControlHealth).not.toHaveBeenCalled()
    expect(getDeploymentRuntimeDiagnostics).not.toHaveBeenCalled()
    expect(getAsyncInvocationHealth).not.toHaveBeenCalled()
    expect(listAsyncInvocations).not.toHaveBeenCalled()

    await act(async () => {
      pendingCapabilities.resolve({
        ...processCapabilities,
        target: 'DURABLE',
        routeCompletion: 'AUTHORITY_VISIBLE',
      })
      await pendingCapabilities.promise
    })
    expect(await screen.findByText('当前主机使用 Durable 执行。')).toBeVisible()
    expect(screen.getByRole('link', { name: '执行与运行' })).toHaveAttribute(
      'href',
      '/operate/durable-runs'
    )
    expect(getMetrics).not.toHaveBeenCalled()
    expect(getExecutionTrends).not.toHaveBeenCalled()
    expect(getVersionDistribution).not.toHaveBeenCalled()
    expect(getRecentErrors).not.toHaveBeenCalled()
    expect(getTopProcesses).not.toHaveBeenCalled()
    expect(getDeploymentControlHealth).not.toHaveBeenCalled()
    expect(getDeploymentRuntimeDiagnostics).not.toHaveBeenCalled()
    expect(getAsyncInvocationHealth).not.toHaveBeenCalled()
    expect(listAsyncInvocations).not.toHaveBeenCalled()
    expect(screen.queryByRole('button', { name: '重新入队部署死信任务' })).not.toBeInTheDocument()
    expect(screen.queryByText('异步调用重试队列（持久化）')).not.toBeInTheDocument()
  })

  it('fails closed on capability errors and enables PROCESS monitoring after a successful retry', async () => {
    vi.mocked(getExecutionCapabilities).mockRejectedValueOnce(new Error('Capabilities unavailable'))
    renderMonitoring()
    expect(await screen.findByText('Capabilities unavailable')).toBeInTheDocument()
    expect(getDeploymentControlHealth).not.toHaveBeenCalled()
    expect(getDeploymentRuntimeDiagnostics).not.toHaveBeenCalled()
    expect(getAsyncInvocationHealth).not.toHaveBeenCalled()
    expect(listAsyncInvocations).not.toHaveBeenCalled()

    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }))
    await waitFor(() => expect(getDeploymentControlHealth).toHaveBeenCalledOnce())
    expect(getDeploymentRuntimeDiagnostics).toHaveBeenCalledOnce()
    expect(getAsyncInvocationHealth).toHaveBeenCalledOnce()
    await waitFor(() => expect(listAsyncInvocations).toHaveBeenCalledOnce())
    expect(screen.queryByText('Capabilities unavailable')).not.toBeInTheDocument()
  })

  it('keeps operations data available when an independent metrics source fails', async () => {
    vi.mocked(getMetrics).mockRejectedValueOnce(new Error('metrics unavailable'))

    renderMonitoring()

    expect(await screen.findByText('部分监控数据刷新失败')).toBeInTheDocument()
    expect(screen.getByText(/暂不可用：执行指标/)).toBeInTheDocument()
    expect(screen.getByText('部署任务投递中')).toBeInTheDocument()
    expect(screen.getByText('异步调用重试队列（持久化）')).toBeInTheDocument()
    expect(screen.getByText('2.5 s')).toBeInTheDocument()
  })

  it('retries every failed monitoring source without waiting for the next poll', async () => {
    vi.mocked(getMetrics).mockRejectedValueOnce(new Error('metrics unavailable'))

    renderMonitoring()
    expect(await screen.findByText('部分监控数据刷新失败')).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: /重\s*试/ }))

    await waitFor(() => expect(getMetrics).toHaveBeenCalledTimes(2))
    await waitFor(() => expect(screen.queryByText('部分监控数据刷新失败')).not.toBeInTheDocument())
  })

  it('refreshes deployment health after an operator requeues dead letters', async () => {
    vi.mocked(getDeploymentControlHealth)
      .mockResolvedValueOnce(deploymentHealth)
      .mockResolvedValue({
        ...deploymentHealth,
        pendingCount: 0,
        failedCount: 0,
        dispatcherRunning: false,
      })

    renderMonitoring()
    const requeue = await screen.findByRole('button', { name: '重新入队部署死信任务' })
    fireEvent.click(requeue)
    fireEvent.click(requeue)
    expect(requeueDeploymentDeadLetters).not.toHaveBeenCalled()
    expect(await screen.findAllByRole('dialog')).toHaveLength(1)
    await confirmOperation('确认重新入队全部部署死信任务？')

    await waitFor(() => expect(requeueDeploymentDeadLetters).toHaveBeenCalledOnce())
    await waitFor(() => expect(getDeploymentControlHealth).toHaveBeenCalledTimes(2))
    expect(await screen.findByText('部署任务投递已停止')).toBeInTheDocument()
    expect(screen.getByText('否')).toBeInTheDocument()
  })

  it('restores confirmation ownership after effect replay without releasing an active command', async () => {
    const request = deferred<Awaited<ReturnType<typeof requeueDeploymentDeadLetters>>>()
    vi.mocked(requeueDeploymentDeadLetters).mockReturnValue(request.promise)
    const activity = (mode: 'visible' | 'hidden') => (
      <Activity mode={mode}>{monitoringPage()}</Activity>
    )
    const { rerender } = render(activity('visible'))
    fireEvent.click(await screen.findByRole('button', { name: '重新入队部署死信任务' }))
    expect(await screen.findByRole('dialog')).toBeInTheDocument()

    rerender(activity('hidden'))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    expect(requeueDeploymentDeadLetters).not.toHaveBeenCalled()

    rerender(activity('visible'))
    fireEvent.click(await screen.findByRole('button', { name: '重新入队部署死信任务' }))
    await confirmOperation('确认重新入队全部部署死信任务？')
    await waitFor(() => expect(requeueDeploymentDeadLetters).toHaveBeenCalledOnce())

    rerender(activity('hidden'))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    rerender(activity('visible'))
    expect(await screen.findByRole('button', { name: /重新入队部署死信任务/ })).toBeDisabled()
    expect(requeueDeploymentDeadLetters).toHaveBeenCalledOnce()

    await act(async () => {
      request.resolve({
        requeued: 2,
        requeuedAt: '2026-08-02T00:00:01Z',
        health: deploymentHealth,
      })
      await request.promise
    })
    await waitFor(() =>
      expect(screen.getByRole('button', { name: '重新入队部署死信任务' })).toBeEnabled()
    )
  })

  it('settles the action view when its command completes while effects are stopped', async () => {
    const request = deferred<Awaited<ReturnType<typeof requeueDeploymentDeadLetters>>>()
    vi.mocked(requeueDeploymentDeadLetters).mockReturnValue(request.promise)
    const activity = (mode: 'visible' | 'hidden') => (
      <Activity mode={mode}>{monitoringPage()}</Activity>
    )
    const { rerender } = render(activity('visible'))
    fireEvent.click(await screen.findByRole('button', { name: '重新入队部署死信任务' }))
    await confirmOperation('确认重新入队全部部署死信任务？')
    await waitFor(() => expect(requeueDeploymentDeadLetters).toHaveBeenCalledOnce())

    rerender(activity('hidden'))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    await act(async () => {
      request.resolve({
        requeued: 2,
        requeuedAt: '2026-08-02T00:00:01Z',
        health: deploymentHealth,
      })
      await request.promise
    })

    rerender(activity('visible'))
    expect(await screen.findByRole('button', { name: /重新入队部署死信任务/ })).toBeEnabled()
    expect(requeueDeploymentDeadLetters).toHaveBeenCalledOnce()
  })

  it('localizes the deployment dispatcher state', async () => {
    renderMonitoring()

    expect(await screen.findByText('部署任务投递中')).toBeInTheDocument()
    expect(screen.getByText('是')).toBeInTheDocument()
    expect(screen.queryByText('on')).not.toBeInTheDocument()
  })

  it('localizes runtime status and topology values instead of exposing internal enums', async () => {
    vi.mocked(getDeploymentRuntimeDiagnostics).mockResolvedValue({
      available: true,
      started: true,
      topology: 'embedded',
      inflightCount: 0,
      inflightCapacity: 10,
      inflightAvailablePermits: 10,
      failureBackoffMs: 300_000,
      retainedRuntimeCount: 0,
      desiredAliasCount: 0,
      localReadyAliasCount: 0,
      pendingAliasCount: 0,
      failedAliasCount: 0,
      aliases: [],
      demandedVersions: [],
      backedOffVersions: [],
      deployedVersions: [],
      inflightVersions: [],
      pendingReleaseVersions: [],
      timestamp: '2026-08-02T00:00:00Z',
    })

    renderMonitoring()

    expect(await screen.findByText('内嵌')).toBeInTheDocument()
    expect(screen.getAllByText('健康').length).toBeGreaterThan(0)
    expect(screen.queryByText('embedded')).not.toBeInTheDocument()
  })

  it('refreshes the invocation ledger after a bounded dead-letter redrive', async () => {
    renderMonitoring()
    expect(await screen.findByText('order.fulfill')).toBeInTheDocument()

    fireEvent.click(screen.getByRole('button', { name: '重新入队异步调用死信' }))
    expect(requeueAsyncInvocationDeadLetters).not.toHaveBeenCalled()
    await confirmOperation('确认重新入队这 1 条异步调用死信？')

    await waitFor(() => expect(requeueAsyncInvocationDeadLetters).toHaveBeenCalledOnce())
    await waitFor(() => expect(listAsyncInvocations).toHaveBeenCalledTimes(3))
    expect(listAsyncInvocations).toHaveBeenCalledWith({
      status: 'dead_letter',
      page: 1,
      pageSize: 100,
    })
    expect(requeueAsyncInvocationDeadLetters).toHaveBeenCalledWith({
      invocations: [{ invocationId: 'order-async-42', expectedRedriveCount: 0 }],
    })
  })

  it('marks the last known deployment health as stale when post-operation refresh fails', async () => {
    vi.mocked(getDeploymentControlHealth)
      .mockResolvedValueOnce(deploymentHealth)
      .mockRejectedValue(new Error('health unavailable'))

    renderMonitoring()
    expect(await screen.findByText('部署任务投递中')).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: '重新入队部署死信任务' }))
    await confirmOperation('确认重新入队全部部署死信任务？')

    expect(await screen.findByText('刷新失败，显示上次加载的数据')).toBeInTheDocument()
    expect(screen.getByText('部署任务投递中')).toBeInTheDocument()
    expect(screen.getByText(/暂不可用：部署任务队列/)).toBeInTheDocument()
  })

  it('cancels a batch dead-letter requeue without changing server state', async () => {
    renderMonitoring()
    fireEvent.click(await screen.findByRole('button', { name: '重新入队异步调用死信' }))
    expect(
      (await screen.findAllByText('确认重新入队这 1 条异步调用死信？')).length
    ).toBeGreaterThan(0)
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: /取\s*消/ }))

    expect(requeueAsyncInvocationDeadLetters).not.toHaveBeenCalled()
  })

  it('submits the reviewed batch generations even when the underlying page later changes', async () => {
    const reviewed = { ...deadLetterInvocation, redriveCount: 3 }
    vi.mocked(listAsyncInvocations).mockImplementation(async (params) => ({
      data: [params?.status === 'dead_letter' ? reviewed : deadLetterInvocation],
      total: 1,
      page: 1,
      pageSize: params?.pageSize ?? 10,
    }))
    vi.mocked(requeueAsyncInvocationDeadLetters).mockResolvedValue({
      requeuedInvocationIds: [],
      conflictedInvocationIds: [reviewed.invocationId],
    })
    renderMonitoring()
    fireEvent.click(await screen.findByRole('button', { name: '重新入队异步调用死信' }))
    expect(await screen.findByText('order-async-42 · 重投代次 3')).toBeInTheDocument()
    reviewed.redriveCount = 4
    await confirmOperation('确认重新入队这 1 条异步调用死信？')
    await waitFor(() =>
      expect(requeueAsyncInvocationDeadLetters).toHaveBeenCalledWith({
        invocations: [{ invocationId: reviewed.invocationId, expectedRedriveCount: 3 }],
      })
    )
    expect(
      await screen.findByText(/已重新入队 0 条，另有 1 条状态已变化或不可用/)
    ).toBeInTheDocument()
    await waitFor(() => expect(listAsyncInvocations).toHaveBeenCalledTimes(3))
    expect(requeueAsyncInvocationDeadLetters).toHaveBeenCalledOnce()
  })

  it('does not open a batch confirmation when the review read fails', async () => {
    vi.mocked(listAsyncInvocations)
      .mockResolvedValueOnce({ data: [deadLetterInvocation], total: 1, page: 1, pageSize: 10 })
      .mockRejectedValue(new Error('review unavailable'))
    renderMonitoring()
    expect(await screen.findByText('order.fulfill')).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: '重新入队异步调用死信' }))
    expect(
      await screen.findByText('无法读取待核实的调用记录，尚未提交重投请求。')
    ).toBeInTheDocument()
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    expect(requeueAsyncInvocationDeadLetters).not.toHaveBeenCalled()
  })

  it('does not refresh or notify after leaving during a batch requeue', async () => {
    const request = deferred<Awaited<ReturnType<typeof requeueDeploymentDeadLetters>>>()
    vi.mocked(requeueDeploymentDeadLetters).mockReturnValue(request.promise)
    const { unmount } = renderMonitoring()
    fireEvent.click(await screen.findByRole('button', { name: '重新入队部署死信任务' }))
    await confirmOperation('确认重新入队全部部署死信任务？')
    await waitFor(() => expect(requeueDeploymentDeadLetters).toHaveBeenCalledOnce())

    unmount()
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    request.resolve({
      requeued: 2,
      requeuedAt: '2026-08-02T00:00:01Z',
      health: deploymentHealth,
    })
    await request.promise

    expect(getDeploymentControlHealth).toHaveBeenCalledOnce()
    expect(screen.queryByText('部署死信任务已重新入队')).not.toBeInTheDocument()
    expect(screen.queryByText('操作失败')).not.toBeInTheDocument()
    expect(screen.queryByText('操作已完成，但状态刷新失败')).not.toBeInTheDocument()
  })

  it('shows the physical attempt ledger even when an attempt produced no execution trace', async () => {
    renderMonitoring()

    expect(await screen.findByText('order.fulfill')).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: /查看/ }))

    expect(await screen.findByText(/worker-crashed/)).toBeInTheDocument()
    expect(screen.getAllByText('LEASE_EXPIRED').length).toBeGreaterThan(0)
    expect(screen.getByText('租约过期')).toBeInTheDocument()
    expect(screen.queryByText(/^trace:/)).not.toBeInTheDocument()
    expect(listAsyncInvocationAttempts).toHaveBeenCalledWith('order-async-42', { limit: 20 })
  })

  it('requires confirmation before redriving one dead-letter invocation', async () => {
    renderMonitoring()
    fireEvent.click(await screen.findByRole('button', { name: /查看/ }))
    fireEvent.click(await screen.findByRole('button', { name: '重新入队' }))
    expect(await screen.findByText('是否重新入队这条死信调用？')).toBeInTheDocument()
    const confirm = screen.getByRole('button', { name: /确\s*认/ })
    fireEvent.click(confirm)
    fireEvent.click(confirm)

    await waitFor(() => expect(requeueAsyncInvocation).toHaveBeenCalledWith('order-async-42', 0))
    expect(requeueAsyncInvocation).toHaveBeenCalledOnce()
    await waitFor(() => expect(getAsyncInvocationHealth).toHaveBeenCalledTimes(2))
  })

  it('refreshes a rejected single redrive without retrying the new generation', async () => {
    vi.mocked(requeueAsyncInvocation).mockRejectedValue(new Error('409 stale redrive generation'))
    vi.mocked(getAsyncInvocation)
      .mockResolvedValueOnce(deadLetterInvocation)
      .mockResolvedValue({ ...deadLetterInvocation, redriveCount: 1 })
    renderMonitoring()
    fireEvent.click(await screen.findByRole('button', { name: /查看/ }))
    const requeue = await screen.findByRole('button', { name: '重新入队' })
    await waitFor(() => expect(requeue).toBeEnabled())
    fireEvent.click(requeue)
    expect(await screen.findByText('order-async-42 · 重投代次 0')).toBeInTheDocument()
    await confirmOperation('是否重新入队这条死信调用？')
    expect(
      await screen.findByText('尚未确认重投结果，正在刷新状态。请核对后再提交。')
    ).toBeInTheDocument()
    await waitFor(() => expect(getAsyncInvocation).toHaveBeenCalledTimes(2))
    expect(requeueAsyncInvocation).toHaveBeenCalledExactlyOnceWith('order-async-42', 0)
  })

  it('keeps the last successful invocation page when a manual refresh fails', async () => {
    vi.mocked(listAsyncInvocations)
      .mockResolvedValueOnce({ data: [deadLetterInvocation], total: 1, page: 1, pageSize: 10 })
      .mockRejectedValue(new Error('ledger unavailable'))

    renderMonitoring()
    expect(await screen.findByText('order.fulfill')).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: /刷新/ }))

    expect(await screen.findByText('调用记录刷新失败，显示上次加载的数据')).toBeInTheDocument()
    expect(screen.getByText('order.fulfill')).toBeInTheDocument()
  })

  it('reports an uncertain batch after a partial commit without replaying newer generations', async () => {
    let firstCommitted = false
    const second = { ...deadLetterInvocation, invocationId: 'order-async-43' }
    vi.mocked(listAsyncInvocations).mockImplementation(async (params) => ({
      data: [{ ...deadLetterInvocation, redriveCount: firstCommitted ? 1 : 0 }, second],
      total: 2,
      page: 1,
      pageSize: params?.pageSize ?? 10,
    }))
    vi.mocked(requeueAsyncInvocationDeadLetters).mockImplementation(async () => {
      firstCommitted = true
      throw new Error('response lost after first member committed')
    })

    renderMonitoring()
    fireEvent.click(await screen.findByRole('button', { name: '重新入队异步调用死信' }))
    await confirmOperation('确认重新入队这 2 条异步调用死信？')
    await waitFor(() => expect(listAsyncInvocations).toHaveBeenCalledTimes(3))
    expect(requeueAsyncInvocationDeadLetters).toHaveBeenCalledExactlyOnceWith({
      invocations: [
        { invocationId: 'order-async-42', expectedRedriveCount: 0 },
        { invocationId: 'order-async-43', expectedRedriveCount: 0 },
      ],
    })
    expect(
      await screen.findByText('尚未确认重投结果，正在刷新状态。请核对后再提交。')
    ).toBeInTheDocument()
    expect(screen.queryByText('操作失败')).not.toBeInTheDocument()
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
  })
})
