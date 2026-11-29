import { act, renderHook, waitFor } from '@testing-library/react'
import { createElement, type PropsWithChildren } from 'react'
import { Provider } from 'react-redux'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { store } from '@/app/store'
import { loadProcess } from '@/authoring/designer/store/editorSlice'
import type { DesignerEntryDescriptor } from '@/shared/navigation/designerNavigation'
import { ROUTES } from '@/shared/navigation/routes'

import { useProcessInitialization } from '../useProcessInitialization'

const mocks = vi.hoisted(() => ({
  loadProcess: vi.fn(),
  navigate: vi.fn(),
  success: vi.fn(),
  error: vi.fn(),
  t: vi.fn(),
}))
vi.mock('antd', () => ({ App: { useApp: () => ({ message: mocks }) } }))
vi.mock('react-router-dom', () => ({ useNavigate: () => mocks.navigate }))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: mocks.t }) }))
vi.mock('@/authoring/designer/api/processStorage', () => ({
  processStorage: { loadProcess: mocks.loadProcess },
}))

const entry: DesignerEntryDescriptor = {
  source: 'workspaceProcess',
  modelType: 'tbbpm',
  processId: 'draft',
  templateId: null,
  exampleId: null,
  processCode: null,
}
const wrapper = ({ children }: PropsWithChildren) => createElement(Provider, { store, children })

describe('useProcessInitialization failure UX contract', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    mocks.t.mockImplementation((key: string) => key)
    store.dispatch(loadProcess.pending('seed', 'retained'))
    store.dispatch(
      loadProcess.fulfilled(
        {
          revision: 'retained-r1',
          flow: {
            id: 'retained',
            code: 'retained',
            name: 'Retained',
            type: 'TBBPM',
            nodes: [],
            connections: [],
          },
          warnings: [],
        },
        'seed',
        'retained'
      )
    )
  })

  it('keeps a failed load visible and retries the same document without navigating away', async () => {
    const restored = {
      id: 'draft',
      code: 'draft',
      name: 'Draft',
      type: 'TBBPM' as const,
      definition: '<bpm code="draft"/>',
      revision: 'draft-r1',
      createdAt: 1,
      updatedAt: 1,
    }
    let resume!: (value: typeof restored) => void
    const retryLoad = new Promise<typeof restored>((resolve) => {
      resume = resolve
    })
    mocks.loadProcess
      .mockRejectedValueOnce(new Error('Stored draft unavailable'))
      .mockReturnValueOnce(retryLoad)
    const { result } = renderHook(() => useProcessInitialization({ entryPayload: entry }), {
      wrapper,
    })

    await waitFor(() => expect(result.current.status).toBe('error'))
    expect(result.current.errorMessage).toBe('Stored draft unavailable')
    expect(result.current.exitRoute).toBe(ROUTES.BUILD)
    expect(mocks.error).toHaveBeenCalledExactlyOnceWith('Stored draft unavailable')
    expect(mocks.navigate).not.toHaveBeenCalled()

    act(() => result.current.retry())

    expect(result.current.status).toBe('loading')
    expect(result.current.errorMessage).toBeNull()
    expect(result.current.exitRoute).toBeNull()
    await waitFor(() => expect(mocks.loadProcess).toHaveBeenCalledTimes(2))
    expect(mocks.loadProcess).toHaveBeenNthCalledWith(2, 'draft')
    await act(async () => {
      resume(restored)
      await retryLoad
    })

    await waitFor(() => expect(result.current.status).toBe('ready'))
    expect(result.current.errorMessage).toBeNull()
    expect(store.getState().editor.present.currentProcess?.id).toBe('draft')
    expect(mocks.error).toHaveBeenCalledOnce()
    expect(mocks.navigate).not.toHaveBeenCalled()
  })

  it('surfaces an unexpected initialization error instead of leaving the document loading', async () => {
    mocks.t.mockImplementationOnce(() => {
      throw new Error('Translation catalogue unavailable')
    })
    const { result } = renderHook(
      () =>
        useProcessInitialization({
          entryPayload: { ...entry, source: 'template', processId: null },
        }),
      { wrapper }
    )

    await waitFor(() => expect(result.current.status).toBe('error'))
    expect(result.current.errorMessage).toBe('designer.flowInit.errorGeneric')
    expect(result.current.exitRoute).toBe(ROUTES.BUILD)
    expect(mocks.error).toHaveBeenCalledExactlyOnceWith('designer.flowInit.errorGeneric')
    expect(mocks.loadProcess).not.toHaveBeenCalled()
    expect(mocks.navigate).not.toHaveBeenCalled()
  })
})
