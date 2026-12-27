import { act, renderHook, waitFor } from '@testing-library/react'
import type { MessageInstance } from 'antd/es/message/interface'
import type { PropsWithChildren } from 'react'
import { MemoryRouter, useLocation, useNavigate } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { exportLogs, getLogById, listLogs, purgeLogs } from '@/operate/api/logs'
import { mockLogs } from '@/operate/api/mockLogData'
import { useLogsPageState } from '@/operate/pages/Logs'
import { useProcessManagementData } from '@/operate/pages/ProcessManagement'
import { listMockProcesses } from '@/shared/api/mockProcessData'
import {
  createProcess,
  deleteProcess,
  duplicateProcess,
  listProcesses,
  importProcessXml,
  publishProcess,
} from '@/shared/api/processes'
import type { ExecutionLog, LogListResponse, ProcessListResponse } from '@/shared/contracts'
import i18n from '@/shared/i18n'

vi.mock('@/shared/config/buildConfig', async (original) => ({
  ...(await original<typeof import('@/shared/config/buildConfig')>()),
  isOperateMockMode: () => false,
}))

vi.mock('@/operate/api/logs', () => ({
  exportLogs: vi.fn(),
  getLogById: vi.fn(),
  listLogs: vi.fn(),
  purgeLogs: vi.fn(),
}))

vi.mock('@/shared/api/processes', () => ({
  createProcess: vi.fn(),
  deleteProcess: vi.fn(),
  duplicateProcess: vi.fn(),
  listProcesses: vi.fn(),
  importProcessXml: vi.fn(),
  publishProcess: vi.fn(),
}))

const message = {
  error: vi.fn(),
  success: vi.fn(),
  warning: vi.fn(),
} as unknown as MessageInstance

vi.mock('antd', async (importOriginal) => {
  const actual = await importOriginal<typeof import('antd')>()
  return {
    ...actual,
    App: {
      ...actual.App,
      useApp: () => ({ message }),
    },
  }
})

function deferred<T>() {
  let resolve!: (value: T) => void
  const promise = new Promise<T>((resolvePromise) => {
    resolve = resolvePromise
  })
  return { promise, resolve }
}

function routerWrapper({ children }: PropsWithChildren) {
  return <MemoryRouter>{children}</MemoryRouter>
}

const translate = i18n.t.bind(i18n)

