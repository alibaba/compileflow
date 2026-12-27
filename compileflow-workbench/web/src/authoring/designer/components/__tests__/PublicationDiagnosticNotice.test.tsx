import type { Graph } from '@antv/x6'
import { act, fireEvent, screen, waitFor } from '@testing-library/react'
import { Provider } from 'react-redux'
import { MemoryRouter } from 'react-router-dom'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import i18n from '@/shared/i18n'
import { renderWithAntd as render } from '@/test/renderWithAntd'

import { loadOperateProcess } from '../../store/editorSlice'
import { selectNode, switchView } from '../../store/uiSlice'
import { PublicationDiagnosticNotice } from '../PublicationDiagnosticNotice'

const revision = '00000000-0000-4000-8000-000000000001'
const target = {
  processCode: 'order.review',
  revision,
  nodeId: 'review',
  problemCode: 'CF_COMPILE_002',
  fieldPath: 'action',
}

function load(snapshotRevision = revision, nodeId = 'review') {
  store.dispatch(loadOperateProcess.pending('diagnostic-document', target.processCode))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow: {
          id: target.processCode,
          code: target.processCode,
          name: 'Order review',
          type: 'TBBPM',
          nodes: [{ id: nodeId, type: 'autoTask', position: { x: 50, y: 50 }, properties: {} }],
          connections: [],
        },
        operateProcessCode: target.processCode,
        revision: snapshotRevision,
        warnings: [],
      },
      'diagnostic-document',
      target.processCode
    )
  )
  store.dispatch(UndoActionCreators.clearHistory())
  store.dispatch(selectNode(null))
  store.dispatch(switchView('visual'))
}

function mount(dirty = false, processCode = target.processCode) {
  const cell = { isNode: () => true }
  const graph = {
    getCellById: vi.fn(() => cell),
    getPlugin: vi.fn(),
    container: { clientWidth: 1000, clientHeight: 600 },
    zoom: vi.fn(() => 1),
    centerCell: vi.fn(),
  }
  const rendered = render(
    <Provider store={store}>
      <MemoryRouter
        initialEntries={[{ pathname: '/designer', state: { publicationDiagnostic: target } }]}
      >
        <PublicationDiagnosticNotice
          processCode={processCode}
          graph={graph as unknown as Graph}
          dirty={dirty}
        />
      </MemoryRouter>
    </Provider>
  )
  return { graph, cell, ...rendered }
}

describe('revision-fenced publication diagnostic notice', () => {
  beforeEach(async () => {
    load()
    await i18n.changeLanguage('en')
  })

  it('locates the exact node once and does not modify or save the definition', async () => {
    store.dispatch(switchView('xml'))
    const before = store.getState().editor.present.currentProcess
    const { graph, cell } = mount()
    await waitFor(() => expect(graph.centerCell).toHaveBeenCalledExactlyOnceWith(cell))
    expect(store.getState().ui.selectedNodeId).toBe('review')
    expect(store.getState().ui.rightPanelTab).toBe('properties')
    expect(store.getState().ui.viewMode).toBe('visual')
    expect(store.getState().editor.present.currentProcess).toBe(before)
    expect(store.getState().editor.present.isModified).toBe(false)
    await act(async () => {
      store.dispatch(selectNode(null))
    })
    expect(graph.centerCell).toHaveBeenCalledTimes(1)
    fireEvent.click(screen.getByRole('button', { name: 'Locate node' }))
    await waitFor(() => expect(graph.centerCell).toHaveBeenCalledTimes(2))
  })

  it('does not locate a same-named node in a newer revision', async () => {
    load('00000000-0000-4000-8000-000000000002')
    const { graph } = mount()
    expect(
      await screen.findByText(/The draft revision changed\. Validate the current flow/)
    ).toBeInTheDocument()
    expect(graph.centerCell).not.toHaveBeenCalled()
    expect(store.getState().ui.selectedNodeId).toBeNull()
    expect(screen.queryByRole('button', { name: 'Locate node' })).not.toBeInTheDocument()
  })

  it('does not discard pending edits or invent a missing node', async () => {
    const edited = mount(true)
    expect(
      await screen.findByText(/The draft has unsaved changes or is saving/)
    ).toBeInTheDocument()
    expect(edited.graph.centerCell).not.toHaveBeenCalled()
    edited.unmount()
    load(revision, 'different')
    const missing = mount()
    expect(await screen.findByText(/reported node is missing from this flow/)).toBeInTheDocument()
    expect(missing.graph.centerCell).not.toHaveBeenCalled()
  })

  it('ignores navigation state for a different process', () => {
    const { graph } = mount(false, 'another.flow')
    expect(screen.queryByText(/Publication diagnostic/)).not.toBeInTheDocument()
    expect(graph.centerCell).not.toHaveBeenCalled()
  })
})
