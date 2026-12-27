import { act, renderHook } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { getDeploymentControlHealth } from '@/operate/api/deployments'
import {
  getDeploymentRuntimeDiagnostics,
  getExecutionTrends,
  getMetrics,
  getRecentErrors,
  getTopProcesses,
  getVersionDistribution,
} from '@/operate/api/monitoring'
import { getAsyncInvocationHealth } from '@/shared/api/processes'
import { TIMEOUTS } from '@/shared/constants'
import type { MonitoringMetrics, MonitoringTimeRange } from '@/shared/contracts'

import { useMonitoringData } from '../useMonitoringData'

vi.mock('@/operate/api/deployments', () => ({ getDeploymentControlHealth: vi.fn() }))
vi.mock('@/shared/api/processes', () => ({ getAsyncInvocationHealth: vi.fn() }))
vi.mock('@/operate/api/monitoring', () => ({
  getDeploymentRuntimeDiagnostics: vi.fn(),
  getExecutionTrends: vi.fn(),
  getMetrics: vi.fn(),
  getRecentErrors: vi.fn(),
  getTopProcesses: vi.fn(),
  getVersionDistribution: vi.fn(),
}))

const metrics: MonitoringMetrics = {
  scope: 'workbench_server',
  totalExecutions: 1,
  successExecutions: 1,
  failedExecutions: 0,
  averageDurationMs: 1,
  processesWithAliases: 1,
  timeRange: '24h',
  windowStart: '2026-08-01T00:00:00Z',
  windowEnd: '2026-08-02T00:00:00Z',
  timestamp: '2026-08-02T00:00:00Z',
}

