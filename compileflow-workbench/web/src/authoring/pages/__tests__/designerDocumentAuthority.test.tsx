import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { App } from 'antd'
import { Provider } from 'react-redux'
import { createMemoryRouter, RouterProvider } from 'react-router-dom'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import {
  addNode,
  loadOperateProcess,
  loadProcess,
  setProcessConflict,
  updateProcessInfo,
} from '@/authoring/designer/store/editorSlice'
import {
  selectHasPendingFieldDrafts,
  setRightPanelTab,
  switchView,
} from '@/authoring/designer/store/uiSlice'
import * as designerValidation from '@/authoring/designer/validation/designerProcessValidation'
import i18n from '@/shared/i18n'
import { renderWithAntd as render } from '@/test/renderWithAntd'

import UnifiedDesigner from '../UnifiedDesigner'

const mocks = vi.hoisted(() => ({
  status: 'ready' as 'ready' | 'loading' | 'error',
  autoSave: vi.fn(() => ({ autoSavePending: false })),
  update: vi.fn(),
  createLocal: vi.fn(),
  getSnapshots: vi.fn(),
}))
vi.mock('../../hooks/useProcessInitialization', () => ({
  useProcessInitialization: () => ({
    status: mocks.status,
    errorMessage: 'Unable to open the requested document',
    exitRoute: '/outside',
    retry: vi.fn(),
  }),
}))
vi.mock('../../designer/components/BpmnDesigner', () => ({ default: () => null }))
vi.mock('../../designer/components/TbbpmDesigner', () => ({ default: () => null }))
vi.mock('../../designer/components/DesignerStatusBar', () => ({ default: () => null }))
vi.mock('../../designer/components/DesignerHeader', () => ({
  default: ({
    currentProcess,
    onNameDraftChange,
    onShowXmlEditor,
    onSave,
    onDuplicate,
    onImportXml,
    onShowLocalSnapshots,
    onValidate,
    onDebug,
  }: {
    currentProcess: { name: string }
    onNameDraftChange: (pending: boolean) => void
    onShowXmlEditor: () => void
    onSave: () => void
    onDuplicate: () => void
    onImportXml: () => void
    onShowLocalSnapshots: () => void
    onValidate: () => void
    onDebug: () => void
  }) => (
    <>
      <button onClick={onShowXmlEditor}>Open XML editor</button>
      <button onClick={onSave}>Save document</button>
      <button onClick={onDuplicate}>Duplicate document</button>
      <button onClick={onImportXml}>Import XML</button>
      <button onClick={onShowLocalSnapshots}>Open local snapshots</button>
      <button onClick={onValidate}>Validate document</button>
      <button onClick={onDebug}>Debug document</button>
      <input
        aria-label="Pending property"
        defaultValue={currentProcess.name}
        onChange={(event) => onNameDraftChange(event.currentTarget.value !== currentProcess.name)}
        onBlur={(event) => {
          store.dispatch(updateProcessInfo({ name: event.currentTarget.value }))
          onNameDraftChange(false)
        }}
      />
    </>
  ),
}))
vi.mock('../../designer/hooks/useAutoSave', () => ({ useAutoSave: mocks.autoSave }))
vi.mock('../../designer/hooks/useClipboard', () => ({
  useClipboard: () => ({ copyNodes: vi.fn(), pasteNodes: vi.fn() }),
}))
vi.mock('@/shared/components/LazyMonacoEditor', () => ({
  preloadMonacoEditor: vi.fn(),
  MonacoEditor: ({ value, onChange }: { value: string; onChange: (value: string) => void }) => (
    <textarea aria-label="XML" value={value} onChange={(event) => onChange(event.target.value)} />
  ),
}))
vi.mock('../../designer/api/processStorage', () => ({
  processStorage: {
    suggestAvailableProcessName: vi.fn(async (name: string) => name),
    createProcess: mocks.createLocal,
    getProcessSnapshots: mocks.getSnapshots,
  },
}))
vi.mock('@/shared/api/processes', () => ({
  getProcessByCode: vi.fn(),
  updateProcess: mocks.update,
}))

