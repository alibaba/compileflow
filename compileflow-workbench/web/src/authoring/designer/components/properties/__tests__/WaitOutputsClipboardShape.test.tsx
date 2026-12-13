import { act, cleanup, fireEvent, screen } from '@testing-library/react'
import { App } from 'antd'
import { Provider } from 'react-redux'
import { afterEach, expect, test, vi } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'
import { renderWithAntd } from '@/test/renderWithAntd'

import { DESIGNER_CLIPBOARD_KEY, parseClipboardData } from '../../../hooks/clipboardData'
import { clearDesignerClipboard } from '../../../hooks/clipboardStorage'
import { useClipboard } from '../../../hooks/useClipboard'
import { loadOperateProcess } from '../../../store/editorSlice'
import { selectNode } from '../../../store/uiSlice'
import BpmnPropertiesPanel from '../../BpmnPropertiesPanel'
import TbbpmPropertiesPanel from '../../TbbpmPropertiesPanel'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('@/shared/components/LazyMonacoEditor', () => ({
  preloadMonacoEditor: vi.fn(),
  MonacoEditor: () => null,
}))

afterEach(() => {
  cleanup()
  clearDesignerClipboard()
  store.dispatch(selectNode(null))
})

const formats = ['TBBPM', 'BPMN'] as const
type Format = (typeof formats)[number]
let nextRequest = 0

function PasteButton() {
  const { pasteNodes } = useClipboard()
  return <button onClick={pasteNodes}>Paste Wait</button>
}

function mountPastedWait(format: Format, waitOutputs: unknown) {
  clearDesignerClipboard()
  store.dispatch(selectNode(null))
  const common = {
    id: 'wait-outputs',
    code: 'review.wait.outputs',
    name: 'Wait outputs',
    nodes: [],
    connections: [],
    variables: [{ name: 'result', type: 'java.lang.String', inOutType: 'inner' as const }],
  }
  const flow: UnifiedProcessDefinition =
    format === 'TBBPM' ? { ...common, type: format } : { ...common, type: format }
  const requestId = 'wait-output-shape-' + ++nextRequest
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
  const properties =
    waitOutputs === undefined
      ? { custom: { retained: true } }
      : { waitOutputs, custom: { retained: true } }
  const raw = JSON.stringify({
    modelType: format,
    timestamp: Date.now(),
    nodes: [
      {
        id: 'wait',
        type: format === 'TBBPM' ? 'waitTask' : 'bpmn:ReceiveTask',
        position: { x: 0, y: 0 },
        properties,
      },
    ],
    connections: [],
    messages: [],
  })
  expect(parseClipboardData(raw)?.nodes[0].properties).toEqual(properties)
  sessionStorage.setItem(DESIGNER_CLIPBOARD_KEY, raw)
  renderWithAntd(
    <Provider store={store}>
      <App>
        <PasteButton />
        {format === 'TBBPM' ? <TbbpmPropertiesPanel /> : <BpmnPropertiesPanel />}
      </App>
    </Provider>
  )
  fireEvent.click(screen.getByText('Paste Wait'))
  const node = store.getState().editor.present.currentProcess!.nodes[0]
  expect(node.id).not.toBe('wait')
  expect(node.position).toEqual({ x: 50, y: 50 })
  expect(node.properties).toEqual(properties)
  const original = structuredClone(store.getState().editor.present.currentProcess)
  act(() => {
    store.dispatch(selectNode(node.id))
  })
  fireEvent.click(
    screen.getByRole('tab', {
      name: format === 'TBBPM' ? 'designer.properties.tab.wait' : 'designer.properties.tab.receive',
    })
  )
  return { original, raw }
}

const malformedValues: Array<{ name: string; value: unknown }> = [
  { name: 'object', value: {} },
  { name: 'null collection', value: null },
  { name: 'boolean collection', value: false },
  { name: 'string collection', value: 'reply' },
  { name: 'null element', value: [null] },
  { name: 'array element', value: [[]] },
  { name: 'number element', value: [7] },
  { name: 'null source', value: [{ direction: 'output', source: null, target: 'result' }] },
  {
    name: 'object source',
    value: [{ direction: 'output', source: { toString: null }, target: 'result' }],
  },
  { name: 'number target', value: [{ direction: 'output', source: 'reply', target: 7 }] },
  { name: 'null target', value: [{ direction: 'output', source: 'reply', target: null }] },
]