describe('latest request ordering', () => {
  beforeEach(() => {
    vi.clearAllMocks()
  })

  it.each(['BPMN', 'TBBPM'] as const)(
    'creates %s XML with the requested process identity',
    async (type) => {
      vi.mocked(listProcesses).mockResolvedValue(listMockProcesses())
      const { result } = renderHook(() => useProcessManagementData(translate, vi.fn()), {
        wrapper: routerWrapper,
      })
      await act(async () => result.current.handleCreateProcess(type))
      const calls = vi.mocked(createProcess).mock.calls
      const request = calls[calls.length - 1][0]
      const xml = new DOMParser().parseFromString(request.xml!, 'application/xml')
      const process =
        type === 'BPMN'
          ? xml.getElementsByTagNameNS('http://www.omg.org/spec/BPMN/20100524/MODEL', 'process')[0]
          : xml.documentElement
      expect(process.getAttribute(type === 'BPMN' ? 'id' : 'code')).toBe(request.code)
      expect(process.getAttribute('name')).toBe(request.name)
    }
  )

  it('does not issue a delete from a retained confirmation after leaving the page', async () => {
    const source = listMockProcesses().data[0]
    vi.mocked(listProcesses).mockResolvedValue(listMockProcesses())
    vi.mocked(deleteProcess).mockResolvedValueOnce(undefined)
    const { result, unmount } = renderHook(() => useProcessManagementData(translate, vi.fn()), {
      wrapper: routerWrapper,
    })
    await waitFor(() => expect(result.current.loading).toBe(false))
    const confirmDelete = result.current.handleDelete

    unmount()
    await act(() => confirmDelete(source.code, source.revision))

    expect(deleteProcess).not.toHaveBeenCalled()
    expect(message.success).not.toHaveBeenCalled()
    expect(message.error).not.toHaveBeenCalled()
  })

  it('does not navigate back into a late creation after unmount', async () => {
    vi.mocked(listProcesses).mockResolvedValue(listMockProcesses())
    const creation = deferred<Awaited<ReturnType<typeof createProcess>>>()
    vi.mocked(createProcess).mockReturnValueOnce(creation.promise)
    const navigate = vi.fn()
    const { result, unmount } = renderHook(() => useProcessManagementData(translate, navigate), {
      wrapper: routerWrapper,
    })
    let creating!: Promise<void>
    act(() => {
      creating = result.current.handleCreateProcess('TBBPM')
    })
    unmount()
    await act(async () => {
      creation.resolve({ ...listMockProcesses().data[0], xml: '<bpm/>' })
      await creating
    })
    expect(navigate).not.toHaveBeenCalled()
    expect(message.error).not.toHaveBeenCalled()
  })

  it.each(['en', 'zh'])(
    'distinguishes committed projection failures in %s and retries the same version',
    async (language) => {
      const t = i18n.getFixedT(language)
      const source = listMockProcesses().data[0]
      vi.mocked(listProcesses).mockResolvedValue(listMockProcesses())
      const publish = vi.mocked(publishProcess)
      const failure = (commitOutcome: string) => ({
        isAxiosError: true,
        response: { status: 503, data: { code: 'ARTIFACT_PROJECTION_FAILED', commitOutcome } },
      })
      publish.mockRejectedValueOnce(failure('COMMITTED')).mockRejectedValueOnce(failure('UNKNOWN'))
      const { result } = renderHook(() => useProcessManagementData(t, vi.fn()), {
        wrapper: routerWrapper,
      })
      await waitFor(() => expect(result.current.loading).toBe(false))
      await act(async () => result.current.handlePublish(source.code, source.revision))
      expect(message.warning).toHaveBeenCalledWith(t('process.projectionPending'))
      expect(result.current.publicationFailure).toEqual({
        processCode: source.code,
        projectionPending: true,
        messages: [t('process.projectionRetry')],
        pending: { title: 'process.projectionPending', discard: expect.any(Function) },
      })
      await act(async () => result.current.handlePublish(source.code, source.revision))
      expect(result.current.publicationFailure?.projectionPending).toBeUndefined()
      expect(publish.mock.calls[1]).toEqual(publish.mock.calls[0])
      act(() => result.current.publicationFailure?.pending?.discard())
      expect(result.current.publicationFailure).toBeNull()
      const fresh = result.current.publicationIntent(source.code, source.revision)
      expect(fresh.idempotencyKey).not.toBe(publish.mock.calls[0][2])
      publish.mockReset()
    }
  )

  it.each(['en', 'zh'])(
    'explains safe preflight failures in %s and reuses the snapshot publication intent',
    async (language) => {
      const translateFailure = i18n.getFixedT(language)
      const source = listMockProcesses().data[0]
      vi.mocked(listProcesses).mockResolvedValue(listMockProcesses())
      const diagnostic = 'Process RUNTIME_CHECK stage failed.'
      vi.mocked(publishProcess).mockRejectedValue({
        isAxiosError: true,
        response: {
          status: 422,
          data: {
            code: 'PROCESS_PREFLIGHT_FAILED',
            preflight: {
              items: [
                { status: 'PASS', message: 'Process LINT stage passed.' },
                { status: 'FAIL', message: diagnostic },
              ],
            },
          },
        },
      })
      const { result } = renderHook(() => useProcessManagementData(translateFailure, vi.fn()), {
        wrapper: routerWrapper,
      })
      await waitFor(() => expect(result.current.loading).toBe(false))
      await act(async () => result.current.handlePublish(source.code, source.revision))
      const nextSteps = translateFailure('process.preflightNextSteps')
      expect(nextSteps).not.toBe('process.preflightNextSteps')
      expect(result.current.publicationFailure).toEqual({
        processCode: source.code,
        messages: [diagnostic, nextSteps],
      })
      const first = vi.mocked(publishProcess).mock.calls[0]
      await act(async () => result.current.handlePublish(source.code, source.revision))
      expect(vi.mocked(publishProcess).mock.calls[1]).toEqual(first)
      vi.mocked(publishProcess).mockReset()
    }
  )

  it.each(['en', 'zh'])(
    'shows safe structured preflight locations in %s without exposing raw error fields',
    async (language) => {
      const translateFailure = i18n.getFixedT(language)
      const source = listMockProcesses().data[0]
      vi.mocked(listProcesses).mockResolvedValue(listMockProcesses())
      vi.mocked(publishProcess).mockRejectedValue({
        isAxiosError: true,
        response: {
          status: 422,
          data: {
            code: 'PROCESS_PREFLIGHT_FAILED',
            preflight: {
              items: [
                {
                  status: 'FAIL',
                  message: 'Process RUNTIME_CHECK stage failed.',
                  diagnostic: {
                    problemCode: 'CF_BEAN_NOT_FOUND',
                    safeMessage: 'The configured bean is unavailable.',
                    nodeId: 'charge',
                    fieldPath: 'action.bean',
                    rawMessage: 'private-source-literal',
                    cause: { message: 'private-source-literal' },
                  },
                },
              ],
            },
          },
        },
      })
      const { result } = renderHook(() => useProcessManagementData(translateFailure, vi.fn()), {
        wrapper: routerWrapper,
      })
      await waitFor(() => expect(result.current.loading).toBe(false))
      await act(async () => result.current.handlePublish(source.code, source.revision))

      const messages = result.current.publicationFailure?.messages ?? []
      expect(messages).toContain(
        '[CF_BEAN_NOT_FOUND] The configured bean is unavailable. · ' +
          translateFailure('process.preflightNode', { nodeId: 'charge' }) +
          ' · ' +
          translateFailure('process.preflightField', { fieldPath: 'action.bean' })
      )
      expect(messages.join(' ')).not.toContain('private-source-literal')
      expect(messages.join(' ')).not.toContain('process.preflightNode')
      expect(messages.join(' ')).not.toContain('process.preflightField')
      vi.mocked(publishProcess).mockReset()
    }
  )

  it('keeps the stage result when a diagnostic does not match the public shape', async () => {
    const source = listMockProcesses().data[0]
    vi.mocked(listProcesses).mockResolvedValue(listMockProcesses())
    vi.mocked(publishProcess).mockRejectedValue({
      isAxiosError: true,
      response: {
        status: 422,
        data: {
          code: 'PROCESS_PREFLIGHT_FAILED',
          preflight: {
            items: [
              {
                status: 'FAIL',
                message: 'Process COMPILE stage failed.',
                diagnostic: {
                  problemCode: 'CF_COMPILE_FAILED',
                  safeMessage: { message: 'private-source-literal' },
                  message: 'private-source-literal',
                },
              },
            ],
          },
        },
      },
    })
    const { result } = renderHook(() => useProcessManagementData(translate, vi.fn()), {
      wrapper: routerWrapper,
    })
    await waitFor(() => expect(result.current.loading).toBe(false))
    await act(async () => result.current.handlePublish(source.code, source.revision))
    expect(result.current.publicationFailure?.messages).toEqual([
      'Process COMPILE stage failed.',
      translate('process.preflightNextSteps'),
    ])
    vi.mocked(publishProcess).mockReset()
  })

  it('replays a lost publication across remounts and clears only acknowledged requests', async () => {
    const catalog = listMockProcesses()
    const { code, revision } = catalog.data[0]
    vi.mocked(listProcesses).mockResolvedValue(catalog)
    vi.mocked(publishProcess)
      .mockRejectedValueOnce(new Error('response lost'))
      .mockRejectedValueOnce({
        isAxiosError: true,
        response: {
          status: 503,
          data: {
            title: 'Projection error',
            detail: 'Unavailable',
            commitOutcome: 'COMMITTED',
          },
        },
      })
      .mockResolvedValue({
        processCode: code,
        version: 'v1',
        modelType: 'TBBPM',
        createdAt: '2026-09-07T00:00:00Z',
        publishedBy: 'tester',
      })
    const mountPage = () =>
      renderHook(() => useProcessManagementData(translate, vi.fn()), {
        wrapper: routerWrapper,
      })
    const initial = mountPage()
    await waitFor(() => expect(initial.result.current.loading).toBe(false))
    const preview = initial.result.current.publicationIntent(code, revision)
    await act(async () => initial.result.current.handlePublish(code, revision))
    expect(message.warning).toHaveBeenCalledWith(translate('process.publishUnknown'))
    initial.unmount()
    const reopened = mountPage()
    await waitFor(() => expect(reopened.result.current.loading).toBe(false))
    for (let i = 0; i < 128; i++) reopened.result.current.publicationIntent('other-' + i, revision)
    expect(reopened.result.current.publicationIntent(code, revision)).toEqual(preview)
    await act(async () => reopened.result.current.handlePublish(code, revision))
    expect(message.warning).toHaveBeenCalledWith(translate('process.publishCommitted'))
    expect(message.error).not.toHaveBeenCalled()
    await act(async () => reopened.result.current.handlePublish(code, revision))
    await act(async () => reopened.result.current.handlePublish(code, revision))
    const [first, retry, receipt, next] = vi.mocked(publishProcess).mock.calls
    expect(first[2]).toBe(preview.idempotencyKey)
    expect(retry).toEqual(first)
    expect(receipt).toEqual(first)
    expect(next[2]).not.toBe(first[2])
    vi.mocked(publishProcess).mockReset()
  })

  it('does not attach host preflight guidance to a revision conflict', async () => {
    const source = listMockProcesses().data[0]
    vi.mocked(listProcesses).mockResolvedValue(listMockProcesses())
    const diagnostic = 'Process revision mismatch'
    vi.mocked(publishProcess).mockRejectedValue({
      isAxiosError: true,
      response: {
        status: 409,
        data: { code: 'PROCESS_REVISION_CONFLICT', detail: diagnostic },
      },
    })
    const { result } = renderHook(() => useProcessManagementData(translate, vi.fn()), {
      wrapper: routerWrapper,
    })
    await waitFor(() => expect(result.current.loading).toBe(false))
    await act(async () => result.current.handlePublish(source.code, source.revision))
    expect(result.current.publicationFailure).toEqual({
      processCode: source.code,
      messages: [diagnostic],
    })
    vi.mocked(publishProcess).mockReset()
  })

  it('allows only one process mutation at a time', async () => {
    const source = listMockProcesses().data[0]
    vi.mocked(listProcesses).mockResolvedValue(listMockProcesses())
    const creation = deferred<Awaited<ReturnType<typeof createProcess>>>()
    const deletion = deferred<void>()
    vi.mocked(createProcess).mockReturnValue(creation.promise)
    vi.mocked(deleteProcess).mockReturnValue(deletion.promise)
    const { result } = renderHook(() => useProcessManagementData(translate, vi.fn()), {
      wrapper: routerWrapper,
    })
    await waitFor(() => expect(result.current.loading).toBe(false))

    let creationRequest!: Promise<void>
    const file = new File(['<bpm/>'], 'process.bpm', { type: 'application/xml' })
    act(() => {
      creationRequest = result.current.handleCreateProcess('TBBPM')
      void result.current.handleCreateProcess('BPMN')
      void result.current.handleDelete(source.code, source.revision)
      void result.current.handleDuplicate(source.code, source.name)
      void result.current.handlePublish(source.code, source.revision)
      void result.current.handleImportXml(file)
    })

    expect(createProcess).toHaveBeenCalledOnce()
    expect(deleteProcess).not.toHaveBeenCalled()
    expect(duplicateProcess).not.toHaveBeenCalled()
    expect(publishProcess).not.toHaveBeenCalled()
    expect(importProcessXml).not.toHaveBeenCalled()

    await act(async () => {
      creation.resolve({ ...source, xml: '<bpm/>' })
      await creationRequest
    })

    await act(async () => {
      const deletionRequest = result.current.handleDelete(source.code, source.revision)
      deletion.resolve()
      await deletionRequest
    })
    expect(deleteProcess).toHaveBeenCalledOnce()
  })

  it.each(['page change', 'unmount'] as const)(
    'does not reload an obsolete query after a mutation and %s',
    async (change) => {
      const deletion = deferred<void>()
      vi.mocked(deleteProcess).mockReturnValueOnce(deletion.promise)
      const processes = Array.from({ length: 20 }, (_, index) => ({
        ...listMockProcesses().data[0],
        code: `process-${index}`,
      }))
      vi.mocked(listProcesses).mockImplementation(async (params) => {
        const page = params?.page ?? 1
        return {
          data: processes.slice((page - 1) * 10, page * 10),
          total: processes.length,
          page,
          pageSize: 10,
        }
      })
      const { result, unmount } = renderHook(() => useProcessManagementData(translate, vi.fn()), {
        wrapper: routerWrapper,
      })
      await waitFor(() => expect(result.current.loading).toBe(false))
      let deleting!: Promise<void>
      act(() => {
        deleting = result.current.handleDelete('old-row', '00000000-0000-4000-8000-000000000001')
      })
      if (change === 'page change') {
        act(() => result.current.setPage(2))
        await waitFor(() =>
          expect(listProcesses).toHaveBeenLastCalledWith(expect.objectContaining({ page: 2 }))
        )
      } else unmount()
      vi.mocked(listProcesses).mockClear()
      await act(async () => {
        deletion.resolve()
        await deleting
      })
      if (change === 'page change') {
        expect(listProcesses).toHaveBeenLastCalledWith(expect.objectContaining({ page: 2 }))
      } else {
        expect(listProcesses).not.toHaveBeenCalled()
        expect(message.success).not.toHaveBeenCalled()
      }
    }
  )

  it('does not recover an obsolete process query during URL filter debounce', async () => {
    const previous = deferred<ProcessListResponse>()
    const current = { ...listMockProcesses({ page: 2, pageSize: 1 }), total: 11, pageSize: 10 }
    vi.mocked(listProcesses).mockReturnValueOnce(previous.promise).mockResolvedValue(current)
    const { result } = renderHook(
      () => {
        const navigate = useNavigate()
        return {
          state: useProcessManagementData(translate, navigate),
          navigate,
          location: useLocation(),
        }
      },
      {
        wrapper: ({ children }: PropsWithChildren) => (
          <MemoryRouter initialEntries={['/?page=2&keyword=old']}>{children}</MemoryRouter>
        ),
      }
    )
    await waitFor(() => expect(listProcesses).toHaveBeenCalledOnce())

    await act(() => result.current.navigate('/?page=2&keyword=new'))
    await act(async () => {
      previous.resolve({ data: [], total: 0, page: 2, pageSize: 10 })
      await previous.promise
    })

    expect(new URLSearchParams(result.current.location.search).get('page')).toBe('2')
    expect(new URLSearchParams(result.current.location.search).get('keyword')).toBe('new')
    await waitFor(() =>
      expect(listProcesses).toHaveBeenLastCalledWith(
        expect.objectContaining({ page: 2, keyword: 'new' })
      )
    )
    await waitFor(() => expect(result.current.state.processes).toEqual(current.data))
  })

  it('does not recover an obsolete log query during URL filter debounce', async () => {
    const previous = deferred<LogListResponse>()
    const current = { data: [mockLogs[1]], total: 21, page: 2, pageSize: 20 }
    vi.mocked(listLogs).mockReturnValueOnce(previous.promise).mockResolvedValue(current)
    const { result } = renderHook(
      () => ({
        state: useLogsPageState(translate),
        navigate: useNavigate(),
        location: useLocation(),
      }),
      {
        wrapper: ({ children }: PropsWithChildren) => (
          <MemoryRouter initialEntries={['/?page=2&keyword=old']}>{children}</MemoryRouter>
        ),
      }
    )
    await waitFor(() => expect(listLogs).toHaveBeenCalledOnce())

    await act(() => result.current.navigate('/?page=2&keyword=new'))
    await act(async () => {
      previous.resolve({ data: [], total: 0, page: 2, pageSize: 20 })
      await previous.promise
    })

    expect(new URLSearchParams(result.current.location.search).get('page')).toBe('2')
    expect(new URLSearchParams(result.current.location.search).get('keyword')).toBe('new')
    await waitFor(() =>
      expect(listLogs).toHaveBeenLastCalledWith(
        expect.objectContaining({ page: 2, keyword: 'new' })
      )
    )
    await waitFor(() => expect(result.current.state.logs).toEqual(current.data))
  })

  it('keeps the newest log list when an older page responds last', async () => {
    const first = deferred<LogListResponse>()
    const oldLog = { ...mockLogs[0], id: 'old-log' }
    const newLog = { ...mockLogs[1], id: 'new-log' }
    vi.mocked(listLogs)
      .mockReturnValueOnce(first.promise)
      .mockResolvedValueOnce({ data: [newLog], total: 1, page: 2, pageSize: 20 })

    const { result } = renderHook(() => useLogsPageState(translate), {
      wrapper: routerWrapper,
    })
    await waitFor(() => expect(listLogs).toHaveBeenCalledTimes(1))

    act(() => result.current.setPage(2))
    await waitFor(() => expect(result.current.logs).toEqual([newLog]))

    first.resolve({ data: [oldLog], total: 1, page: 1, pageSize: 20 })
    await act(async () => {
      await first.promise
    })

    expect(result.current.logs).toEqual([newLog])
    expect(result.current.loading).toBe(false)
  })

  it('debounces natural typing into one log query with the final text filters', async () => {
    vi.mocked(listLogs).mockResolvedValue({ data: [], total: 0, page: 1, pageSize: 20 })
    const { result } = renderHook(() => useLogsPageState(translate), {
      wrapper: routerWrapper,
    })
    await waitFor(() => expect(listLogs).toHaveBeenCalledTimes(1))

    for (const value of ['o', 'or', 'ord', 'orde', 'order']) {
      await act(async () => {
        result.current.updateFilter('keyword', value)
        await Promise.resolve()
      })
    }

    expect(listLogs).toHaveBeenCalledTimes(1)
    await waitFor(() => expect(listLogs).toHaveBeenCalledTimes(2), { timeout: 1_000 })
    expect(listLogs).toHaveBeenLastCalledWith(expect.objectContaining({ keyword: 'order' }))
  })

  it('keeps the newest log detail after rapid row selection', async () => {
    const first = deferred<ExecutionLog>()
    const oldLog = { ...mockLogs[0], id: 'old-detail' }
    const newLog = { ...mockLogs[1], id: 'new-detail' }
    vi.mocked(listLogs).mockResolvedValue({ data: [], total: 0, page: 1, pageSize: 20 })
    vi.mocked(getLogById).mockReturnValueOnce(first.promise).mockResolvedValueOnce(newLog)

    const { result } = renderHook(() => useLogsPageState(translate), {
      wrapper: routerWrapper,
    })
    await waitFor(() => expect(result.current.loading).toBe(false))

    void result.current.handleViewDetail(oldLog.id)
    await act(async () => {
      await result.current.handleViewDetail(newLog.id)
    })
    expect(result.current.selectedLog).toEqual(newLog)

    first.resolve(oldLog)
    await act(async () => {
      await first.promise
    })

    expect(result.current.selectedLog).toEqual(newLog)
  })

  it('coalesces repeated log export clicks while the request is pending', async () => {
    const exportRequest = deferred<Blob>()
    vi.mocked(exportLogs).mockReturnValue(exportRequest.promise)
    Object.defineProperty(window.URL, 'createObjectURL', {
      configurable: true,
      value: vi.fn(() => 'blob:logs'),
    })
    Object.defineProperty(window.URL, 'revokeObjectURL', {
      configurable: true,
      value: vi.fn(),
    })
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined)
    vi.mocked(listLogs).mockResolvedValue({ data: [], total: 0, page: 1, pageSize: 20 })

    const { result } = renderHook(() => useLogsPageState(translate), {
      wrapper: routerWrapper,
    })
    await waitFor(() => expect(result.current.loading).toBe(false))

    let first!: Promise<void>
    let second!: Promise<void>
    act(() => {
      first = result.current.handleExport()
      second = result.current.handleExport()
    })
    expect(exportLogs).toHaveBeenCalledTimes(1)
    expect(result.current.exporting).toBe(true)

    await act(async () => {
      exportRequest.resolve(new Blob(['logs']))
      await Promise.all([first, second])
    })
    expect(result.current.exporting).toBe(false)
  })

  it('does not download a late log export after leaving the page', async () => {
    const exportRequest = deferred<Blob>()
    const createObjectUrl = vi.fn(() => 'blob:logs')
    vi.mocked(exportLogs).mockReturnValue(exportRequest.promise)
    vi.mocked(listLogs).mockResolvedValue({ data: [], total: 0, page: 1, pageSize: 20 })
    Object.defineProperty(window.URL, 'createObjectURL', {
      configurable: true,
      value: createObjectUrl,
    })

    const { result, unmount } = renderHook(() => useLogsPageState(translate), {
      wrapper: routerWrapper,
    })
    await waitFor(() => expect(result.current.loading).toBe(false))

    let exporting!: Promise<void>
    act(() => {
      exporting = result.current.handleExport()
    })
    unmount()
    await act(async () => {
      exportRequest.resolve(new Blob(['logs']))
      await exporting
    })

    expect(createObjectUrl).not.toHaveBeenCalled()
    expect(message.success).not.toHaveBeenCalled()
  })

  it('purges every bounded batch once and reloads the active query', async () => {
    const firstBatch = deferred<{ deletedCount: number; hasMore: boolean; purgedAt: string }>()
    vi.mocked(listLogs).mockResolvedValue({ data: [], total: 0, page: 1, pageSize: 20 })
    vi.mocked(purgeLogs)
      .mockReturnValueOnce(firstBatch.promise)
      .mockResolvedValueOnce({ deletedCount: 1, hasMore: false, purgedAt: '2026-09-08T00:00:01Z' })

    const { result } = renderHook(() => useLogsPageState(translate), {
      wrapper: routerWrapper,
    })
    await waitFor(() => expect(result.current.loading).toBe(false))

    let purge!: Promise<boolean>
    act(() => {
      purge = result.current.handlePurge('2026-08-01T00:00:00Z')
      void result.current.handlePurge('2026-08-01T00:00:00Z')
    })
    expect(purgeLogs).toHaveBeenCalledTimes(1)
    act(() => result.current.updateFilter('keyword', 'latest-query'))
    await waitFor(() =>
      expect(listLogs).toHaveBeenLastCalledWith(
        expect.objectContaining({ keyword: 'latest-query' })
      )
    )

    await act(async () => {
      firstBatch.resolve({
        deletedCount: 2,
        hasMore: true,
        purgedAt: '2026-09-08T00:00:00Z',
      })
      await purge
    })

    expect(purgeLogs).toHaveBeenCalledTimes(2)
    expect(listLogs).toHaveBeenLastCalledWith(expect.objectContaining({ keyword: 'latest-query' }))
    expect(message.success).toHaveBeenCalledWith(expect.stringContaining('3'))
    expect(result.current.purging).toBe(false)
  })

  it('reports purge failure without converting it into success', async () => {
    vi.mocked(listLogs).mockResolvedValue({ data: [], total: 0, page: 1, pageSize: 20 })
    vi.mocked(purgeLogs).mockRejectedValue(new Error('purge unavailable'))
    const { result } = renderHook(() => useLogsPageState(translate), {
      wrapper: routerWrapper,
    })
    await waitFor(() => expect(result.current.loading).toBe(false))

    let succeeded = true
    await act(async () => {
      succeeded = await result.current.handlePurge('2026-08-01T00:00:00Z')
    })
    expect(succeeded).toBe(false)
    expect(message.error).toHaveBeenCalled()
    expect(result.current.purging).toBe(false)
  })

  it('ignores a purge response that arrives after leaving the page', async () => {
    const purgeRequest = deferred<{ deletedCount: number; hasMore: boolean; purgedAt: string }>()
    vi.mocked(listLogs).mockResolvedValue({ data: [], total: 0, page: 1, pageSize: 20 })
    vi.mocked(purgeLogs).mockReturnValue(purgeRequest.promise)
    const { result, unmount } = renderHook(() => useLogsPageState(translate), {
      wrapper: routerWrapper,
    })
    await waitFor(() => expect(result.current.loading).toBe(false))

    let purging!: Promise<boolean>
    act(() => {
      purging = result.current.handlePurge('2026-08-01T00:00:00Z')
    })
    unmount()
    purgeRequest.resolve({ deletedCount: 2, hasMore: false, purgedAt: '2026-09-08T00:00:00Z' })
    await expect(purging).resolves.toBe(false)

    expect(listLogs).toHaveBeenCalledTimes(1)
    expect(message.success).not.toHaveBeenCalled()
  })

  it('keeps the newest process page when an older page responds last', async () => {
    const first = deferred<ProcessListResponse>()
    const oldPage = listMockProcesses({ page: 1, pageSize: 1 })
    const newPage = listMockProcesses({ page: 2, pageSize: 1 })
    vi.mocked(listProcesses).mockReturnValueOnce(first.promise).mockResolvedValueOnce(newPage)

    const { result } = renderHook(() => useProcessManagementData(translate, vi.fn()), {
      wrapper: routerWrapper,
    })
    await waitFor(() => expect(listProcesses).toHaveBeenCalledTimes(1))

    act(() => result.current.setPage(2))
    await waitFor(() => expect(result.current.processes).toEqual(newPage.data))

    first.resolve(oldPage)
    await act(async () => {
      await first.promise
    })

    expect(result.current.processes).toEqual(newPage.data)
    expect(result.current.loading).toBe(false)
  })

  it('keeps log load failures visible until a retry succeeds', async () => {
    const recovered = { data: [mockLogs[0]], total: 1, page: 1, pageSize: 20 }
    vi.mocked(listLogs)
      .mockRejectedValueOnce(new Error('unavailable'))
      .mockResolvedValueOnce(recovered)

    const { result } = renderHook(() => useLogsPageState(translate), {
      wrapper: routerWrapper,
    })
    await waitFor(() => expect(result.current.loadError).toBe(true))

    await act(async () => {
      result.current.reload()
      await Promise.resolve()
    })
    await waitFor(() => expect(result.current.loadError).toBe(false))
    expect(result.current.logs).toEqual(recovered.data)
  })

  it('keeps process load failures visible until a retry succeeds', async () => {
    const recovered = listMockProcesses({ page: 1, pageSize: 20 })
    vi.mocked(listProcesses)
      .mockRejectedValueOnce(new Error('unavailable'))
      .mockResolvedValueOnce(recovered)

    const { result } = renderHook(() => useProcessManagementData(translate, vi.fn()), {
      wrapper: routerWrapper,
    })
    await waitFor(() => expect(result.current.loadError).toBe(true))

    await act(async () => {
      result.current.reload()
      await Promise.resolve()
    })
    await waitFor(() => expect(result.current.loadError).toBe(false))
    expect(result.current.processes).toEqual(recovered.data)
  })
})
