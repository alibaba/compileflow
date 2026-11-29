import { act, renderHook, waitFor } from '@testing-library/react'
import type { PropsWithChildren } from 'react'
import { Provider } from 'react-redux'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { useAppSelector } from '@/app/hooks'
import { store } from '@/app/store'
import { loadOperateProcess, loadProcess } from '@/authoring/designer/store/editorSlice'
import type { UnifiedProcessDefinition } from '@/authoring/designer/types/flowDefinition'
import { ROUTES } from '@/shared/navigation/routes'

import { useDesignerPageActions } from '../useDesignerPageActions'

const mocks = vi.hoisted(() => ({
  create: vi.fn(),
  remove: vi.fn(),
  removeRemote: vi.fn(),
  suggestName: vi.fn(),
  success: vi.fn(),
  error: vi.fn(),
  warning: vi.fn(),
}))
vi.mock('antd', () => ({ App: { useApp: () => ({ message: mocks }) } }))
vi.mock('@/shared/api/processes', () => ({
  deleteProcess: mocks.removeRemote,
  getProcessByCode: vi.fn(),
  updateProcess: vi.fn(),
}))
vi.mock('@/authoring/designer/api/processStorage', () => ({
  processStorage: {
    createProcess: mocks.create,
    deleteProcess: mocks.remove,
    suggestAvailableProcessName: mocks.suggestName,
  },
}))
vi.mock('@/authoring/designer/canvas/canvasExport', () => ({ exportBoth: vi.fn() }))

function loadLocal(id: string, requestId: string) {
  const flow: UnifiedProcessDefinition = {
    id,
    code: id,
    name: id,
    type: 'TBBPM',
    nodes: [],
    connections: [],
  }
  store.dispatch(loadProcess.pending(requestId, id))
  store.dispatch(
    loadProcess.fulfilled({ flow, revision: 'revision-' + requestId, warnings: [] }, requestId, id)
  )
}

function deferredStorage() {
  let resolve!: () => void
  let reject!: (error: Error) => void
  const promise = new Promise<void>((complete, fail) => {
    resolve = complete
    reject = fail
  })
  mocks.create.mockImplementation(async () => {
    await promise
    return { revision: 'created-revision' }
  })
  mocks.remove.mockReturnValue(promise)
  return { resolve, reject }
}

function beginXmlReplacement() {
  return (apply: () => void) => {
    apply()
    return true
  }
}

function renderActions() {
  const navigate = vi.fn()
  const hook = renderHook(
    () => {
      const editor = useAppSelector((state) => state.editor.present)
      return useDesignerPageActions({
        beginXmlReplacement,
        currentProcess: editor.currentProcess,
        operateBinding: editor.operateBinding,
        dispatch: store.dispatch,
        navigate,
        graph: null,
        copyNodes: vi.fn(),
        pasteNodes: vi.fn(),
        selectedNodeId: null,
      })
    },
    { wrapper: ({ children }: PropsWithChildren) => <Provider store={store}>{children}</Provider> }
  )
  return { ...hook, navigate }
}

