import { Edge, Node } from '@antv/x6'
import { cleanup, fireEvent, screen } from '@testing-library/react'
import { App } from 'antd'
import { Provider } from 'react-redux'
import { afterEach, expect, test, vi } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import type {
  BpmnConnection,
  BpmnNode,
  UnifiedProcessDefinition,
} from '@/shared/processes/types/flowDefinition'
import { renderWithAntd } from '@/test/renderWithAntd'

import { DesignerProvider } from '../../../context'
import { DESIGNER_CLIPBOARD_KEY, parseClipboardData } from '../../../hooks/clipboardData'
import { clearDesignerClipboard } from '../../../hooks/clipboardStorage'
import { useCanvasSync, type UseCanvasSyncOptions } from '../../../hooks/useCanvasSync'
import { useClipboard } from '../../../hooks/useClipboard'
import { loadOperateProcess } from '../../../store/editorSlice'
import BpmnCanvas from '../../BpmnCanvas'
import { CallActivityNode } from '../CallActivityNode'
import { ReceiveTaskNode } from '../ReceiveTaskNode'
import { ServiceTaskNode } from '../ServiceTaskNode'

// Keep the actual X6 model; the shared setup normally replaces this package with a graph stub.
vi.mock('@antv/x6', async () => import('@antv/x6/es/index.js'))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
// Capture the production conversion callbacks while leaving SVG graph mounting to browser tests.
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
  return <button onClick={pasteNodes}>Paste BPMN canvas node</button>
}

function pastedCell(type: BpmnNode['type'], properties: Record<string, unknown>) {
  const flow: UnifiedProcessDefinition = {
    id: 'bpmn-canvas',
    code: 'review.bpmn.canvas',
    name: 'BPMN canvas',
    type: 'BPMN',
    nodes: [],
    connections: [],
    variables: [],
  }
  const requestId = 'bpmn-canvas-' + ++nextRequest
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
  const rawProperties = { custom: { retained: true }, ...properties }
  const raw = JSON.stringify({
    modelType: 'BPMN',
    timestamp: Date.now(),
    nodes: [{ id: 'imported-node', type, position: { x: 0, y: 0 }, properties: rawProperties }],
    connections: [],
    messages: [],
  })
  expect(parseClipboardData(raw)?.nodes[0].properties).toEqual(rawProperties)
  sessionStorage.setItem(DESIGNER_CLIPBOARD_KEY, raw)
  const canvas = renderWithAntd(
    <Provider store={store}>
      <App>
        <DesignerProvider>
          <PasteButton />
          <BpmnCanvas />
        </DesignerProvider>
      </App>
    </Provider>
  )
  fireEvent.click(screen.getByRole('button', { name: 'Paste BPMN canvas node' }))
  const current = store.getState().editor.present.currentProcess!
  const pasted = current.nodes[0] as BpmnNode
  expect(pasted.id).not.toBe('imported-node')
  expect(pasted.position).toEqual({ x: 50, y: 50 })
  expect(pasted.properties).toEqual(rawProperties)
  const calls = vi.mocked(useCanvasSync).mock.calls
  const options = calls[calls.length - 1][2] as UseCanvasSyncOptions<BpmnNode, BpmnConnection>
  expect(options.nodes).toEqual(current.nodes)
  const cell = new Node(options.nodeToX6Cell(pasted))
  options.syncNodeToCell(cell, pasted)
  expect(cell.getData()).toMatchObject(rawProperties)
  const original = structuredClone(current)
  const cellData = structuredClone(cell.getData())
  canvas.unmount()
  return { cell, original, cellData, raw, options, pasted }
}

const entries = [
  {
    type: 'bpmn:CallActivity' as const,
    field: 'calledElement',
    component: CallActivityNode,
    properties: (value: unknown) => ({ calledElement: value }),
  },
  {
    type: 'bpmn:ReceiveTask' as const,
    field: 'messageRef',
    component: ReceiveTaskNode,
    properties: (value: unknown) => ({ messageRef: value }),
  },
  {
    type: 'bpmn:ServiceTask' as const,
    field: 'action.actionType',
    component: ServiceTaskNode,
    properties: (value: unknown) => ({ action: { actionType: value, custom: { retained: true } } }),
  },
]

