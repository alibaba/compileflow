import { act, renderHook, waitFor } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { listDeployments } from '@/operate/api/deployments'
import { getMetrics } from '@/operate/api/monitoring'
import { useOperateDashboardData } from '@/operate/pages/OperateHome'
import { listDurableRuns } from '@/shared/api/durable'

vi.mock('@/operate/api/deployments', () => ({ listDeployments: vi.fn() }))
vi.mock('@/operate/api/monitoring', () => ({ getMetrics: vi.fn() }))
vi.mock('@/shared/api/durable', () => ({ listDurableRuns: vi.fn() }))

describe('Operate home recovery', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it('retries every failed dashboard source without a page refresh', async () => {
    const deployment = {
      id: 'deployment-1',
      processCode: 'order-process',
    }
    vi.mocked(listDeployments)
      .mockRejectedValueOnce(new Error('deployments unavailable'))
      .mockResolvedValueOnce({ deployments: [deployment], nextCursor: null } as never)
    vi.mocked(getMetrics)
      .mockRejectedValueOnce(new Error('metrics unavailable'))
      .mockResolvedValueOnce({
        processesWithAliases: 1,
        totalExecutions: 2,
        successExecutions: 2,
        failedExecutions: 0,
      } as never)

    const { result } = renderHook(() => useOperateDashboardData('PROCESS'))
    await waitFor(() => expect(result.current.loadFailed).toBe(true))

    act(() => result.current.retry())

    await waitFor(() => expect(result.current.recentDeployments).not.toBeNull())
    expect(result.current.loadFailed).toBe(false)
    expect(result.current.recentDeployments).toEqual([deployment])
    expect(result.current.metrics.map((metric) => metric.value)).toEqual([1, 2, '100.0', 0])
    expect(listDeployments).toHaveBeenCalledTimes(2)
    expect(getMetrics).toHaveBeenCalledTimes(2)
  })

  it('uses persisted Run evidence rather than Process invocation metrics on a Durable host', async () => {
    vi.mocked(listDeployments).mockResolvedValue({ deployments: [], nextCursor: null } as never)
    const page = { items: [], nextCursor: 'more' }
    vi.mocked(listDurableRuns).mockResolvedValue(page)
    const { result } = renderHook(() => useOperateDashboardData('DURABLE'))
    await waitFor(() => expect(result.current.runPage).toEqual(page))
    expect(getMetrics).not.toHaveBeenCalled()
    expect(result.current.metrics).toEqual([])
    expect(listDurableRuns).toHaveBeenCalledExactlyOnceWith({ limit: 6 })
  })

  it('does not infer an execution target when capabilities are unknown', async () => {
    vi.mocked(listDeployments).mockResolvedValue({ deployments: [], nextCursor: null } as never)
    const { result } = renderHook(() => useOperateDashboardData(null))
    await waitFor(() => expect(result.current.recentDeployments).toEqual([]))
    expect(getMetrics).not.toHaveBeenCalled()
    expect(listDurableRuns).not.toHaveBeenCalled()
  })
})
