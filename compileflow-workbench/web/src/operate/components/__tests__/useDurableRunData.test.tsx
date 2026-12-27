import { act, renderHook, waitFor } from '@testing-library/react'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import * as api from '@/shared/api/durable'

import { useDurableRunData } from '../useDurableRunData'

vi.mock('@/shared/api/durable', () => ({
  getDurableRun: vi.fn(),
  getDurableDefinition: vi.fn(),
  listDurableTimelineEvents: vi.fn(),
  listDurableActiveWork: vi.fn(),
  getDurableResult: vi.fn(),
}))

const id = '5296dccf-5a13-4aef-929c-271f5dce4872'
const run: api.DurableRun = {
  runId: id,
  namespace: 'default',
  processCode: 'order',
  status: 'WAITING',
  control: { state: 'ACTIVE', revision: '2' },
  activeWork: {
    waits: 1,
    timers: 0,
    effects: 0,
    runningEffects: 0,
    unknownEffects: 0,
    reviewRequiredEffects: 0,
  },
  availableAt: '2026-10-14T00:00:00Z',
  createdAt: '2026-10-14T00:00:00Z',
  updatedAt: '2026-10-14T00:00:00Z',
}

function timelinePage(sequence: number, nextCursor: string | null): api.DurableTimeline {
  return {
    runId: id,
    items: [
      { sequence: String(sequence), eventCode: `event-${sequence}`, recordedAt: run.createdAt },
    ],
    snapshotSequence: '3',
    nextCursor,
  }
}

function workPage(
  sequence: number,
  nextCursor: string | null
): Awaited<ReturnType<typeof api.listDurableActiveWork>> {
  return {
    items: [
      {
        kind: 'WAIT',
        waitOccurrence: {
          elementId: `wait-${sequence}`,
          occurrenceSequence: String(sequence),
          frontierId: 'root',
          createdAt: run.createdAt,
        },
      },
    ],
    nextCursor,
  }
}