test.each(
  entries.flatMap((entry) =>
    [
      { shape: 'object', value: { toString: null } },
      { shape: 'array containing an object', value: [{ unexpected: true }] },
    ].map((item) => ({ ...entry, ...item }))
  )
)(
  '$field preserves a pasted $shape without rendering an unsafe hint',
  ({ type, component: Component, properties, value }) => {
    const { cell, original, cellData, raw } = pastedCell(type, properties(value))
    const { container } = renderWithAntd(<Component node={cell} />)
    expect(container.querySelector('.bpmn-node-hint')).not.toBeInTheDocument()
    expect(cell.getData()).toEqual(cellData)
    expect(store.getState().editor.present.currentProcess).toEqual(original)
    expect(sessionStorage.getItem(DESIGNER_CLIPBOARD_KEY)).toBe(raw)
  }
)

test.each(entries)(
  '$field retains a valid string hint',
  ({ type, component: Component, properties }) => {
    const { cell, original, cellData, raw } = pastedCell(type, properties('saved-value'))
    const { container } = renderWithAntd(<Component node={cell} />)
    expect(container.querySelector('.bpmn-node-hint')).toHaveTextContent('saved-value')
    expect(cell.getData()).toEqual(cellData)
    expect(store.getState().editor.present.currentProcess).toEqual(original)
    expect(sessionStorage.getItem(DESIGNER_CLIPBOARD_KEY)).toBe(raw)
  }
)

test.each(['name', 'label'])(
  'keeps a raw properties.%s object without rendering it as a label',
  (field) => {
    const { cell, original, cellData, raw } = pastedCell('bpmn:ServiceTask', {
      [field]: { unexpected: true },
    })
    const { container } = renderWithAntd(<ServiceTaskNode node={cell} />)
    expect(container.querySelector('.bpmn-node-name')).toHaveTextContent(
      'designer.node.bpmn.serviceTask'
    )
    expect(cell.getData()).toEqual(cellData)
    expect(store.getState().editor.present.currentProcess).toEqual(original)
    expect(sessionStorage.getItem(DESIGNER_CLIPBOARD_KEY)).toBe(raw)
  }
)

// The Redux definition is authoritative: importing XML or undoing an edit can remove fields.
test.each(entries)(
  '$field is removed from an existing canvas node',
  ({ type, component: Component, properties }) => {
    const { cell, options, pasted } = pastedCell(type, properties('old-value'))
    const next = { ...pasted, properties: {} }
    expect(options.checkNodeChanged(cell, next)).toBe(true)
    options.syncNodeToCell(cell, next)
    const { container } = renderWithAntd(<Component node={cell} />)
    expect(container.querySelector('.bpmn-node-hint')).not.toBeInTheDocument()
    expect(options.checkNodeChanged(cell, next)).toBe(false)
  }
)

test('clears the previous container when the node is moved to the root scope', () => {
  const { cell, options, pasted } = pastedCell('bpmn:ReceiveTask', {})
  options.syncNodeToCell(cell, { ...pasted, parentId: 'old-container' })
  expect(cell.getData().__parentId).toBe('old-container')
  options.syncNodeToCell(cell, { ...pasted, parentId: undefined })
  expect(cell.getData().__parentId).toBeUndefined()
})

test('clears a removed edge condition from the canvas', () => {
  const { options } = pastedCell('bpmn:ReceiveTask', {})
  const connection: BpmnConnection = {
    id: 'edge',
    sourceId: 'source',
    targetId: 'target',
    condition: 'old-condition',
  }
  const edge = new Edge(options.connectionToX6Edge(connection))
  const next = { ...connection, condition: undefined }
  options.syncEdgeToCell(edge, next)
  expect(edge.getData().condition).toBeUndefined()
})