function load(requestId: string) {
  store.dispatch(loadOperateProcess.pending(requestId, 'draft'))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow: {
          id: 'draft',
          code: 'draft',
          name: 'Draft',
          type: 'TBBPM',
          nodes: [],
          connections: [],
        },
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

function loadLocalDocument() {
  const flow = store.getState().editor.present.currentProcess!
  store.dispatch(loadProcess.pending('local', 'draft'))
  store.dispatch(
    loadProcess.fulfilled(
      { flow, revision: '00000000-0000-4000-8000-000000000001', warnings: [] },
      'local',
      'draft'
    )
  )
}

function renderDesigner(
  initialEntry = '/designer?source=operateProcessCode&processCode=draft&modelType=tbbpm'
) {
  const router = createMemoryRouter(
    [
      { path: '/designer', element: <UnifiedDesigner /> },
      { path: '*', element: <div>Outside designer</div> },
    ],
    {
      initialEntries: [initialEntry],
    }
  )
  render(
    <Provider store={store}>
      <App>
        <RouterProvider router={router} />
      </App>
    </Provider>
  )
  return router
}

function applyProtectedDraft(draft: string) {
  expect(screen.getByLabelText('XML')).toHaveValue(draft)
  expect(store.getState().editor.present.currentProcess?.nodes).toEqual([])
  const apply = screen.getByRole('button', { name: i18n.t('designer.xmlEditor.apply') })
  expect(apply).toBeEnabled()
  fireEvent.click(apply)
  expect(apply).toBeDisabled()
  expect(store.getState().editor.present.currentProcess?.nodes.map((node) => node.id)).toEqual([
    'pending-start',
  ])
  return (screen.getByLabelText('XML') as HTMLTextAreaElement).value
}

function checkOriginalAfterReplacement(original: string, replaced: boolean) {
  if (replaced)
    act(() => {
      store.dispatch(UndoActionCreators.undo())
    })
  expect(screen.getByLabelText('XML')).toHaveValue(original)
  expect(store.getState().editor.present.currentProcess?.nodes.map((node) => node.id)).toEqual([
    'pending-start',
  ])
}

describe('designer document authority', () => {
  beforeEach(async () => {
    vi.clearAllMocks()
    mocks.status = 'ready'
    mocks.getSnapshots.mockResolvedValue([])
    mocks.createLocal.mockResolvedValue({ revision: '00000000-0000-4000-8000-000000000003' })
    mocks.update.mockResolvedValue({
      revision: '00000000-0000-4000-8000-000000000002',
      updatedAt: '2026-11-09T00:00:00.000Z',
    })
    load('initial')
    store.dispatch(switchView('visual'))
    store.dispatch(setRightPanelTab('none'))
    await i18n.changeLanguage('en')
  })

  afterEach(() => {
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
  })

  it('blocks an unavailable conflict backup and exports unapplied XML edits verbatim', async () => {
    const createObjectUrl = vi.fn<typeof URL.createObjectURL>(() => 'blob:conflict-edits')
    const revokeObjectUrl = vi.fn<typeof URL.revokeObjectURL>()
    vi.stubGlobal(
      'URL',
      class extends URL {
        static createObjectURL = createObjectUrl
        static revokeObjectURL = revokeObjectUrl
      }
    )
    const download = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    store.dispatch(
      addNode({
        id: 'unfinished-wait',
        type: 'waitTask',
        parentId: 'missing-container',
        position: { x: 0, y: 0 },
        properties: {},
      })
    )
    store.dispatch(
      setProcessConflict({
        documentRequestId: store.getState().editor.present.documentRequestId,
        conflict: {
          source: 'remote',
          code: 'CONFLICT',
          status: 409,
          currentRevision: 'different',
          reason: 'changed',
        },
      })
    )
    renderDesigner()

    expect(screen.getByText(i18n.t('designer.save.incomplete'))).toBeVisible()
    const exportEdits = screen.getByRole('button', { name: i18n.t('designer.conflict.export') })
    expect(exportEdits).toBeDisabled()
    fireEvent.click(exportEdits)
    expect(createObjectUrl).not.toHaveBeenCalled()
    expect(download).not.toHaveBeenCalled()

    fireEvent.click(screen.getByTestId('designer-tab-xml'))
    const draft = '<bpm code="draft"><!-- unfinished XML edit'
    fireEvent.change(screen.getByLabelText('XML'), { target: { value: draft } })
    expect(exportEdits).not.toBeDisabled()
    fireEvent.click(exportEdits)

    expect(createObjectUrl).toHaveBeenCalledOnce()
    const blob = createObjectUrl.mock.calls[0]?.[0]
    expect(blob).toBeInstanceOf(Blob)
    let exported: string | undefined
    await act(async () => {
      exported = await new Promise<string>((resolve, reject) => {
        const reader = new FileReader()
        reader.onload = () => resolve(String(reader.result))
        reader.onerror = () => reject(reader.error)
        reader.readAsText(blob as Blob)
      })
    })
    expect(exported).toBe(draft)
    expect(download).toHaveBeenCalledOnce()
    expect(revokeObjectUrl).toHaveBeenCalledWith('blob:conflict-edits')
    expect(mocks.update).not.toHaveBeenCalled()
    expect(store.getState().editor.present.currentProcess?.nodes[0]?.id).toBe('unfinished-wait')

    fireEvent.change(screen.getByLabelText('XML'), { target: { value: '   ' } })
    expect(exportEdits).toBeDisabled()
    fireEvent.click(exportEdits)
    expect(createObjectUrl).toHaveBeenCalledOnce()
  })

  it('saves and exports an unfinished visual draft without inventing node configuration', async () => {
    const createObjectUrl = vi.fn<typeof URL.createObjectURL>(() => 'blob:unfinished-draft')
    const revokeObjectUrl = vi.fn<typeof URL.revokeObjectURL>()
    vi.stubGlobal(
      'URL',
      class extends URL {
        static createObjectURL = createObjectUrl
        static revokeObjectURL = revokeObjectUrl
      }
    )
    const download = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => {})
    store.dispatch(
      addNode({
        id: 'unfinished-wait',
        type: 'waitTask',
        position: { x: 0, y: 0 },
        properties: {},
      })
    )
    renderDesigner()

    fireEvent.click(screen.getByRole('button', { name: 'Save document' }))
    await waitFor(() => expect(mocks.update).toHaveBeenCalledOnce())
    const savedXml = mocks.update.mock.calls[0]?.[1].xml as string
    expect(savedXml).toContain('id="unfinished-wait"')
    expect(savedXml).not.toContain(' event=')
    expect(store.getState().editor.present.isModified).toBe(false)

    act(() => {
      store.dispatch(
        setProcessConflict({
          documentRequestId: store.getState().editor.present.documentRequestId,
          conflict: {
            source: 'remote',
            code: 'CONFLICT',
            status: 409,
            currentRevision: 'different',
            reason: 'changed',
          },
        })
      )
    })
    const exportEdits = screen.getByRole('button', { name: i18n.t('designer.conflict.export') })
    expect(exportEdits).not.toBeDisabled()
    fireEvent.click(exportEdits)

    expect(createObjectUrl).toHaveBeenCalledOnce()
    const blob = createObjectUrl.mock.calls[0]?.[0]
    let exported: string | undefined
    await act(async () => {
      exported = await new Promise<string>((resolve, reject) => {
        const reader = new FileReader()
        reader.onload = () => resolve(String(reader.result))
        reader.onerror = () => reject(reader.error)
        reader.readAsText(blob as Blob)
      })
    })
    expect(exported).toBe(savedXml)
    expect(download).toHaveBeenCalledOnce()
    expect(revokeObjectUrl).toHaveBeenCalledWith('blob:unfinished-draft')
  })

  it('opens the existing XML view from the header and retains its unapplied draft', async () => {
    renderDesigner()
    fireEvent.click(screen.getByTestId('designer-tab-xml'))
    const draft = '<bpm code="draft" name="Draft"><start id="draft-start"/></bpm>'
    fireEvent.change(screen.getByLabelText('XML'), { target: { value: draft } })
    fireEvent.click(screen.getByTestId('designer-tab-visual'))
    fireEvent.click(screen.getByRole('button', { name: 'Open XML editor' }))

    expect(store.getState().ui.viewMode).toBe('xml')
    expect(screen.getAllByLabelText('XML')).toHaveLength(1)
    expect(screen.getByLabelText('XML')).toHaveValue(draft)
    fireEvent.click(screen.getByRole('button', { name: 'Save document' }))

    await waitFor(() => expect(mocks.update).toHaveBeenCalledOnce())
    expect(store.getState().editor.present.currentProcess?.nodes.map((node) => node.id)).toEqual([
      'draft-start',
    ])
    expect(mocks.update.mock.calls[0]?.[1].xml).toContain('id="draft-start"')
    expect(store.getState().editor.present.isModified).toBe(false)
  })

  it.each(['Validate document', 'Debug document'])(
    'retains invalid XML and blocks %s instead of using the old canvas',
    (command) => {
      const validate = vi.spyOn(designerValidation, 'validateDesignerProcess')
      renderDesigner()
      fireEvent.click(screen.getByTestId('designer-tab-xml'))
      fireEvent.change(screen.getByLabelText('XML'), { target: { value: '<unfinished' } })

      fireEvent.click(screen.getByRole('button', { name: command }))

      expect(validate).not.toHaveBeenCalled()
      expect(screen.getByLabelText('XML')).toHaveValue('<unfinished')
      expect(screen.getByText(i18n.t('designer.xmlEditor.parseError'))).toBeInTheDocument()
      expect(store.getState().ui.viewMode).toBe('xml')
      expect(store.getState().ui.rightPanelTab).toBe('none')
      expect(store.getState().editor.present.currentProcess?.nodes).toEqual([])
    }
  )

  it.each([
    ['Validate document', 'validation'],
    ['Debug document', 'debug'],
  ] as const)('applies XML before %s and reveals the requested panel', (command, tab) => {
    const validate = vi.spyOn(designerValidation, 'validateDesignerProcess')
    renderDesigner()
    fireEvent.click(screen.getByTestId('designer-tab-xml'))
    fireEvent.change(screen.getByLabelText('XML'), {
      target: { value: '<bpm code="draft"><start id="current-xml-start"/></bpm>' },
    })

    fireEvent.click(screen.getByRole('button', { name: command }))

    const process = store.getState().editor.present.currentProcess
    expect(process?.nodes.map((node) => node.id)).toEqual(['current-xml-start'])
    if (tab === 'validation') expect(validate).toHaveBeenCalledWith(process)
    expect(store.getState().ui.viewMode).toBe('split')
    expect(store.getState().ui.rightPanelTab).toBe(tab)
    expect(document.querySelector('.unified-designer-canvas-pane')).toHaveAttribute(
      'aria-hidden',
      'false'
    )
  })

  it('saves the latest XML using Cmd+S while its editor has focus', async () => {
    renderDesigner()
    fireEvent.click(screen.getByTestId('designer-tab-xml'))
    const editor = screen.getByLabelText('XML')
    fireEvent.change(editor, {
      target: { value: '<bpm code="draft"><start id="keyboard-saved"/></bpm>' },
    })
    editor.focus()

    fireEvent.keyDown(editor, { key: 's', metaKey: true })

    await waitFor(() => expect(mocks.update).toHaveBeenCalledOnce())
    expect(mocks.update.mock.calls[0]?.[1].xml).toContain('id="keyboard-saved"')
    expect(store.getState().editor.present.isModified).toBe(false)
  })

  it('protects a focused field buffer before commit and pauses automatic saving', () => {
    renderDesigner()
    const input = screen.getByLabelText('Pending property')
    input.focus()
    fireEvent.change(input, { target: { value: 'Pending name' } })

    expect(store.getState().editor.present.isModified).toBe(false)
    expect(store.getState().editor.present.currentProcess?.name).toBe('Draft')
    expect(store.getState().editor.past).toHaveLength(0)
    expect(selectHasPendingFieldDrafts(store.getState())).toBe(true)
    expect(mocks.autoSave).toHaveBeenLastCalledWith(expect.objectContaining({ canSave: false }))
    const leaving = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(leaving)
    expect(leaving.defaultPrevented).toBe(true)
  })

  it('blocks navigation initiated without blurring a pending field', async () => {
    const router = renderDesigner()
    const input = screen.getByLabelText('Pending property')
    input.focus()
    fireEvent.change(input, { target: { value: 'Pending name' } })
    await act(async () => {
      await router.navigate('/outside')
    })
    expect(router.state.location.pathname).toBe('/designer')
    expect([...router.state.blockers.values()][0]?.state).toBe('blocked')
    expect(await screen.findByRole('dialog')).toHaveTextContent(
      i18n.t('designer.actions.unsavedLeaveTitle')
    )
  })

  it('releases the field guard when the author restores the unchanged value', () => {
    renderDesigner()
    const input = screen.getByLabelText('Pending property')
    fireEvent.change(input, { target: { value: 'Pending name' } })
    fireEvent.change(input, { target: { value: 'Draft' } })

    expect(selectHasPendingFieldDrafts(store.getState())).toBe(false)
    expect(store.getState().editor.present.isModified).toBe(false)
    expect(mocks.autoSave).toHaveBeenLastCalledWith(expect.objectContaining({ canSave: true }))
    const leaving = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(leaving)
    expect(leaving.defaultPrevented).toBe(false)
  })

  it('releases an old pending field when the same process opens as a fresh document', () => {
    renderDesigner()
    fireEvent.change(screen.getByLabelText('Pending property'), {
      target: { value: 'Obsolete name' },
    })
    expect(selectHasPendingFieldDrafts(store.getState())).toBe(true)
    act(() => load('replacement-document'))

    expect(screen.getByLabelText('Pending property')).toHaveValue('Draft')
    expect(selectHasPendingFieldDrafts(store.getState())).toBe(false)
    expect(store.getState().ui.pendingFieldDrafts).toEqual({})
    const leaving = new Event('beforeunload', { cancelable: true })
    window.dispatchEvent(leaving)
    expect(leaving.defaultPrevented).toBe(false)
  })

  it('commits a focused property before keyboard save and restores its focus', async () => {
    renderDesigner()
    const input = screen.getByLabelText('Pending property')
    input.focus()
    fireEvent.change(input, { target: { value: 'Committed by keyboard' } })
    expect(store.getState().editor.present.currentProcess?.name).toBe('Draft')

    fireEvent.keyDown(input, { key: 's', ctrlKey: true })

    await waitFor(() => expect(mocks.update).toHaveBeenCalledOnce())
    expect(mocks.update.mock.calls[0]?.[1].xml).toContain('name="Committed by keyboard"')
    expect(store.getState().editor.present.currentProcess?.name).toBe('Committed by keyboard')
    expect(selectHasPendingFieldDrafts(store.getState())).toBe(false)
    expect(store.getState().editor.present.isModified).toBe(false)
    expect(document.activeElement).toBe(input)
  })

  it('detects the XML conflict created by committing a focused property before save', () => {
    renderDesigner()
    fireEvent.click(screen.getByTestId('designer-tab-split'))
    const draft = '<bpm code="draft"><start id="unapplied"/></bpm>'
    fireEvent.change(screen.getByLabelText('XML'), { target: { value: draft } })
    const input = screen.getByLabelText('Pending property')
    input.focus()
    fireEvent.change(input, { target: { value: 'New canvas name' } })

    fireEvent.keyDown(input, { key: 's', ctrlKey: true })

    expect(mocks.update).not.toHaveBeenCalled()
    expect(store.getState().editor.present.currentProcess?.name).toBe('New canvas name')
    expect(store.getState().editor.present.currentProcess?.nodes).toEqual([])
    expect(screen.getByLabelText('XML')).toHaveValue(draft)
    expect(screen.getByText(i18n.t('designer.xmlEditor.conflictTitle'))).toBeInTheDocument()
  })

  it('copies unapplied XML into a duplicated local document', async () => {
    loadLocalDocument()
    renderDesigner('/designer?source=workspaceProcess&processId=draft&modelType=tbbpm')
    fireEvent.click(screen.getByTestId('designer-tab-xml'))
    const draft = '<bpm code="draft" name="Draft"><start id="pending-start"/></bpm>'
    fireEvent.change(screen.getByLabelText('XML'), { target: { value: draft } })

    fireEvent.click(screen.getByRole('button', { name: 'Duplicate document' }))

    await waitFor(() => expect(mocks.createLocal).toHaveBeenCalledOnce())
    expect(mocks.createLocal.mock.calls[0]?.[0].definition).toContain('id="pending-start"')
    expect(mocks.createLocal.mock.calls[0]?.[0].name).toBe('Draft (copy)')
    expect(store.getState().editor.present.operateBinding).toBeNull()
    expect(store.getState().editor.present.currentProcess?.nodes.map((node) => node.id)).toEqual([
      'pending-start',
    ])
  })

  it('retains invalid XML instead of duplicating the stale model', async () => {
    loadLocalDocument()
    const documentId = store.getState().editor.present.documentRequestId
    renderDesigner('/designer?source=workspaceProcess&processId=draft&modelType=tbbpm')
    fireEvent.click(screen.getByTestId('designer-tab-xml'))
    fireEvent.change(screen.getByLabelText('XML'), { target: { value: '<unfinished' } })

    await act(async () => {
      fireEvent.click(screen.getByRole('button', { name: 'Duplicate document' }))
      await Promise.resolve()
    })

    expect(mocks.createLocal).not.toHaveBeenCalled()
    expect(screen.getByLabelText('XML')).toHaveValue('<unfinished')
    expect(store.getState().editor.present.currentProcess?.id).toBe('draft')
    expect(store.getState().editor.present.documentRequestId).toBe(documentId)
  })

  it('retains invalid XML and blocks both Apply and Save without a second editor', async () => {
    renderDesigner()
    fireEvent.click(screen.getByTestId('designer-tab-xml'))
    fireEvent.change(screen.getByLabelText('XML'), { target: { value: '<invalid' } })
    fireEvent.click(screen.getByRole('button', { name: i18n.t('designer.xmlEditor.apply') }))
    fireEvent.click(screen.getByRole('button', { name: 'Save document' }))

    await waitFor(() => expect(screen.getByLabelText('XML')).toHaveValue('<invalid'))
    expect(screen.getByText(i18n.t('designer.xmlEditor.parseError'))).toBeInTheDocument()
    expect(store.getState().editor.present.currentProcess?.nodes).toEqual([])
    expect(mocks.update).not.toHaveBeenCalled()
  })

  it.each([true, false])(
    'keeps XML and canvas aligned after importing a valid=%s document',
    async (valid) => {
      renderDesigner()
      fireEvent.click(screen.getByTestId('designer-tab-xml'))
      const draft = '<bpm code="draft"><start id="pending-start"/></bpm>'
      fireEvent.change(screen.getByLabelText('XML'), { target: { value: draft } })
      const imported = valid
        ? '<bpm code="imported"><start id="imported-start"/></bpm>'
        : '<unfinished'
      const read = vi.fn(async () => new TextEncoder().encode(imported).buffer)
      vi.spyOn(HTMLInputElement.prototype, 'click').mockImplementation(function (
        this: HTMLInputElement
      ) {
        fireEvent.change(this, { target: { files: [{ arrayBuffer: read }] } })
      })
      const importXml = screen.getByRole('button', { name: 'Import XML' })
      fireEvent.click(importXml)
      expect(read).not.toHaveBeenCalled()
      const original = applyProtectedDraft(draft)
      await act(async () => {
        fireEvent.click(importXml)
        await Promise.resolve()
      })
      expect(read).toHaveBeenCalledOnce()

      if (valid) {
        expect(
          store.getState().editor.present.currentProcess?.nodes.map((node) => node.id)
        ).toEqual(['imported-start'])
        expect((screen.getByLabelText('XML') as HTMLTextAreaElement).value).toContain(
          'imported-start'
        )
        expect((screen.getByLabelText('XML') as HTMLTextAreaElement).value).not.toContain(
          'pending-start'
        )
      } else {
        expect(await screen.findByText(/^Import failed:/)).toBeInTheDocument()
      }
      checkOriginalAfterReplacement(original, valid)
    }
  )

  it.each(['edit', 'apply', 'edit-and-apply'] as const)(
    'ignores import completion after %s while reading the file',
    async (change) => {
      renderDesigner()
      fireEvent.click(screen.getByTestId('designer-tab-xml'))
      let finishRead!: (bytes: ArrayBuffer) => void
      const reading = new Promise<ArrayBuffer>((resolve) => {
        finishRead = resolve
      })
      const read = vi.fn(() => reading)
      vi.spyOn(HTMLInputElement.prototype, 'click').mockImplementation(function (
        this: HTMLInputElement
      ) {
        fireEvent.change(this, { target: { files: [{ arrayBuffer: read }] } })
      })
      fireEvent.click(screen.getByRole('button', { name: 'Import XML' }))
      expect(read).toHaveBeenCalledOnce()
      fireEvent.change(screen.getByLabelText('XML'), {
        target: { value: '<bpm code="draft"><start id="pending-start"/></bpm>' },
      })
      const newerDraft = '<bpm code="draft"><start id="newer-start"/></bpm>'
      const applies = change !== 'edit'
      const expectedNode = change === 'apply' ? 'pending-start' : 'newer-start'
      if (change !== 'apply')
        fireEvent.change(screen.getByLabelText('XML'), { target: { value: newerDraft } })
      if (applies)
        fireEvent.click(screen.getByRole('button', { name: i18n.t('designer.xmlEditor.apply') }))
      await act(async () => {
        finishRead(
          new TextEncoder().encode('<bpm code="imported"><start id="imported-start"/></bpm>').buffer
        )
        await reading
      })

      expect(store.getState().editor.present.currentProcess?.nodes.map((node) => node.id)).toEqual(
        applies ? [expectedNode] : []
      )
      expect((screen.getByLabelText('XML') as HTMLTextAreaElement).value).toContain(expectedNode)
      expect((screen.getByLabelText('XML') as HTMLTextAreaElement).value).not.toContain(
        'imported-start'
      )
      expect(
        screen
          .getByRole('button', { name: i18n.t('designer.xmlEditor.apply') })
          .hasAttribute('disabled')
      ).toBe(applies)
    }
  )

  it.each([true, false])(
    'keeps XML and canvas aligned after restoring a valid=%s snapshot',
    async (valid) => {
      loadLocalDocument()
      mocks.getSnapshots.mockResolvedValue([
        {
          id: 'snapshot',
          processId: 'draft',
          createdAt: 1,
          definition: valid
            ? '<bpm code="draft"><start id="restored-start"/></bpm>'
            : '<unfinished',
        },
      ])
      renderDesigner('/designer?source=workspaceProcess&processId=draft&modelType=tbbpm')
      fireEvent.click(screen.getByTestId('designer-tab-xml'))
      const draft = '<bpm code="draft"><start id="pending-start"/></bpm>'
      fireEvent.change(screen.getByLabelText('XML'), { target: { value: draft } })
      const restore = async () => {
        fireEvent.click(screen.getByRole('button', { name: 'Open local snapshots' }))
        fireEvent.click(
          await screen.findByRole('button', {
            name: i18n.t('designer.localSnapshots.restore'),
          })
        )
      }
      await restore()
      await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
      const original = applyProtectedDraft(draft)
      await restore()

      if (valid) {
        expect(
          store.getState().editor.present.currentProcess?.nodes.map((node) => node.id)
        ).toEqual(['restored-start'])
        expect((screen.getByLabelText('XML') as HTMLTextAreaElement).value).toContain(
          'restored-start'
        )
        expect((screen.getByLabelText('XML') as HTMLTextAreaElement).value).not.toContain(
          'pending-start'
        )
      } else {
        expect(await screen.findByText(/^Restore failed:/)).toBeInTheDocument()
      }
      checkOriginalAfterReplacement(original, valid)
    }
  )

  it('clears the XML draft when the same process id is loaded as a new document', () => {
    renderDesigner()
    fireEvent.click(screen.getByTestId('designer-tab-xml'))
    fireEvent.change(screen.getByLabelText('XML'), {
      target: { value: '<bpm code="draft"><start id="obsolete"/></bpm>' },
    })
    act(() => load('replacement'))

    expect((screen.getByLabelText('XML') as HTMLTextAreaElement).value).not.toContain('obsolete')
    expect(screen.getByRole('button', { name: i18n.t('designer.xmlEditor.apply') })).toBeDisabled()
    expect(store.getState().editor.present.currentProcess?.nodes).toEqual([])
  })

  it.each(['loading', 'error'] as const)(
    'keeps the leave confirmation visible while initialization is %s',
    async (status) => {
      const router = renderDesigner()
      mocks.status = status
      await act(() => store.dispatch(updateProcessInfo({ name: 'Retained unsaved document' })))
      await act(async () => {
        await router.navigate('/outside')
      })

      const dialog = await screen.findByRole('dialog')
      const cancel = within(dialog).getByRole('button', { name: i18n.t('common.cancel') })
      await waitFor(() => expect(cancel).not.toBeDisabled())
      fireEvent.click(cancel)
      await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
      expect(router.state.location.pathname).toBe('/designer')
      await act(async () => {
        await router.navigate('/outside')
      })
      const leave = await screen.findByRole('button', {
        name: i18n.t('designer.actions.leaveWithoutSaving'),
      })
      await waitFor(() => expect(leave).not.toBeDisabled())
      fireEvent.click(leave)
      await screen.findByText('Outside designer')
      expect(mocks.update).not.toHaveBeenCalled()
    }
  )

  it.each(['loading', 'error'] as const)(
    'does not autosave or keyboard-save a retained document while initialization is %s',
    async (status) => {
      renderDesigner()
      mocks.status = status
      await act(() => store.dispatch(updateProcessInfo({ name: 'Retained unsaved document' })))

      expect(mocks.autoSave).toHaveBeenLastCalledWith(expect.objectContaining({ canSave: false }))
      await act(async () => {
        fireEvent.keyDown(window, { key: 's', ctrlKey: true })
        await Promise.resolve()
      })
      expect(mocks.update).not.toHaveBeenCalled()
      expect(store.getState().editor.present.isModified).toBe(true)
    }
  )
})