describe('useMonitoringData polling', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.clearAllMocks()
    vi.mocked(getExecutionTrends).mockResolvedValue([])
    vi.mocked(getTopProcesses).mockResolvedValue([])
    vi.mocked(getRecentErrors).mockResolvedValue([])
    vi.mocked(getVersionDistribution).mockResolvedValue([])
    vi.mocked(getDeploymentRuntimeDiagnostics).mockResolvedValue({
      available: false,
      started: false,
      message: 'not configured',
      timestamp: '2026-08-02T00:00:00Z',
    })
    vi.mocked(getDeploymentControlHealth).mockResolvedValue({
      status: 'UP',
      pendingCount: 0,
      processingCount: 0,
      expiredClaimCount: 0,
      failedCount: 0,
      dispatcherRunning: true,
      outboxStateAvailable: true,
      checkedAt: '2026-08-02T00:00:00Z',
    })
    vi.mocked(getAsyncInvocationHealth).mockResolvedValue({
      status: 'healthy',
      queuedCount: 0,
      readyQueuedCount: 0,
      oldestReadyAgeMs: 0,
      delayedQueuedCount: 0,
      runningCount: 0,
      succeededCount: 0,
      deadLetterCount: 0,
      expiredRunningCount: 0,
      localRunningCount: 0,
      dispatchedCount: 0,
      workerId: 'worker-test',
      leaseDurationMs: 30000,
      concurrency: 4,
      checkedAt: '2026-08-02T00:00:00Z',
    })
  })

  afterEach(() => vi.useRealTimers())

  it('never reads Process invocation statistics or controls on a DURABLE host', async () => {
    vi.mocked(getMetrics).mockResolvedValue(metrics)
    const { result } = renderHook(() => useMonitoringData('24h', 'DURABLE'))
    await act(async () => {
      await Promise.resolve()
    })
    await act(async () => {
      await vi.advanceTimersByTimeAsync(TIMEOUTS.MONITORING_POLL_INTERVAL)
      await result.current.reloadAllData()
      await result.current.reloadOpsData()
    })
    expect(getMetrics).not.toHaveBeenCalled()
    expect(getExecutionTrends).not.toHaveBeenCalled()
    expect(getTopProcesses).not.toHaveBeenCalled()
    expect(getRecentErrors).not.toHaveBeenCalled()
    expect(getVersionDistribution).not.toHaveBeenCalled()
    expect(result.current.data.metrics).toBeNull()
    expect(getDeploymentControlHealth).not.toHaveBeenCalled()
    expect(getDeploymentRuntimeDiagnostics).not.toHaveBeenCalled()
    expect(getAsyncInvocationHealth).not.toHaveBeenCalled()
    expect(result.current.failedSources).toEqual([])
  })

  it('waits for a refresh to finish before scheduling the next poll', async () => {
    let resolveMetrics: (value: MonitoringMetrics) => void = () => undefined
    const firstMetrics = new Promise<MonitoringMetrics>((resolve) => {
      resolveMetrics = resolve
    })
    vi.mocked(getMetrics).mockReturnValueOnce(firstMetrics).mockResolvedValue(metrics)

    renderHook(() => useMonitoringData('24h', 'PROCESS'))
    expect(getMetrics).toHaveBeenCalledOnce()

    await act(async () => {
      await vi.advanceTimersByTimeAsync(TIMEOUTS.MONITORING_POLL_INTERVAL * 2)
    })
    expect(getMetrics).toHaveBeenCalledOnce()

    await act(async () => {
      resolveMetrics(metrics)
      await firstMetrics
    })
    await act(async () => {
      await vi.advanceTimersByTimeAsync(TIMEOUTS.MONITORING_POLL_INTERVAL)
    })

    expect(getMetrics).toHaveBeenCalledTimes(2)
  })

  it('clears the previous window while a new range loads and keeps it absent on failure', async () => {
    let rejectNext!: (error: Error) => void
    const nextMetrics = new Promise<MonitoringMetrics>((_resolve, reject) => {
      rejectNext = reject
    })
    vi.mocked(getMetrics).mockResolvedValueOnce(metrics).mockReturnValueOnce(nextMetrics)
    const { result, rerender } = renderHook(({ range }) => useMonitoringData(range, 'PROCESS'), {
      initialProps: { range: '24h' as MonitoringTimeRange },
    })
    await act(async () => {
      await Promise.resolve()
    })
    expect(result.current.data.metrics).toEqual(metrics)

    rerender({ range: '7d' })
    expect(result.current.loading).toBe(true)
    expect(result.current.data.metrics).toBeNull()
    expect(result.current.failedSources).toEqual([])

    await act(async () => {
      rejectNext(new Error('new window unavailable'))
    })
    expect(result.current.loading).toBe(false)
    expect(result.current.data.metrics).toBeNull()
    expect(result.current.failedSources).toContain('metrics')
  })

  it('retires a manual refresh from an earlier range even when the current range fails', async () => {
    let resolveOld!: (value: MonitoringMetrics) => void
    const oldRefresh = new Promise<MonitoringMetrics>((resolve) => {
      resolveOld = resolve
    })
    vi.mocked(getMetrics)
      .mockResolvedValueOnce(metrics)
      .mockReturnValueOnce(oldRefresh)
      .mockRejectedValueOnce(new Error('new window unavailable'))
    const { result, rerender } = renderHook(({ range }) => useMonitoringData(range, 'PROCESS'), {
      initialProps: { range: '24h' as MonitoringTimeRange },
    })
    await act(async () => {
      await Promise.resolve()
    })
    let refresh!: Promise<void>
    act(() => {
      refresh = result.current.reloadAllData()
    })
    await act(async () => {
      rerender({ range: '7d' })
    })
    expect(result.current.data.metrics).toBeNull()
    expect(result.current.failedSources).toContain('metrics')

    await act(async () => {
      resolveOld(metrics)
      await refresh
    })
    expect(result.current.data.metrics).toBeNull()
    expect(result.current.failedSources).toContain('metrics')
    expect(result.current.loading).toBe(false)
  })

  it('keeps the latest range data when an obsolete response arrives', async () => {
    let resolveOldMetrics: (value: MonitoringMetrics) => void = () => undefined
    const oldMetrics = new Promise<MonitoringMetrics>((resolve) => {
      resolveOldMetrics = resolve
    })
    const latestMetrics: MonitoringMetrics = {
      ...metrics,
      totalExecutions: 7,
      successExecutions: 7,
      timeRange: '7d',
      windowStart: '2026-07-26T00:00:00Z',
    }
    vi.mocked(getMetrics).mockReturnValueOnce(oldMetrics).mockResolvedValue(latestMetrics)

    const { result, rerender } = renderHook(({ range }) => useMonitoringData(range, 'PROCESS'), {
      initialProps: { range: '24h' as MonitoringTimeRange },
    })
    await act(async () => {
      rerender({ range: '7d' })
      await Promise.resolve()
      await Promise.resolve()
    })

    expect(getMetrics).toHaveBeenCalledTimes(2)
    expect(getMetrics).toHaveBeenLastCalledWith('7d')
    expect(result.current.loading).toBe(false)
    expect(result.current.data.metrics).toEqual(latestMetrics)

    await act(async () => {
      resolveOldMetrics(metrics)
      await oldMetrics
    })
    expect(result.current.loading).toBe(false)
    expect(result.current.data.metrics).toEqual(latestMetrics)
  })
})
