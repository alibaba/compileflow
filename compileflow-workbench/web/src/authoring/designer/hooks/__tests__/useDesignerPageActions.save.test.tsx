import type { Graph } from '@antv/x6'
import { act, renderHook, waitFor } from '@testing-library/react'
import type { PropsWithChildren } from 'react'
import { Provider } from 'react-redux'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import {
  addNode,
  loadOperateProcess,
  updateProcessInfo,
} from '@/authoring/designer/store/editorSlice'
import { setPendingFieldDraft } from '@/authoring/designer/store/uiSlice'
import i18n from '@/shared/i18n'
import { ROUTES } from '@/shared/navigation/routes'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import { useDesignerPageActions } from '../useDesignerPageActions'
import { type BeginXmlReplacement, useXmlDraft } from '../useXmlDraft'

const mocks = vi.hoisted(() => ({
  update: vi.fn(),
  remove: vi.fn(),
  exportBoth: vi.fn(),
  success: vi.fn(),
  error: vi.fn(),
  warning: vi.fn(),
}))
vi.mock('antd', () => ({ App: { useApp: () => ({ message: mocks }) } }))
vi.mock('@/shared/api/processes', () => ({
  updateProcess: mocks.update,
  deleteProcess: mocks.remove,
  getProcessByCode: vi.fn(),
}))
vi.mock('@/authoring/designer/canvas/canvasExport', () => ({ exportBoth: mocks.exportBoth }))

const flow: UnifiedProcessDefinition = {
  id: 'draft',
  code: 'draft',
  name: 'Draft',
  type: 'TBBPM',
  nodes: [],
  connections: [],
}

function load(requestId: string) {
  store.dispatch(loadOperateProcess.pending(requestId, 'draft'))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow,
        operateProcessCode: 'draft',
        revision: '00000000-0000-4000-8000-000000000001',
        warnings: [],
      },
      requestId,
      'draft'
    )
  )
  store.dispatch(UndoActionCreators.clearHistory())
}

function beginXmlReplacement() {
  return (apply: () => void) => {
    apply()
    return true
  }
}

function renderActions(callback: () => ReturnType<typeof useDesignerPageActions>) {
  return renderHook(callback, {
    wrapper: ({ children }: PropsWithChildren) => <Provider store={store}>{children}</Provider>,
  })
}

function renderDeleteActions(begin: BeginXmlReplacement = beginXmlReplacement) {
  const navigate = vi.fn()
  const hook = renderActions(() =>
    useDesignerPageActions({
      beginXmlReplacement: begin,
      currentProcess: store.getState().editor.present.currentProcess,
      operateBinding: store.getState().editor.present.operateBinding,
      dispatch: store.dispatch,
      navigate,
      graph: null,
      copyNodes: vi.fn(),
      pasteNodes: vi.fn(),
      selectedNodeId: null,
    })
  )
  return { ...hook, navigate }
}

function loadNextDocument() {
  store.dispatch(loadOperateProcess.pending('next-document', 'next'))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow: { ...flow, id: 'next', code: 'next' },
        operateProcessCode: 'next',
        revision: '00000000-0000-4000-8000-000000000003',
        warnings: [],
      },
      'next-document',
      'next'
    )
  )
}

