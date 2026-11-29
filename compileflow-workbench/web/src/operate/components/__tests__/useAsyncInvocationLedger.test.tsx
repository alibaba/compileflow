import { act, renderHook } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { listAsyncInvocations } from '@/shared/api/processes'
import { TIMEOUTS } from '@/shared/constants'
import type { AsyncInvocationListResponse } from '@/shared/contracts'

import { useAsyncInvocationLedger } from '../useAsyncInvocationLedger'

vi.mock('@/shared/api/processes', () => ({ listAsyncInvocations: vi.fn() }))

const emptyPage: AsyncInvocationListResponse = {
  data: [],
  total: 0,
  page: 1,
  pageSize: 10,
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
