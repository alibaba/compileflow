import { Edge, Node } from '@antv/x6'
import { cleanup, fireEvent, screen } from '@testing-library/react'
import { App } from 'antd'
import { Provider } from 'react-redux'
import { afterEach, expect, test, vi } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'
import type { TbbpmConnection, TbbpmNode } from '@/shared/processes/types/tbbpm'
import { renderWithAntd } from '@/test/renderWithAntd'

import { DesignerProvider } from '../../../context'
import { DESIGNER_CLIPBOARD_KEY, parseClipboardData } from '../../../hooks/clipboardData'
import { clearDesignerClipboard } from '../../../hooks/clipboardStorage'
import { useCanvasSync, type UseCanvasSyncOptions } from '../../../hooks/useCanvasSync'
import { useClipboard } from '../../../hooks/useClipboard'
import { loadOperateProcess } from '../../../store/editorSlice'
import TbbpmCanvas from '../../TbbpmCanvas'
import { NoteNode } from '../OtherNodes'

// Keep the actual X6 model; the shared setup normally replaces this package with a graph stub.
vi.mock('@antv/x6', async () => import('@antv/x6/es/index.js'))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
// Capture the real canvas converters without constructing an SVG graph in jsdom.
vi.mock('../../../hooks/useX6Graph', () => ({ useX6Graph: () => ({ current: null }) }))
vi.mock('../../../hooks/useCanvasSync', () => ({ useCanvasSync: vi.fn() }))

afterEach(() => {
  cleanup()
  clearDesignerClipboard()
  vi.mocked(useCanvasSync).mockClear()
})

let nextRequest = 0

function PasteButton() {
  const { pasteNodes } = useClipboard()
  return <button onClick={pasteNodes}>Paste canvas note</button>
}

function pastedNoteCell(comment: unknown) {
  const flow: UnifiedProcessDefinition = {
    id: 'canvas-note',
    code: 'review.canvas.note',
    name: 'Canvas note',
    type: 'TBBPM',
    nodes: [],
    connections: [],
    variables: [],
  }
  const requestId = 'canvas-note-' + ++nextRequest
  store.dispatch(loadOperateProcess.pending(requestId, flow.code))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow,
        operateProcessCode: flow.code,
        revision: '00000000-0000-4000-8000-000000000001',
        warnings: [],
      },
      requestId,
      flow.code
    )
  )
  store.dispatch(UndoActionCreators.clearHistory())
  const properties = {
    custom: { retained: true },
    ...(comment === undefined ? {} : { comment }),
  }
  const raw = JSON.stringify({
    modelType: 'TBBPM',
    timestamp: Date.now(),
    nodes: [{ id: 'imported-note', type: 'note', position: { x: 0, y: 0 }, properties }],
    connections: [],
    messages: [],
  })
  expect(parseClipboardData(raw)?.nodes[0].properties).toEqual(properties)
  sessionStorage.setItem(DESIGNER_CLIPBOARD_KEY, raw)
  const canvas = renderWithAntd(
    <Provider store={store}>
      <App>
        <DesignerProvider>
          <PasteButton />
          <TbbpmCanvas />
        </DesignerProvider>
      </App>
    </Provider>
  )
  fireEvent.click(screen.getByRole('button', { name: 'Paste canvas note' }))
  const current = store.getState().editor.present.currentProcess!
  const pasted = current.nodes[0] as TbbpmNode
  expect(pasted.id).not.toBe('imported-note')
  expect(pasted.position).toEqual({ x: 50, y: 50 })
  expect(pasted.properties).toEqual(properties)
  const calls = vi.mocked(useCanvasSync).mock.calls
  const options = calls[calls.length - 1][2] as UseCanvasSyncOptions<TbbpmNode, TbbpmConnection>
  expect(options.nodes).toEqual(current.nodes)
  const cell = new Node(options.nodeToX6Cell(pasted))
  expect(cell.shape).toBe('tbbpm-note')
  expect(cell.getData().comment).toEqual(comment)
  // Exercise the same raw-data update callback used for existing graph cells.
  options.syncNodeToCell(cell, pasted)
  expect(cell.getData().comment).toEqual(comment)
  expect(cell.getData().custom).toEqual(properties.custom)
  const original = structuredClone(current)
  const cellData = structuredClone(cell.getData())
  canvas.unmount()
  return { cell, original, cellData, raw, options, pasted }
}

test.each([
  { name: 'noncoercible object', comment: { toString: null } },
  { name: 'array containing an object', comment: [{ unexpected: true }] },
  { name: 'numeric zero', comment: 0 },
  { name: 'boolean', comment: false },
  { name: 'null', comment: null },
  { name: 'omitted comment', comment: undefined },
])('keeps a pasted $name in state without rendering it as note text', ({ comment }) => {
  const { cell, original, cellData, raw } = pastedNoteCell(comment)
  const { container } = renderWithAntd(<NoteNode node={cell} />)
  expect(container.querySelector('.node-comment')).not.toBeInTheDocument()
  expect(container.querySelector('.tbbpm-node-note')).toHaveTextContent(
    /^designer.nodeSearch.type.note$/
  )
  expect(cell.getData()).toEqual(cellData)
  expect(store.getState().editor.present.currentProcess).toEqual(original)
  expect(sessionStorage.getItem(DESIGNER_CLIPBOARD_KEY)).toBe(raw)
})

test.each(['', '  saved note  '])('preserves a pasted string comment %j', (comment) => {
  const { cell, original, cellData, raw } = pastedNoteCell(comment)
  const { container } = renderWithAntd(<NoteNode node={cell} />)
  if (comment) {
    expect(container.querySelector('.node-comment')?.textContent).toBe(comment)
  } else {
    expect(container.querySelector('.node-comment')).not.toBeInTheDocument()
  }
  expect(cell.getData()).toEqual(cellData)
  expect(store.getState().editor.present.currentProcess).toEqual(original)
  expect(sessionStorage.getItem(DESIGNER_CLIPBOARD_KEY)).toBe(raw)
})

test('removes stale comment and container metadata from an existing canvas node', () => {
  const { cell, options, pasted } = pastedNoteCell('old comment')
  options.syncNodeToCell(cell, { ...pasted, parentId: 'old-container' })
  const next = { ...pasted, properties: {}, parentId: undefined }
  expect(options.checkNodeChanged(cell, next)).toBe(true)
  options.syncNodeToCell(cell, next)
  expect(cell.getData().comment).toBeUndefined()
  expect(cell.getData().__compileflowParentId).toBeUndefined()
  expect(options.checkNodeChanged(cell, next)).toBe(false)
  const { container } = renderWithAntd(<NoteNode node={cell} />)
  expect(container.querySelector('.node-comment')).not.toBeInTheDocument()
})

test('clears a removed TBBPM edge condition from the canvas', () => {
  const { options } = pastedNoteCell(undefined)
  const connection: TbbpmConnection = {
    id: 'edge',
    sourceId: 'source',
    targetId: 'target',
    condition: 'old-condition',
  }
  const edge = new Edge(options.connectionToX6Edge(connection))
  options.syncEdgeToCell(edge, { ...connection, condition: undefined })
  expect(edge.getData().condition).toBeUndefined()
})