describe('Durable Run reads', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.mocked(api.getDurableRun).mockResolvedValue(run)
    vi.mocked(api.getDurableDefinition).mockRejectedValue(new Error('Source access denied'))
    vi.mocked(api.listDurableTimelineEvents).mockResolvedValue({
      runId: id,
      items: [],
      snapshotSequence: '1',
      nextCursor: null,
    })
    vi.mocked(api.listDurableActiveWork).mockResolvedValue({ items: [], nextCursor: null })
  })

  it('publishes confirmed Run and Active Work without waiting for a slow timeline or definition', async () => {
    let finishTimeline!: (value: api.DurableTimeline) => void
    let rejectDefinition!: (error: Error) => void
    vi.mocked(api.listDurableTimelineEvents).mockImplementationOnce(
      () =>
        new Promise((resolve) => {
          finishTimeline = resolve
        })
    )
    vi.mocked(api.getDurableDefinition).mockImplementationOnce(
      () =>
        new Promise((_, reject) => {
          rejectDefinition = reject
        })
    )
    vi.mocked(api.listDurableActiveWork).mockResolvedValueOnce(workPage(1, null))
    const { result } = renderHook(() => useDurableRunData(id))

    await waitFor(() => expect(result.current.work).toEqual(workPage(1, null)))
    expect(result.current.run).toEqual(run)
    expect(result.current.loading).toBe(true)
    expect(result.current.pageLoading).toEqual({ timeline: true, work: false })
    expect(result.current.timeline).toBeNull()

    // Late independent read errors cannot erase an operator's feedback.
    act(() => result.current.setError('Command rejected'))
    await act(async () => {
      rejectDefinition(new Error('Source unavailable'))
      finishTimeline(timelinePage(1, null))
    })
    await waitFor(() => expect(result.current.loading).toBe(false))
    expect(result.current.timeline).toEqual(timelinePage(1, null))
    expect(result.current.error).toContain('Source unavailable')
    expect(result.current.error).toContain('Command rejected')
    expect(result.current.pageLoading).toEqual({ timeline: false, work: false })
  })

  it('keeps authorized status available when source access fails, and clears stale control after refresh failure', async () => {
    const { result } = renderHook(() => useDurableRunData(id))
    await waitFor(() => expect(result.current.run).toEqual(run))
    expect(result.current.definition).toBeNull()
    expect(result.current.error).toContain('Source access denied')
    expect(api.getDurableResult).not.toHaveBeenCalled()
    vi.mocked(api.getDurableRun).mockRejectedValueOnce(new Error('Run unavailable'))
    await act(() => result.current.load())
    expect(result.current.run).toBeNull()
  })

  it.each([true, false])(
    'clears a recovered result error without hiding independent source errors (source readable=%s)',
    async (sourceReadable) => {
      if (sourceReadable) {
        vi.mocked(api.getDurableDefinition).mockResolvedValue({
          runId: id,
          namespace: 'default',
          processCode: 'order',
          version: 'v1',
          modelType: 'TBBPM',
          definitionDigest: 'definition-digest',
          xml: '<bpm code="order"/>',
        })
      }
      const document: api.DurableResultDocument = { outcome: 'SUCCEEDED', json: '{"done":true}' }
      vi.mocked(api.getDurableResult)
        .mockRejectedValueOnce(new Error('Result unavailable'))
        .mockResolvedValueOnce(document)
      const { result } = renderHook(() => useDurableRunData(id))
      await waitFor(() => expect(result.current.loading).toBe(false))

      await act(() => result.current.readResult())
      expect(result.current.error).toContain('Result unavailable')
      if (!sourceReadable) expect(result.current.error).toContain('Source access denied')

      await act(() => result.current.readResult())
      expect(result.current.result).toEqual(document)
      expect(result.current.error).toBe(sourceReadable ? null : 'Source access denied')
    }
  )

  it('invalidates an incomplete result when refreshing a completed Run without reading it again', async () => {
    vi.mocked(api.getDurableResult).mockResolvedValue({ outcome: 'NOT_COMPLETED', json: '{}' })
    const { result } = renderHook(() => useDurableRunData(id))
    await waitFor(() => expect(result.current.loading).toBe(false))
    await act(() => result.current.readResult())
    expect(result.current.result?.outcome).toBe('NOT_COMPLETED')

    vi.mocked(api.getDurableRun).mockResolvedValueOnce({ ...run, status: 'SUCCEEDED' })
    await act(() => result.current.load())
    expect(result.current.run?.status).toBe('SUCCEEDED')
    expect(result.current.result).toBeNull()
    expect(api.getDurableResult).toHaveBeenCalledOnce()
  })

  it('does not let an older result request overwrite a newer terminal result', async () => {
    let completeOld!: (value: api.DurableResultDocument) => void
    vi.mocked(api.getDurableResult)
      .mockReturnValueOnce(
        new Promise((resolve) => {
          completeOld = resolve
        })
      )
      .mockResolvedValueOnce({ outcome: 'SUCCEEDED', json: '{"done":true}' })
    const { result } = renderHook(() => useDurableRunData(id))
    await waitFor(() => expect(result.current.loading).toBe(false))
    let pending!: Promise<void>
    await act(async () => {
      pending = result.current.readResult()
      await result.current.readResult()
    })
    await act(async () => {
      completeOld({ outcome: 'NOT_COMPLETED', json: '{}' })
      await pending
    })
    expect(result.current.result?.outcome).toBe('SUCCEEDED')
  })

  it('tracks a pending active-work page without blocking the independent timeline', async () => {
    let complete!: (value: Awaited<ReturnType<typeof api.listDurableActiveWork>>) => void
    vi.mocked(api.listDurableActiveWork)
      .mockResolvedValueOnce(workPage(1, 'page-2'))
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            complete = resolve
          })
      )
    const { result } = renderHook(() => useDurableRunData(id))
    await waitFor(() => expect(result.current.loading).toBe(false))
    let pending!: Promise<void>
    act(() => {
      pending = result.current.more('work')
    })
    expect(result.current.pageLoading).toEqual({ work: true, timeline: false })
    expect(result.current.work).toEqual(workPage(1, 'page-2'))
    await act(async () => {
      complete(workPage(2, null))
      await pending
    })
    expect(result.current.pageLoading).toEqual({ work: false, timeline: false })
    expect(result.current.work).toEqual(workPage(2, null))
  })

  it.each(['timeline', 'work'] as const)(
    'does not let a delayed duplicate %s page move the reader backwards',
    async (kind) => {
      let completeOld!: () => void
      const old = new Promise<void>((resolve) => {
        completeOld = resolve
      })
      if (kind === 'timeline') {
        vi.mocked(api.listDurableTimelineEvents)
          .mockResolvedValueOnce(timelinePage(1, 'page-2'))
          .mockImplementationOnce(() => old.then(() => timelinePage(2, 'page-3')))
          .mockResolvedValueOnce(timelinePage(2, 'page-3'))
          .mockResolvedValueOnce(timelinePage(3, null))
      } else {
        vi.mocked(api.listDurableActiveWork)
          .mockResolvedValueOnce(workPage(1, 'page-2'))
          .mockImplementationOnce(() => old.then(() => workPage(2, 'page-3')))
          .mockResolvedValueOnce(workPage(2, 'page-3'))
          .mockResolvedValueOnce(workPage(3, null))
      }
      const { result } = renderHook(() => useDurableRunData(id))
      await waitFor(() => expect(result.current.run).toEqual(run))
      let pending!: Promise<void>
      await act(async () => {
        pending = result.current.more(kind)
        await result.current.more(kind)
      })
      await act(() => result.current.more(kind))
      await act(async () => {
        completeOld()
        await pending
      })
      if (kind === 'timeline') {
        expect(result.current.timeline).toEqual(timelinePage(3, null))
      } else {
        expect(result.current.work).toEqual(workPage(3, null))
      }
    }
  )

  it('does not request a stale cursor while a refresh is pending, including in the same tick', async () => {
    vi.mocked(api.listDurableTimelineEvents).mockResolvedValue({
      runId: id,
      items: [],
      snapshotSequence: '1',
      nextCursor: 'old-timeline-cursor',
    })
    vi.mocked(api.listDurableActiveWork).mockResolvedValue({
      items: [],
      nextCursor: 'old-work-cursor',
    })
    const { result } = renderHook(() => useDurableRunData(id))
    await waitFor(() => expect(result.current.run).toEqual(run))
    let completeRefresh!: (value: api.DurableRun) => void
    vi.mocked(api.getDurableRun).mockReturnValueOnce(
      new Promise((resolve) => {
        completeRefresh = resolve
      })
    )
    vi.mocked(api.listDurableTimelineEvents).mockResolvedValue({
      runId: id,
      items: [],
      snapshotSequence: '2',
      nextCursor: null,
    })
    vi.mocked(api.listDurableActiveWork).mockResolvedValue({ items: [], nextCursor: null })

    let refresh!: Promise<void>
    await act(async () => {
      refresh = result.current.load()
      await Promise.all([result.current.more('timeline'), result.current.more('work')])
    })
    expect(api.listDurableTimelineEvents).toHaveBeenCalledTimes(2)
    expect(api.listDurableActiveWork).toHaveBeenCalledTimes(2)
    await act(async () => {
      completeRefresh(run)
      await refresh
    })
    expect(result.current.timeline).toMatchObject({ snapshotSequence: '2', nextCursor: null })
    expect(result.current.work?.nextCursor).toBeNull()
  })

  it.each(['timeline', 'work'] as const)(
    'distinguishes an unavailable %s page from a successful empty page and clears its error on refresh',
    async (kind) => {
      const failure = `${kind} unavailable`
      const read = kind === 'timeline' ? api.listDurableTimelineEvents : api.listDurableActiveWork
      vi.mocked(read).mockRejectedValueOnce(new Error(failure))
      const { result } = renderHook(() => useDurableRunData(id))
      await waitFor(() => expect(result.current.loading).toBe(false))

      expect(result.current[kind]).toBeNull()
      expect(result.current.pageErrors[kind]).toBe(failure)
      expect(result.current.error).toBe('Source access denied')
      expect(result.current.run).toEqual(run)

      await act(() => result.current.load())
      expect(result.current[kind]?.items).toEqual([])
      expect(result.current.pageErrors[kind]).toBeNull()

      vi.mocked(read).mockRejectedValueOnce(new Error(failure))
      await act(() => result.current.load())
      expect(result.current[kind]).toBeNull()
      expect(result.current.pageErrors[kind]).toBe(failure)
    }
  )

  it.each(['timeline', 'work'] as const)(
    'keeps the last successful %s page on pagination failure and retries the same cursor',
    async (kind) => {
      const read = kind === 'timeline' ? api.listDurableTimelineEvents : api.listDurableActiveWork
      const first = kind === 'timeline' ? timelinePage(1, 'page-2') : workPage(1, 'page-2')
      const second = kind === 'timeline' ? timelinePage(2, null) : workPage(2, null)
      if (kind === 'timeline') {
        vi.mocked(api.listDurableTimelineEvents)
          .mockResolvedValueOnce(timelinePage(1, 'page-2'))
          .mockRejectedValueOnce(new Error('Page unavailable'))
          .mockResolvedValueOnce(timelinePage(2, null))
      } else {
        vi.mocked(api.listDurableActiveWork)
          .mockResolvedValueOnce(workPage(1, 'page-2'))
          .mockRejectedValueOnce(new Error('Page unavailable'))
          .mockResolvedValueOnce(workPage(2, null))
      }
      const { result } = renderHook(() => useDurableRunData(id))
      await waitFor(() => expect(result.current.loading).toBe(false))

      await act(() => result.current.more(kind))
      expect(result.current[kind]).toEqual(first)
      expect(result.current.pageErrors[kind]).toBe('Page unavailable')
      expect(result.current.error).toBe('Source access denied')

      await act(() => result.current.more(kind))
      expect(read).toHaveBeenLastCalledWith(id, 'page-2')
      expect(result.current[kind]).toEqual(second)
      expect(result.current.pageErrors[kind]).toBeNull()
    }
  )

  it.each(['timeline', 'work'] as const)(
    'ignores an older %s page failure after a successful refresh',
    async (kind) => {
      let rejectOld!: (reason: Error) => void
      const old = new Promise<never>((_, reject) => {
        rejectOld = reject
      })
      const fresh = kind === 'timeline' ? timelinePage(3, null) : workPage(3, null)
      if (kind === 'timeline') {
        vi.mocked(api.listDurableTimelineEvents)
          .mockResolvedValueOnce(timelinePage(1, 'old-cursor'))
          .mockReturnValueOnce(old)
          .mockResolvedValueOnce(timelinePage(3, null))
      } else {
        vi.mocked(api.listDurableActiveWork)
          .mockResolvedValueOnce(workPage(1, 'old-cursor'))
          .mockReturnValueOnce(old)
          .mockResolvedValueOnce(workPage(3, null))
      }
      const { result } = renderHook(() => useDurableRunData(id))
      await waitFor(() => expect(result.current.loading).toBe(false))
      let pending!: Promise<void>
      await act(async () => {
        pending = result.current.more(kind)
        await result.current.load()
      })
      await act(async () => {
        rejectOld(new Error('Old page failed'))
        await pending
      })

      expect(result.current[kind]).toEqual(fresh)
      expect(result.current.pageErrors[kind]).toBeNull()
      expect(result.current.error).toBe('Source access denied')
    }
  )

  it('does not attach an old Run page failure to the newly selected Run', async () => {
    let rejectOld!: (reason: Error) => void
    vi.mocked(api.listDurableActiveWork)
      .mockResolvedValueOnce(workPage(1, 'old-cursor'))
      .mockReturnValueOnce(
        new Promise((_, reject) => {
          rejectOld = reject
        })
      )
    const { result, rerender } = renderHook(({ runId }) => useDurableRunData(runId), {
      initialProps: { runId: id },
    })
    await waitFor(() => expect(result.current.loading).toBe(false))
    let pending!: Promise<void>
    await act(async () => {
      pending = result.current.more('work')
    })

    const nextId = '68c031cc-247a-4139-a987-e9d4210757f1'
    vi.mocked(api.getDurableRun).mockResolvedValue({
      ...run,
      runId: nextId,
      processCode: 'new-run',
    })
    vi.mocked(api.listDurableTimelineEvents).mockResolvedValue({
      runId: nextId,
      items: [],
      snapshotSequence: '1',
      nextCursor: null,
    })
    rerender({ runId: nextId })
    await waitFor(() => expect(result.current.run?.runId).toBe(nextId))
    await act(async () => {
      rejectOld(new Error('Old Run is unavailable'))
      await pending
    })

    expect(result.current.work).toEqual({ items: [], nextCursor: null })
    expect(result.current.pageErrors).toEqual({ timeline: null, work: null })
    expect(result.current.error).toBe('Source access denied')
  })
})
