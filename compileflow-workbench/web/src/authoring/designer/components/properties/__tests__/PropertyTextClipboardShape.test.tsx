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

const entries = {
  note: {
    format: 'TBBPM',
    nodeType: 'note',
    tab: 'note',
    field: 'comment',
    label: 'designer.props.node.note.content',
  },
  callClasspath: {
    format: 'TBBPM',
    nodeType: 'bpmCall',
    tab: 'bpmCall',
    field: 'classpath',
    label: 'designer.props.processCall.classpath',
  },
  callVersion: {
    format: 'TBBPM',
    nodeType: 'bpmCall',
    tab: 'bpmCall',
    field: 'version',
    label: 'designer.props.processCall.version',
  },
  activityClasspath: {
    format: 'BPMN',
    nodeType: 'bpmn:CallActivity',
    tab: 'callActivity',
    field: 'classpath',
    label: 'designer.props.processCall.classpath',
  },
  activityVersion: {
    format: 'BPMN',
    nodeType: 'bpmn:CallActivity',
    tab: 'callActivity',
    field: 'version',
    label: 'designer.props.processCall.version',
  },
} as const
type Entry = keyof typeof entries
let nextRequest = 0

function PasteButton() {
  const { pasteNodes } = useClipboard()
  return <button onClick={pasteNodes}>Paste property node</button>
}

function mountPastedProperty(entry: Entry, value: unknown, extra: Record<string, unknown> = {}) {
  clearDesignerClipboard()
  store.dispatch(selectNode(null))
  const config = entries[entry]
  const common = {
    id: 'property-shape',
    code: 'review.property.shape',
    name: 'Property shape',
    nodes: [],
    connections: [],
    variables: [],
  }
  const flow: UnifiedProcessDefinition =
    config.format === 'TBBPM'
      ? { ...common, type: config.format }
      : { ...common, type: config.format }
  const requestId = 'property-shape-' + ++nextRequest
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
    ...extra,
    ...(value === undefined ? {} : { [config.field]: value }),
  }
  const raw = JSON.stringify({
    modelType: config.format,
    timestamp: Date.now(),
    nodes: [{ id: 'imported', type: config.nodeType, position: { x: 0, y: 0 }, properties }],
    connections: [],
    messages: [],
  })
  expect(parseClipboardData(raw)?.nodes[0].properties).toEqual(properties)
  sessionStorage.setItem(DESIGNER_CLIPBOARD_KEY, raw)
  renderWithAntd(
    <Provider store={store}>
      <App>
        <PasteButton />
        {config.format === 'TBBPM' ? <TbbpmPropertiesPanel /> : <BpmnPropertiesPanel />}
      </App>
    </Provider>
  )
  fireEvent.click(screen.getByText('Paste property node'))
  const node = store.getState().editor.present.currentProcess!.nodes[0]
  expect(node.id).not.toBe('imported')
  expect(node.position).toEqual({ x: 50, y: 50 })
  expect(node.properties).toEqual(properties)
  const original = structuredClone(store.getState().editor.present.currentProcess)
  act(() => {
    store.dispatch(selectNode(node.id))
  })
  fireEvent.click(screen.getByRole('tab', { name: 'designer.properties.tab.' + config.tab }))
  return { config, original, raw }
}

const entryNames = Object.keys(entries) as Entry[]
const malformedValues = [
  { name: 'noncoercible object', value: { toString: null } },
  { name: 'null', value: null },
  { name: 'array', value: [] },
  { name: 'boolean', value: false },
  { name: 'number', value: 7 },
]

test.each(entryNames.flatMap((entry) => malformedValues.map((item) => ({ entry, ...item }))))(
  '$entry preserves a pasted $name until the user clears that field',
  ({ entry, value }) => {
    const { config, original, raw } = mountPastedProperty(entry, value)
    expect(screen.getByText('designer.props.common.propertyValueInvalidShape')).toBeInTheDocument()
    expect(store.getState().editor.present.currentProcess).toEqual(original)
    expect(sessionStorage.getItem(DESIGNER_CLIPBOARD_KEY)).toBe(raw)

    fireEvent.click(
      screen.getByRole('button', { name: 'designer.props.common.removeInvalidPropertyValue' })
    )
    expect(store.getState().editor.present.currentProcess?.nodes[0].properties).toEqual({
      ...original!.nodes[0].properties,
      [config.field]: undefined,
    })
    expect(
      screen.queryByText('designer.props.common.propertyValueInvalidShape')
    ).not.toBeInTheDocument()
    expect(sessionStorage.getItem(DESIGNER_CLIPBOARD_KEY)).toBe(raw)
  }
)

test.each(
  entryNames.flatMap((entry) =>
    [
      { name: 'omitted draft', value: undefined },
      { name: 'blank draft', value: '' },
      { name: 'untrimmed string', value: '  retained value  ' },
    ].map((item) => ({ entry, ...item }))
  )
)('$entry keeps a $name unchanged on render', ({ entry, value }) => {
  const { config, original, raw } = mountPastedProperty(entry, value)
  const label =
    config.field === 'version' && value === undefined
      ? 'designer.props.processCall.classpath'
      : config.label
  expect(screen.getByRole('textbox', { name: label })).toHaveValue(value ?? '')
  expect(
    screen.queryByText('designer.props.common.propertyValueInvalidShape')
  ).not.toBeInTheDocument()
  expect(store.getState().editor.present.currentProcess).toEqual(original)
  expect(sessionStorage.getItem(DESIGNER_CLIPBOARD_KEY)).toBe(raw)
})

test.each(entryNames)('%s changes only the explicitly edited valid text field', (entry) => {
  const { config, original, raw } = mountPastedProperty(entry, 'original')
  fireEvent.change(screen.getByRole('textbox', { name: config.label }), {
    target: { value: 'replacement' },
  })
  expect(store.getState().editor.present.currentProcess?.nodes[0].properties).toEqual({
    ...original!.nodes[0].properties,
    [config.field]: 'replacement',
  })
  expect(sessionStorage.getItem(DESIGNER_CLIPBOARD_KEY)).toBe(raw)
})

test.each(['callClasspath', 'activityClasspath'] as const)(
  '%s preserves a conflicting imported target until an explicit source selection',
  (entry) => {
    const { original, raw } = mountPastedProperty(
      entry,
      { toString: null },
      { version: 'release-1' }
    )
    expect(screen.getAllByText('designer.props.common.chooseOneSource').length).toBeGreaterThan(0)
    expect(store.getState().editor.present.currentProcess).toEqual(original)
    fireEvent.mouseDown(
      screen.getByRole('combobox', { name: 'designer.props.processCall.targetType' })
    )
    fireEvent.click(
      screen.getByText('designer.props.processCall.targetType.version', {
        selector: '.ant-select-item-option-content',
      })
    )
    expect(store.getState().editor.present.currentProcess?.nodes[0].properties).toEqual({
      ...original!.nodes[0].properties,
      classpath: undefined,
      version: 'release-1',
    })
    expect(screen.getByRole('textbox', { name: 'designer.props.processCall.version' })).toHaveValue(
      'release-1'
    )
    expect(sessionStorage.getItem(DESIGNER_CLIPBOARD_KEY)).toBe(raw)
  }
)
