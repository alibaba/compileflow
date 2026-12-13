import { act, renderHook } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { getAsyncInvocation, listAsyncInvocationAttempts } from '@/shared/api/processes'
import type { AsyncInvocationResponse } from '@/shared/contracts'

import { useAsyncInvocationDetail } from '../useAsyncInvocationDetail'

vi.mock('@/shared/api/processes', () => ({
  getAsyncInvocation: vi.fn(),
  listAsyncInvocationAttempts: vi.fn(),
}))

const first: AsyncInvocationResponse = {
  invocationId: 'first',
  processCode: 'order',
  status: 'dead_letter',
  currentAttemptCount: 1,
  totalAttemptCount: 1,
  redriveCount: 0,
  maxAttempts: 1,
  retryDelayMs: 1000,
  createdAt: '2026-09-07T00:00:00Z',
  updatedAt: '2026-09-07T00:00:00Z',
}
const second = { ...first, invocationId: 'second' }

function attemptPage(start: number, invocationId = first.invocationId) {
  const data = Array.from({ length: 20 }, (_, index) => ({
    attemptId: `${invocationId}-${start + index}`,
    invocationId,
    sequence: String(start + index),
    attemptNumber: start + index,
    redriveCount: 0,
    outcome: 'failed' as const,
    disposition: 'retry_scheduled' as const,
    startedAt: first.createdAt,
    workerId: 'worker-1',
  }))
  return { data, hasMore: true, nextAfterSequence: data[data.length - 1].sequence }
}

