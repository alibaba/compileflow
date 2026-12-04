import { act, fireEvent, screen, waitFor } from '@testing-library/react'
import { App } from 'antd'
import { Provider } from 'react-redux'
import { createMemoryRouter, RouterProvider, useNavigate } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { useAppSelector } from '@/app/hooks'
import { store } from '@/app/store'
import { generateProcessXml } from '@/authoring/designer/serialization/flowXml'
import {
  loadOperateProcess,
  replaceImportedProcess,
  saveProcess,
  updateProcessInfo,
} from '@/authoring/designer/store/editorSlice'
import type { UnifiedProcessDefinition } from '@/authoring/designer/types/flowDefinition'
import { ROUTES } from '@/shared/navigation/routes'
import { renderWithAntd } from '@/test/renderWithAntd'

import { useDesignerPageActions } from '../useDesignerPageActions'
import { useUnsavedChangesGuard } from '../useUnsavedChangesGuard'
import { useXmlDraft } from '../useXmlDraft'

const mocks = vi.hoisted(() => ({ remove: vi.fn(), update: vi.fn() }))
vi.mock('@/shared/api/processes', () => ({
  deleteProcess: mocks.remove,
  updateProcess: mocks.update,
  getProcessByCode: vi.fn(),
}))
vi.mock('@/authoring/designer/canvas/canvasExport', () => ({ exportBoth: vi.fn() }))

const flow: UnifiedProcessDefinition = {
  id: 'operate:draft',
  code: 'draft',
  name: 'Draft',
  type: 'TBBPM',
  nodes: [],
  connections: [],
}

function Editor() {
  const editor = useAppSelector((state) => state.editor.present)
  const xmlDraft = useXmlDraft({
    sourceXml: editor.currentProcess ? generateProcessXml(editor.currentProcess) : '',
    documentId: editor.documentRequestId,
    onApply: (xml) => {
      store.dispatch(
        replaceImportedProcess({ xml, type: 'TBBPM', documentRequestId: editor.documentRequestId })
      )
    },
  })
  const { actions } = useDesignerPageActions({
    beginXmlReplacement: xmlDraft.beginReplacement,
    currentProcess: editor.currentProcess,
    operateBinding: editor.operateBinding,
    dispatch: store.dispatch,
    navigate: useNavigate(),
    graph: null,
    copyNodes: vi.fn(),
    pasteNodes: vi.fn(),
    selectedNodeId: null,
  })
  const { dialog } = useUnsavedChangesGuard(editor.isModified || xmlDraft.isDirty, () =>
    xmlDraft.save(actions.onSave)
  )
  return (
    <>
      <textarea
        aria-label="XML draft"
        value={xmlDraft.draft}
        onChange={(event) => xmlDraft.handleChange(event.target.value)}
      />
      <button onClick={() => void actions.onDelete()}>Delete draft</button>
      {dialog}
    </>
  )
}

function renderEditor() {
  const router = createMemoryRouter(
    [
      { path: '/editor', element: <Editor /> },
      { path: ROUTES.OPERATE_PROCESSES, element: <p>Process list</p> },
    ],
    { initialEntries: ['/editor'] }
  )
  renderWithAntd(
    <App>
      <Provider store={store}>
        <RouterProvider router={router} />
      </Provider>
    </App>
  )
  return router
}

describe('confirmed remote draft deletion', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    store.dispatch(loadOperateProcess.pending('initial', 'draft'))
    store.dispatch(
      loadOperateProcess.fulfilled(
        {
          flow,
          operateProcessCode: 'draft',
          revision: '00000000-0000-4000-8000-000000000001',
          warnings: [],
        },
        'initial',
        'draft'
      )
    )
  })

  it.each(['canvas', 'xml'] as const)(
    'retires the deleted document and leaves without asking to save its %s edits',
    async (edited) => {
      mocks.remove.mockResolvedValue(undefined)
      if (edited === 'canvas') store.dispatch(updateProcessInfo({ name: 'Unsaved edit' }))
      const router = renderEditor()
      if (edited === 'xml') {
        fireEvent.change(screen.getByRole('textbox', { name: 'XML draft' }), {
          target: { value: '<bpm code="draft" name="Unsaved XML" />' },
        })
      }

      fireEvent.click(screen.getByRole('button', { name: 'Delete draft' }))

      await waitFor(() => expect(router.state.location.pathname).toBe(ROUTES.OPERATE_PROCESSES))
      expect(store.getState().editor.present).toMatchObject({
        currentProcess: null,
        operateBinding: null,
        isModified: false,
        isLoading: false,
      })
      expect(store.getState().editor.past).toHaveLength(0)
      expect(mocks.update).not.toHaveBeenCalled()
    }
  )

  it('prevents a save from racing the pending deletion and preserves edits when deletion fails', async () => {
    store.dispatch(updateProcessInfo({ name: 'Unsaved edit' }))
    let rejectDelete!: (error: Error) => void
    mocks.remove.mockReturnValue(
      new Promise<void>((_resolve, reject) => {
        rejectDelete = reject
      })
    )
    const router = renderEditor()
    fireEvent.click(screen.getByRole('button', { name: 'Delete draft' }))
    await waitFor(() => expect(mocks.remove).toHaveBeenCalledOnce())
    expect(store.getState().editor.present.isLoading).toBe(true)

    await act(async () => {
      await store.dispatch(saveProcess())
    })
    expect(mocks.update).not.toHaveBeenCalled()

    await act(async () => rejectDelete(new Error('Delete failed')))
    await waitFor(() => expect(store.getState().editor.present.isLoading).toBe(false))
    expect(router.state.location.pathname).toBe('/editor')
    expect(store.getState().editor.present.currentProcess?.name).toBe('Unsaved edit')
    expect(store.getState().editor.present.isModified).toBe(true)
  })
})
