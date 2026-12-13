import { act, renderHook } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { listAsyncInvocations } from '@/shared/api/processes'
import { TIMEOUTS } from '@/shared/constants'
import type { AsyncInvocationListResponse, AsyncInvocationSummary } from '@/shared/contracts'

import { useAsyncInvocationLedger } from '../useAsyncInvocationLedger'

vi.mock('@/shared/api/processes', () => ({ listAsyncInvocations: vi.fn() }))

const emptyPage: AsyncInvocationListResponse = {
  data: [],
  total: 0,
  page: 1,
  pageSize: 10,
}

function invocation(index: number, processCode = 'order.fulfill'): AsyncInvocationSummary {
  return {
    invocationId: `${processCode}-${index}`,
    processCode,
    status: 'dead_letter',
    currentAttemptCount: 1,
    totalAttemptCount: 1,
    redriveCount: 0,
    maxAttempts: 1,
    retryDelayMs: 1000,
    createdAt: '2026-12-12T00:00:00Z',
    updatedAt: '2026-12-12T00:00:00Z',
  }
}

function invocationPage(total: number, page = 1, processCode = 'order.fulfill') {
  return {
    ...emptyPage,
    page,
    total,
    data: Array.from({ length: total }, (_, index) => invocation(index + 1, processCode)).slice(
      (page - 1) * emptyPage.pageSize,
      page * emptyPage.pageSize
    ),
  }
}