describe('async invocation detail ownership', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    vi.mocked(getAsyncInvocation).mockImplementation(async (id) =>
      id === first.invocationId ? first : second
    )
    vi.mocked(listAsyncInvocationAttempts).mockResolvedValue({ data: [], hasMore: false })
  })

  it('retries a failed deep link by ID even before a summary has loaded', async () => {
    vi.mocked(getAsyncInvocation).mockRejectedValueOnce(new Error('Unavailable'))
    const { result } = renderHook(useAsyncInvocationDetail)
    await act(async () => result.current.inspectInvocation(first.invocationId))
    expect(result.current.selected).toBeNull()
    expect(result.current.detailError).not.toBeNull()

    await act(async () => {
      result.current.retryDetail()
      result.current.retryDetail()
    })
    expect(getAsyncInvocation).toHaveBeenCalledTimes(2)
    expect(getAsyncInvocation).toHaveBeenLastCalledWith(first.invocationId)
    expect(result.current.detailError).toBeNull()
    expect(result.current.selected).toEqual(first)
    act(() => result.current.closeDetail())
    act(() => result.current.retryDetail())
    expect(getAsyncInvocation).toHaveBeenCalledTimes(2)
  })

  it('ignores a detail response arriving after a newer selection', async () => {
    let finish!: (value: AsyncInvocationResponse) => void
    vi.mocked(getAsyncInvocation).mockReturnValueOnce(
      new Promise((resolve) => {
        finish = resolve
      })
    )
    const { result } = renderHook(useAsyncInvocationDetail)
    act(() => result.current.inspectInvocation(first))
    await act(async () => result.current.inspectInvocation(second))
    await act(async () => finish(first))
    expect(result.current.selected).toEqual(second)
    expect(result.current.detailLoading).toBe(false)
  })

  it('ignores an attempt page arriving after the drawer closes', async () => {
    vi.mocked(listAsyncInvocationAttempts).mockResolvedValueOnce({
      data: [],
      hasMore: true,
      nextAfterSequence: '9007199254740993',
    })
    const { result } = renderHook(useAsyncInvocationDetail)
    await act(async () => result.current.inspectInvocation(first))
    let finish!: (value: { data: []; hasMore: boolean }) => void
    vi.mocked(listAsyncInvocationAttempts).mockReturnValueOnce(
      new Promise((resolve) => {
        finish = resolve
      })
    )
    let loading!: Promise<void>
    act(() => {
      loading = result.current.loadMoreAttempts()
    })
    expect(listAsyncInvocationAttempts).toHaveBeenLastCalledWith(first.invocationId, {
      afterSequence: '9007199254740993',
      limit: 20,
    })
    act(() => result.current.closeDetail())
    await act(async () => {
      finish({ data: [], hasMore: false })
      await loading
    })
    expect(result.current.attemptPage.hasMore).toBe(true)
    expect(result.current.loadingMore).toBe(false)
    expect(result.current.detailOpen).toBe(false)
  })

  it('ignores mutation callbacks for a record that is no longer selected', async () => {
    const { result } = renderHook(useAsyncInvocationDetail)
    await act(async () => result.current.inspectInvocation(first))
    const pendingOperationDetail = result.current
    await act(async () => result.current.inspectInvocation(second))

    await act(async () => {
      pendingOperationDetail.replaceSelected({ ...first, status: 'queued' })
      await pendingOperationDetail.loadDetail(first.invocationId)
    })

    expect(result.current.selected).toEqual(second)
    expect(getAsyncInvocation).toHaveBeenCalledTimes(2)
  })

  it.each(['success', 'failure'] as const)(
    'blocks the previous attempt cursor during refresh and resumes after %s',
    async (outcome) => {
      const pageOne = attemptPage(1)
      const pageTwo = attemptPage(21)
      const pageThree = attemptPage(41)
      vi.mocked(listAsyncInvocationAttempts)
        .mockResolvedValueOnce(pageOne)
        .mockResolvedValueOnce(pageTwo)
      const { result } = renderHook(useAsyncInvocationDetail)
      await act(async () => result.current.inspectInvocation(first))
      await act(() => result.current.loadMoreAttempts())
      expect(result.current.attemptPage.data).toHaveLength(40)

      let finish!: (value: typeof pageOne) => void
      let fail!: (error: Error) => void
      vi.mocked(listAsyncInvocationAttempts)
        .mockReturnValueOnce(
          new Promise((resolve, reject) => {
            finish = resolve
            fail = reject
          })
        )
        .mockResolvedValueOnce(outcome === 'success' ? pageTwo : pageThree)
      let refresh!: Promise<boolean>
      await act(async () => {
        refresh = result.current.loadDetail(first.invocationId)
        await result.current.loadMoreAttempts()
      })
      const callsWhileRefreshing = vi.mocked(listAsyncInvocationAttempts).mock.calls.length
      await act(async () => {
        if (outcome === 'success') finish(pageOne)
        else fail(new Error('Refresh unavailable'))
        await refresh
      })

      expect(callsWhileRefreshing).toBe(3)
      expect(result.current.detailLoading).toBe(false)
      expect(result.current.detailError === null).toBe(outcome === 'success')
      await act(() => result.current.loadMoreAttempts())
      expect(listAsyncInvocationAttempts).toHaveBeenLastCalledWith(first.invocationId, {
        afterSequence: outcome === 'success' ? '20' : '40',
        limit: 20,
      })
      const expectedCount = outcome === 'success' ? 40 : 60
      expect(result.current.attemptPage.data.map((attempt) => attempt.sequence)).toEqual(
        Array.from({ length: expectedCount }, (_, index) => String(index + 1))
      )
    }
  )

  it('discards a continuation that arrives after selecting another invocation', async () => {
    vi.mocked(listAsyncInvocationAttempts).mockResolvedValueOnce(attemptPage(1))
    const { result } = renderHook(useAsyncInvocationDetail)
    await act(async () => result.current.inspectInvocation(first))
    let finish!: (value: ReturnType<typeof attemptPage>) => void
    const secondPage = attemptPage(1, second.invocationId)
    vi.mocked(listAsyncInvocationAttempts)
      .mockReturnValueOnce(
        new Promise((resolve) => {
          finish = resolve
        })
      )
      .mockResolvedValueOnce(secondPage)
    let continuation!: Promise<void>
    act(() => {
      continuation = result.current.loadMoreAttempts()
    })
    await act(async () => result.current.inspectInvocation(second))
    await act(async () => {
      finish(attemptPage(21))
      await continuation
    })
    expect(result.current.selected).toEqual(second)
    expect(result.current.attemptPage).toEqual(secondPage)
    expect(result.current.loadingMore).toBe(false)
  })

  it('does not restart detail requests after the drawer is closed', async () => {
    const { result } = renderHook(useAsyncInvocationDetail)
    await act(async () => result.current.inspectInvocation(first))
    const pendingOperationDetail = result.current
    act(() => result.current.closeDetail())

    await act(async () => {
      pendingOperationDetail.replaceSelected({ ...first, status: 'queued' })
      await pendingOperationDetail.loadDetail(first.invocationId)
    })

    expect(result.current.detailOpen).toBe(false)
    expect(getAsyncInvocation).toHaveBeenCalledOnce()
  })
})