describe('designer save navigation result', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    load('initial')
    store.dispatch(
      setPendingFieldDraft({
        ownerId: 'save-result-field',
        documentRequestId: 'initial',
        pending: false,
      })
    )
  })

  it('deletes the current confirmed target and navigates after success', async () => {
    mocks.remove.mockResolvedValue(undefined)
    const { result, navigate } = renderDeleteActions()

    await act(async () => result.current.actions.onDelete())

    expect(mocks.remove).toHaveBeenCalledWith('draft', '00000000-0000-4000-8000-000000000001')
    expect(mocks.success).toHaveBeenCalledOnce()
    expect(navigate).toHaveBeenCalledWith(ROUTES.OPERATE_PROCESSES)
  })

  it.each(['resolve', 'reject'] as const)(
    'retains the confirmed delete target across document changes and ignores its late %s',
    async (outcome) => {
      let settle!: () => void
      mocks.remove.mockReturnValue(
        new Promise<void>((resolve, reject) => {
          settle = () => (outcome === 'resolve' ? resolve() : reject(new Error('Retired delete')))
        })
      )
      const { result, rerender, navigate } = renderDeleteActions()
      let deleting!: Promise<void>
      act(() => {
        deleting = result.current.actions.onDelete()
      })
      act(() => loadNextDocument())
      rerender()
      await waitFor(() => expect(mocks.remove).toHaveBeenCalledOnce())
      await act(async () => {
        settle()
        await deleting
      })

      expect(mocks.remove).toHaveBeenCalledWith('draft', '00000000-0000-4000-8000-000000000001')
      expect(store.getState().editor.present.currentProcess?.code).toBe('next')
      expect(mocks.success).not.toHaveBeenCalled()
      expect(mocks.error).not.toHaveBeenCalled()
      expect(navigate).not.toHaveBeenCalled()
    }
  )

  it.each(['resolve', 'reject'] as const)(
    'ignores the delete callback after unmount: %s',
    async (outcome) => {
      let settle!: () => void
      mocks.remove.mockReturnValue(
        new Promise<void>((resolve, reject) => {
          settle = () => (outcome === 'resolve' ? resolve() : reject(new Error('Unmounted delete')))
        })
      )
      const { result, unmount, navigate } = renderDeleteActions()
      let deleting!: Promise<void>
      act(() => {
        deleting = result.current.actions.onDelete()
      })
      await waitFor(() => expect(mocks.remove).toHaveBeenCalledOnce())
      unmount()
      await act(async () => {
        settle()
        await deleting
      })

      expect(mocks.remove).toHaveBeenCalledWith('draft', '00000000-0000-4000-8000-000000000001')
      expect(mocks.success).not.toHaveBeenCalled()
      expect(mocks.error).not.toHaveBeenCalled()
      expect(navigate).not.toHaveBeenCalled()
    }
  )

  it('copies every selected canvas node after select-all', () => {
    const copyNodes = vi.fn()
    const graph = {
      getSelectedCells: () => [
        { id: 'first', isNode: () => true },
        { id: 'edge', isNode: () => false },
        { id: 'second', isNode: () => true },
      ],
    } as unknown as Graph
    const { result } = renderActions(() =>
      useDesignerPageActions({
        beginXmlReplacement,
        currentProcess: store.getState().editor.present.currentProcess,
        dispatch: store.dispatch,
        navigate: vi.fn(),
        graph,
        copyNodes,
        pasteNodes: vi.fn(),
        selectedNodeId: 'stale-single-selection',
      })
    )

    act(() => result.current.actions.onCopy())

    expect(copyNodes).toHaveBeenCalledWith(['first', 'second'])
  })

  it('does not copy a stale single selection when the canvas contains only selected edges', () => {
    const copyNodes = vi.fn()
    const graph = {
      getSelectedCells: () => [{ id: 'edge', isNode: () => false }],
    } as unknown as Graph
    const { result } = renderActions(() =>
      useDesignerPageActions({
        beginXmlReplacement,
        currentProcess: store.getState().editor.present.currentProcess,
        dispatch: store.dispatch,
        navigate: vi.fn(),
        graph,
        copyNodes,
        pasteNodes: vi.fn(),
        selectedNodeId: 'stale-single-selection',
      })
    )

    act(() => result.current.actions.onCopy())

    expect(copyNodes).not.toHaveBeenCalled()
    expect(mocks.warning).toHaveBeenCalledOnce()
  })

  it('resolves the active theme background before exporting the canvas', async () => {
    document.documentElement.style.setProperty('--color-bg-base', '#141414')
    const graph = {} as Graph
    const { result } = renderActions(() =>
      useDesignerPageActions({
        beginXmlReplacement,
        currentProcess: store.getState().editor.present.currentProcess,
        dispatch: store.dispatch,
        navigate: vi.fn(),
        graph,
        copyNodes: vi.fn(),
        pasteNodes: vi.fn(),
        selectedNodeId: null,
      })
    )

    try {
      await act(async () => result.current.actions.onExportImage())
      expect(mocks.exportBoth).toHaveBeenCalledWith(graph, {
        filename: 'Draft',
        backgroundColor: '#141414',
      })
    } finally {
      document.documentElement.style.removeProperty('--color-bg-base')
    }
  })

  it('reveals unapplied XML before import without starting a file read', () => {
    const { result: xml } = renderHook(() =>
      useXmlDraft({ sourceXml: '<canvas/>', documentId: 'initial', onApply: vi.fn() })
    )
    const { result } = renderDeleteActions(xml.current.beginReplacement)
    const click = vi.spyOn(HTMLInputElement.prototype, 'click').mockImplementation(() => {})
    try {
      act(() => xml.current.handleChange('<pending/>'))
      act(() => result.current.actions.onImportXml())
      expect(click).not.toHaveBeenCalled()
      expect(xml.current).toMatchObject({ draft: '<pending/>', isDirty: true })
      expect(store.getState().ui.viewMode).toBe('xml')
      expect(mocks.warning).toHaveBeenCalledWith(i18n.t('designer.xmlEditor.discardMessage'))
    } finally {
      click.mockRestore()
    }
  })

  it('ignores a late file read error after document reload', async () => {
    let input!: HTMLInputElement
    const click = vi.spyOn(HTMLInputElement.prototype, 'click').mockImplementation(function (
      this: HTMLInputElement
    ) {
      input = this
    })
    let fail!: (error: Error) => void
    const reading = new Promise<ArrayBuffer>((_resolve, reject) => {
      fail = reject
    })
    const { result } = renderActions(() =>
      useDesignerPageActions({
        beginXmlReplacement,
        currentProcess: store.getState().editor.present.currentProcess,
        dispatch: store.dispatch,
        navigate: vi.fn(),
        graph: null,
        copyNodes: vi.fn(),
        pasteNodes: vi.fn(),
        selectedNodeId: null,
      })
    )
    try {
      act(() => result.current.actions.onImportXml())
      Object.defineProperty(input, 'files', { value: [{ arrayBuffer: () => reading }] })
      act(() => {
        input.dispatchEvent(new Event('change'))
      })
      act(() => load('new-document'))
      await act(async () => {
        fail(new Error('obsolete read failure'))
        await reading.catch(() => {})
      })
      expect(mocks.error).not.toHaveBeenCalled()
    } finally {
      click.mockRestore()
    }
  })

  it('does not import a late file read into a reloaded document with the same process id', async () => {
    let input!: HTMLInputElement
    const click = vi.spyOn(HTMLInputElement.prototype, 'click').mockImplementation(function (
      this: HTMLInputElement
    ) {
      input = this
    })
    let finish!: (bytes: ArrayBuffer) => void
    const reading = new Promise<ArrayBuffer>((resolve) => {
      finish = resolve
    })
    const { result } = renderActions(() =>
      useDesignerPageActions({
        beginXmlReplacement,
        currentProcess: store.getState().editor.present.currentProcess,
        operateBinding: store.getState().editor.present.operateBinding,
        dispatch: store.dispatch,
        navigate: vi.fn(),
        graph: null,
        copyNodes: vi.fn(),
        pasteNodes: vi.fn(),
        selectedNodeId: null,
      })
    )
    try {
      act(() => result.current.actions.onImportXml())
      Object.defineProperty(input, 'files', { value: [{ arrayBuffer: () => reading }] })
      act(() => {
        input.dispatchEvent(new Event('change'))
      })
      act(() => load('new-document'))
      await act(async () => {
        finish(new TextEncoder().encode('<bpm code="obsolete" name="Obsolete"/>').buffer)
        await reading
      })
      expect(store.getState().editor.present.currentProcess?.name).toBe('Draft')
      expect(store.getState().editor.present.isModified).toBe(false)
    } finally {
      click.mockRestore()
    }
  })

  it.each(['unchanged', 'canvas-edit', 'field-edit'] as const)(
    'only replaces the captured draft content after an asynchronous file read: %s',
    async (change) => {
      let input!: HTMLInputElement
      const click = vi.spyOn(HTMLInputElement.prototype, 'click').mockImplementation(function (
        this: HTMLInputElement
      ) {
        input = this
      })
      let finish!: (bytes: ArrayBuffer) => void
      const reading = new Promise<ArrayBuffer>((resolve) => {
        finish = resolve
      })
      const { result } = renderDeleteActions()
      try {
        act(() => result.current.actions.onImportXml())
        Object.defineProperty(input, 'files', { value: [{ arrayBuffer: () => reading }] })
        act(() => {
          input.dispatchEvent(new Event('change'))
        })
        if (change === 'canvas-edit') {
          await act(() => {
            store.dispatch(updateProcessInfo({ name: 'Newer unsaved edit' }))
          })
        }
        if (change === 'field-edit') {
          await act(() => {
            store.dispatch(
              setPendingFieldDraft({
                ownerId: 'save-result-field',
                documentRequestId: 'initial',
                pending: true,
              })
            )
          })
        }
        await act(async () => {
          finish(new TextEncoder().encode('<bpm code="imported" name="Imported"/>').buffer)
          await reading
        })
        const expectedName = {
          unchanged: 'Imported',
          'canvas-edit': 'Newer unsaved edit',
          'field-edit': 'Draft',
        }[change]
        expect(store.getState().editor.present.currentProcess?.name).toBe(expectedName)
        expect(store.getState().editor.present.isModified).toBe(change !== 'field-edit')
        if (change !== 'unchanged') {
          expect(mocks.success).not.toHaveBeenCalled()
          expect(mocks.warning).toHaveBeenCalledOnce()
        } else {
          expect(mocks.success).toHaveBeenCalledOnce()
          expect(mocks.warning).not.toHaveBeenCalled()
        }
      } finally {
        click.mockRestore()
      }
    }
  )

  it.each([
    ['switch', 'resolve'],
    ['switch', 'reject'],
    ['reload', 'resolve'],
    ['reload', 'reject'],
    ['unmount', 'resolve'],
    ['unmount', 'reject'],
  ] as const)('ignores an old save after %s: %s', async (change, outcome) => {
    let settle!: () => void
    mocks.update.mockReturnValue(
      new Promise((resolve, reject) => {
        settle = () =>
          outcome === 'resolve'
            ? resolve({
                revision: '00000000-0000-4000-8000-000000000002',
                updatedAt: '2026-09-07T00:00:00.000Z',
              })
            : reject(new Error('Obsolete save failure'))
      })
    )
    store.dispatch(updateProcessInfo({ name: 'Snapshot' }))
    const { result, rerender, unmount, navigate } = renderDeleteActions()
    let saving!: Promise<boolean>
    act(() => {
      saving = result.current.actions.onSave()
    })
    await waitFor(() => expect(mocks.update).toHaveBeenCalledOnce())

    if (change === 'unmount') {
      unmount()
    } else {
      act(() => (change === 'switch' ? loadNextDocument() : load('same-id-reload')))
      rerender()
    }
    const nextDocument = store.getState().editor.present.currentProcess
    let canLeave: boolean | undefined
    await act(async () => {
      settle()
      canLeave = await saving
    })

    expect(canLeave).toBe(false)
    expect(mocks.success).not.toHaveBeenCalled()
    expect(mocks.error).not.toHaveBeenCalled()
    expect(navigate).not.toHaveBeenCalled()
    if (change !== 'unmount') {
      expect(store.getState().editor.present.currentProcess).toBe(nextDocument)
    }
  })

  it('reports a persistence failure for an unfinished but serializable draft', async () => {
    mocks.update.mockRejectedValue(new Error('Storage is unavailable'))
    store.dispatch(
      addNode({
        id: 'unfinished',
        type: 'autoTask',
        position: { x: 0, y: 0 },
        properties: { action: { actionType: 'class' } },
      })
    )
    const { result } = renderDeleteActions()
    let canLeave: boolean | undefined

    await act(async () => {
      canLeave = await result.current.actions.onSave()
    })

    expect(canLeave).toBe(false)
    expect(mocks.update).toHaveBeenCalledOnce()
    expect(mocks.error).toHaveBeenCalledExactlyOnceWith(i18n.t('designer.save.failed'))
    expect(mocks.success).not.toHaveBeenCalled()
    expect(store.getState().editor.present).toMatchObject({
      isModified: true,
      error: 'Storage is unavailable',
      currentProcess: {
        nodes: [
          expect.objectContaining({
            id: 'unfinished',
            properties: { action: { actionType: 'class' } },
          }),
        ],
      },
    })
  })

  it('reports an active save failure and preserves unsaved changes', async () => {
    mocks.update.mockRejectedValue(new Error('Current save failure'))
    store.dispatch(updateProcessInfo({ name: 'Unsaved' }))
    const { result } = renderDeleteActions()
    let canLeave: boolean | undefined

    await act(async () => {
      canLeave = await result.current.actions.onSave()
    })

    expect(canLeave).toBe(false)
    expect(mocks.update).toHaveBeenCalledOnce()
    expect(mocks.error).toHaveBeenCalledOnce()
    expect(mocks.success).not.toHaveBeenCalled()
    expect(store.getState().editor.present.isModified).toBe(true)
    expect(store.getState().editor.present.currentProcess?.name).toBe('Unsaved')
  })

  it.each(['edit', 'field-edit', 'xml-edit', 'reload', 'unchanged'] as const)(
    'only permits leaving when the saved document is still clean: %s',
    async (change) => {
      let finish!: (value: unknown) => void
      mocks.update.mockReturnValue(
        new Promise((resolve) => {
          finish = resolve
        })
      )
      store.dispatch(updateProcessInfo({ name: 'Snapshot' }))
      const { result } = renderActions(() =>
        useDesignerPageActions({
          beginXmlReplacement,
          currentProcess: store.getState().editor.present.currentProcess,
          operateBinding: store.getState().editor.present.operateBinding,
          dispatch: store.dispatch,
          navigate: vi.fn(),
          graph: null,
          copyNodes: vi.fn(),
          pasteNodes: vi.fn(),
          selectedNodeId: null,
        })
      )
      let saving!: Promise<boolean>
      act(() => {
        saving = result.current.actions.onSave(() => change !== 'xml-edit')
      })
      await waitFor(() => expect(mocks.update).toHaveBeenCalledOnce())
      if (change === 'edit') store.dispatch(updateProcessInfo({ name: 'Newer unsaved edit' }))
      if (change === 'field-edit') {
        store.dispatch(
          setPendingFieldDraft({
            ownerId: 'save-result-field',
            documentRequestId: 'initial',
            pending: true,
          })
        )
      }
      if (change === 'reload') act(() => load('same-id-reload'))
      let canLeave: boolean | undefined
      await act(async () => {
        finish({
          revision: '00000000-0000-4000-8000-000000000002',
          updatedAt: '2026-09-07T00:00:00.000Z',
        })
        canLeave = await saving
      })
      expect(canLeave).toBe(change === 'unchanged')
      expect(mocks.success).toHaveBeenCalledTimes(change === 'unchanged' ? 1 : 0)
      if (change === 'edit' || change === 'field-edit' || change === 'xml-edit') {
        expect(mocks.warning).toHaveBeenCalledExactlyOnceWith(i18n.t('designer.save.newerEdits'))
      } else {
        expect(mocks.warning).not.toHaveBeenCalled()
      }
      if (change === 'edit') {
        expect(store.getState().editor.present.currentProcess?.name).toBe('Newer unsaved edit')
        expect(store.getState().editor.present.isModified).toBe(true)
      }
    }
  )
})