describe('useAsyncInvocationLedger polling', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    vi.clearAllMocks()
  })

  afterEach(() => vi.useRealTimers())

  it('waits for the current request before scheduling another poll', async () => {
    let resolveFirst: (value: AsyncInvocationListResponse) => void = () => undefined
    const firstRequest = new Promise<AsyncInvocationListResponse>((resolve) => {
      resolveFirst = resolve
    })
    vi.mocked(listAsyncInvocations).mockReturnValueOnce(firstRequest).mockResolvedValue(emptyPage)

    renderHook(() => useAsyncInvocationLedger(0))
    expect(listAsyncInvocations).toHaveBeenCalledOnce()

    await act(async () => {
      await vi.advanceTimersByTimeAsync(TIMEOUTS.MONITORING_POLL_INTERVAL * 2)
    })
    expect(listAsyncInvocations).toHaveBeenCalledOnce()

    await act(async () => {
      resolveFirst(emptyPage)
      await firstRequest
    })
    await act(async () => {
      await vi.advanceTimersByTimeAsync(TIMEOUTS.MONITORING_POLL_INTERVAL)
    })

    expect(listAsyncInvocations).toHaveBeenCalledTimes(2)
  })

  it.each([
    { total: 14, lastPage: 2 },
    { total: 0, lastPage: 1 },
  ])(
    'recovers to page $lastPage when the polled total shrinks to $total',
    async ({ total, lastPage }) => {
      let currentTotal = 31
      vi.mocked(listAsyncInvocations).mockImplementation(async (params) =>
        invocationPage(currentTotal, params?.page)
      )
      const { result } = renderHook(() => useAsyncInvocationLedger(0))
      await act(async () => undefined)
      await act(async () => result.current.setPage(4))
      expect(result.current.invocations.data).toEqual([invocation(31)])

      currentTotal = total
      await act(async () => {
        await vi.advanceTimersByTimeAsync(TIMEOUTS.MONITORING_POLL_INTERVAL)
      })

      expect(result.current.page).toBe(lastPage)
      expect(result.current.invocations).toEqual({
        data: invocationPage(total, lastPage).data,
        total,
      })
      expect(result.current.loading).toBe(false)
      expect(result.current.stale).toBe(false)
      expect(listAsyncInvocations).toHaveBeenLastCalledWith(
        expect.objectContaining({ page: lastPage })
      )
    }
  )

  it('loads the remaining dead letters after requeueing the last row on the final page', async () => {
    let currentTotal = 11
    vi.mocked(listAsyncInvocations).mockImplementation(async (params) =>
      invocationPage(currentTotal, params?.page)
    )
    const { result } = renderHook(() => useAsyncInvocationLedger(0))
    await act(async () => result.current.setStatus('dead_letter'))
    await act(async () => result.current.setPage(2))
    expect(result.current.invocations.data).toEqual([invocation(11)])

    currentTotal = 10
    act(() =>
      result.current.replaceInvocation({ ...invocation(11), status: 'queued', redriveCount: 1 })
    )
    expect(result.current.invocations).toEqual({ data: [], total: 10 })
    await act(async () => {
      await result.current.loadInvocations(true)
    })

    expect(result.current.page).toBe(1)
    expect(result.current.invocations.data).toEqual(invocationPage(10).data)
    expect(listAsyncInvocations).toHaveBeenLastCalledWith({
      page: 1,
      pageSize: 10,
      status: 'dead_letter',
      processCode: undefined,
    })
  })

  it('does not move the new filter page when an obsolete empty page arrives', async () => {
    let finishPrevious!: (value: AsyncInvocationListResponse) => void
    vi.mocked(listAsyncInvocations).mockImplementation(async (params) =>
      invocationPage(21, params?.page, params?.processCode)
    )
    const { result } = renderHook(() => useAsyncInvocationLedger(0))
    await act(async () => result.current.applyProcessFilter('order.fulfill'))
    await act(async () => result.current.setPage(3))
    vi.mocked(listAsyncInvocations).mockReturnValueOnce(
      new Promise((resolve) => {
        finishPrevious = resolve
      })
    )
    act(() => void result.current.loadInvocations(true))

    await act(async () => result.current.applyProcessFilter('refund.issue'))
    await act(async () => result.current.setPage(2))
    await act(async () => finishPrevious({ ...emptyPage, page: 3 }))

    expect(result.current.page).toBe(2)
    expect(result.current.invocations.data).toEqual(invocationPage(21, 2, 'refund.issue').data)
    expect(result.current.stale).toBe(false)
    expect(listAsyncInvocations).toHaveBeenLastCalledWith(
      expect.objectContaining({ page: 2, processCode: 'refund.issue' })
    )
  })

  it('releases loading when the latest query settles before an obsolete request', async () => {
    let finishOlder!: (value: AsyncInvocationListResponse) => void
    let finishLatest!: (value: AsyncInvocationListResponse) => void
    vi.mocked(listAsyncInvocations)
      .mockReturnValueOnce(
        new Promise((resolve) => {
          finishOlder = resolve
        })
      )
      .mockReturnValueOnce(
        new Promise((resolve) => {
          finishLatest = resolve
        })
      )
    const { result } = renderHook(() => useAsyncInvocationLedger(0))

    act(() => result.current.applyProcessFilter('order.fulfill'))
    expect(listAsyncInvocations).toHaveBeenLastCalledWith({
      page: 1,
      pageSize: 10,
      status: undefined,
      processCode: 'order.fulfill',
    })
    await act(async () => finishLatest({ ...emptyPage, total: 2 }))

    expect(result.current.invocations.total).toBe(2)
    expect(result.current.loading).toBe(false)

    await act(async () => finishOlder({ ...emptyPage, total: 1 }))
    expect(result.current.invocations.total).toBe(2)
    expect(result.current.loading).toBe(false)
  })

  it('keeps loading while the latest query is pending after an obsolete request settles', async () => {
    let finishOlder!: (value: AsyncInvocationListResponse) => void
    let finishLatest!: (value: AsyncInvocationListResponse) => void
    vi.mocked(listAsyncInvocations)
      .mockReturnValueOnce(
        new Promise((resolve) => {
          finishOlder = resolve
        })
      )
      .mockReturnValueOnce(
        new Promise((resolve) => {
          finishLatest = resolve
        })
      )
    const { result } = renderHook(() => useAsyncInvocationLedger(0))

    act(() => result.current.setStatus('dead_letter'))
    await act(async () => finishOlder({ ...emptyPage, total: 1 }))

    expect(result.current.invocations.total).toBe(0)
    expect(result.current.loading).toBe(true)

    await act(async () => finishLatest({ ...emptyPage, total: 2 }))
    expect(result.current.invocations.total).toBe(2)
    expect(result.current.loading).toBe(false)
  })
})