describe.each(['duplicate', 'delete'] as const)('local designer %s completion', (operation) => {
  beforeEach(() => {
    vi.resetAllMocks()
    mocks.suggestName.mockImplementation((name: string) => Promise.resolve(name))
    loadLocal('draft-a', 'initial-document')
  })

  function start(actions: ReturnType<typeof useDesignerPageActions>['actions']) {
    return operation === 'duplicate' ? actions.onDuplicate() : actions.onDelete()
  }

  function storageCall() {
    return operation === 'duplicate' ? mocks.create : mocks.remove
  }

  it('navigates after the current operation succeeds', async () => {
    const storage = deferredStorage()
    const { result, navigate } = renderActions()
    let pending!: Promise<void>
    act(() => {
      pending = start(result.current.actions)
    })
    await waitFor(() => expect(storageCall()).toHaveBeenCalledOnce())

    await act(async () => {
      storage.resolve()
      await pending
    })

    expect(mocks.success).toHaveBeenCalledOnce()
    expect(mocks.error).not.toHaveBeenCalled()
    if (operation === 'duplicate') {
      const created = store.getState().editor.present.currentProcess
      expect(created?.id).not.toBe('draft-a')
      expect(navigate).toHaveBeenCalledWith(expect.stringContaining(created!.id), { replace: true })
    } else {
      expect(store.getState().editor.present.currentProcess).toBeNull()
      expect(mocks.remove).toHaveBeenCalledWith('draft-a', 'revision-initial-document')
      expect(navigate).toHaveBeenCalledWith(ROUTES.BUILD)
    }
  })

  it('reports a current storage failure without navigating', async () => {
    const storage = deferredStorage()
    const { result, navigate } = renderActions()
    let pending!: Promise<void>
    act(() => {
      pending = start(result.current.actions)
    })
    await waitFor(() => expect(storageCall()).toHaveBeenCalledOnce())

    await act(async () => {
      storage.reject(new Error('Storage failed'))
      await pending
    })

    expect(store.getState().editor.present.currentProcess?.id).toBe('draft-a')
    expect(mocks.error).toHaveBeenCalledOnce()
    expect(mocks.success).not.toHaveBeenCalled()
    expect(navigate).not.toHaveBeenCalled()
  })

  describe.each(['unmount', 'switch', 'roundtrip', 'pending-switch'] as const)(
    'after %s',
    (transition) => {
      it.each(['success', 'failure'] as const)('ignores obsolete %s', async (outcome) => {
        const storage = deferredStorage()
        const { result, unmount, navigate } = renderActions()
        let pending!: Promise<void>
        act(() => {
          pending = start(result.current.actions)
        })
        await waitFor(() => expect(storageCall()).toHaveBeenCalledOnce())

        if (transition === 'unmount') {
          unmount()
        } else {
          act(() => {
            if (transition === 'pending-switch') {
              store.dispatch(loadProcess.pending('next-document', 'draft-b'))
              return
            }
            loadLocal('draft-b', 'next-document')
            if (transition === 'roundtrip') loadLocal('draft-a', 'reloaded-original')
          })
        }
        const selected = store.getState().editor.present

        await act(async () => {
          if (outcome === 'success') storage.resolve()
          else storage.reject(new Error('Obsolete storage failure'))
          await pending
        })

        expect(navigate).not.toHaveBeenCalled()
        expect(mocks.success).not.toHaveBeenCalled()
        expect(mocks.error).not.toHaveBeenCalled()
        if (transition !== 'unmount') {
          expect(store.getState().editor.present).toEqual(selected)
        }
      })
    }
  )
})
function loadOperate(id: string, requestId: string) {
  const flow: UnifiedProcessDefinition = {
    id,
    code: id,
    name: id,
    type: 'TBBPM',
    nodes: [],
    connections: [],
  }
  store.dispatch(loadOperateProcess.pending(requestId, id))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow,
        operateProcessCode: id,
        revision:
          requestId === 'initial-document'
            ? '00000000-0000-4000-8000-000000000001'
            : '00000000-0000-4000-8000-000000000002',
        warnings: [],
      },
      requestId,
      id
    )
  )
}

describe.each(['local', 'operate'] as const)('retained %s delete confirmation', (origin) => {
  const loadOriginal = origin === 'local' ? loadLocal : loadOperate

  beforeEach(() => {
    vi.resetAllMocks()
    mocks.remove.mockResolvedValue(undefined)
    mocks.removeRemote.mockResolvedValue(undefined)
    loadOriginal('draft-a', 'initial-document')
  })

  it.each(['unmount', 'local-b', 'operate-b', 'local-roundtrip', 'operate-roundtrip'] as const)(
    'does not delete after %s',
    async (transition) => {
      const { result, unmount, navigate } = renderActions()
      const confirmOriginal = result.current.actions.onDelete
      if (transition === 'unmount') {
        unmount()
      } else {
        act(() => {
          const loadNext = transition.startsWith('local') ? loadLocal : loadOperate
          loadNext('draft-b', 'next-document')
          if (transition.endsWith('roundtrip')) loadOriginal('draft-a', 'reloaded-original')
        })
      }
      const selected = store.getState().editor.present

      await act(async () => confirmOriginal())

      expect(mocks.removeRemote).not.toHaveBeenCalled()
      expect(mocks.remove).not.toHaveBeenCalled()
      expect(store.getState().editor.present).toEqual(selected)
      expect(navigate).not.toHaveBeenCalled()
      expect(mocks.success).not.toHaveBeenCalled()
      expect(mocks.error).not.toHaveBeenCalled()
    }
  )
})