test.each(formats.flatMap((format) => malformedValues.map((entry) => ({ format, ...entry }))))(
  '$format preserves a pasted $name until an explicit repair',
  ({ format, value }) => {
    const { original, raw } = mountPastedWait(format, value)
    expect(screen.getByText('designer.props.common.actionMappingsInvalidShape')).toBeInTheDocument()
    expect(store.getState().editor.present.currentProcess).toEqual(original)
    expect(sessionStorage.getItem(DESIGNER_CLIPBOARD_KEY)).toBe(raw)

    fireEvent.click(
      screen.getByRole('button', { name: 'designer.props.common.removeInvalidActionMappings' })
    )
    expect(store.getState().editor.present.currentProcess?.nodes[0].properties).toEqual({
      ...original!.nodes[0].properties,
      waitOutputs: [],
    })
    expect(sessionStorage.getItem(DESIGNER_CLIPBOARD_KEY)).toBe(raw)
    expect(
      screen.queryByText('designer.props.common.actionMappingsInvalidShape')
    ).not.toBeInTheDocument()
  }
)

test.each(formats)(
  '%s removes only malformed rows and preserves unfinished and unknown fields',
  (format) => {
    const kept = [
      { direction: 'output', source: 'reply', target: 'result', custom: { retained: true } },
      { direction: 'output', source: '', target: '', custom: { draft: true } },
      { direction: 'output', source: 'pending', custom: { missingTarget: true } },
      {
        direction: 'input',
        source: 'reply',
        target: 'result',
        custom: { semanticReviewRequired: true },
      },
    ]
    const { original, raw } = mountPastedWait(format, [
      kept[0],
      null,
      kept[1],
      { direction: 'output', source: false, target: 'result' },
      kept[2],
      [],
      kept[3],
    ])
    expect(store.getState().editor.present.currentProcess).toEqual(original)
    fireEvent.click(
      screen.getByRole('button', { name: 'designer.props.common.removeInvalidActionMappings' })
    )
    expect(store.getState().editor.present.currentProcess?.nodes[0].properties).toEqual({
      ...original!.nodes[0].properties,
      waitOutputs: kept,
    })
    expect(
      screen.getAllByRole('textbox', { name: 'designer.props.wait.outputSource' })
    ).toHaveLength(4)
    expect(sessionStorage.getItem(DESIGNER_CLIPBOARD_KEY)).toBe(raw)
  }
)

test.each(
  formats.flatMap((format) =>
    [
      { name: 'omitted', value: undefined },
      { name: 'empty', value: [] },
      { name: 'blank draft', value: [{ direction: 'output', source: '', target: '' }] },
      { name: 'unfinished draft', value: [{ direction: 'output', custom: { retained: true } }] },
    ].map((entry) => ({ format, ...entry }))
  )
)(
  '$format leaves $name mappings available for editing without rewriting them',
  ({ format, value }) => {
    const { original, raw } = mountPastedWait(format, value)
    expect(
      screen.queryByText('designer.props.common.actionMappingsInvalidShape')
    ).not.toBeInTheDocument()
    expect(
      screen.getByRole('button', { name: /designer\.props\.wait\.addOutput$/ })
    ).toBeInTheDocument()
    expect(store.getState().editor.present.currentProcess).toEqual(original)
    expect(sessionStorage.getItem(DESIGNER_CLIPBOARD_KEY)).toBe(raw)
  }
)

test.each(formats)(
  '%s keeps unknown mapping and node fields during a normal source edit',
  (format) => {
    const mapping = {
      direction: 'output',
      source: 'reply',
      target: 'result',
      custom: { retained: true },
    }
    const { original, raw } = mountPastedWait(format, [mapping])
    fireEvent.change(screen.getByRole('textbox', { name: 'designer.props.wait.outputSource' }), {
      target: { value: 'nextReply' },
    })
    expect(store.getState().editor.present.currentProcess?.nodes[0].properties).toEqual({
      ...original!.nodes[0].properties,
      waitOutputs: [{ ...mapping, source: 'nextReply' }],
    })
    expect(sessionStorage.getItem(DESIGNER_CLIPBOARD_KEY)).toBe(raw)
  }
)
