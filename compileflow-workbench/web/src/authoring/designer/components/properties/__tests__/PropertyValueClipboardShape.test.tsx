import { act, cleanup, fireEvent, screen } from '@testing-library/react'
import { App } from 'antd'
import { Component, type ReactNode } from 'react'
import { Provider } from 'react-redux'
import { afterEach, beforeEach, expect, test, vi } from 'vitest'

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

class CaptureBoundary extends Component<{ children: ReactNode }, { error: string | null }> {
  state = { error: null as string | null }
  static getDerivedStateFromError(error: Error) {
    return { error: error.message }
  }
  render() {
    return this.state.error === null ? (
      this.props.children
    ) : (
      <pre data-testid="property-render-error">{this.state.error}</pre>
    )
  }
}

function PasteButton({ scopeId }: { scopeId?: string }) {
  const { pasteNodes, pasteIntoScope } = useClipboard()
  return (
    <button onClick={() => (scopeId ? pasteIntoScope(scopeId) : pasteNodes())}>
      Paste property draft
    </button>
  )
}

interface PropertyCase {
  name: string
  model: 'TBBPM' | 'BPMN'
  nodeType: string
  tab: string
  properties: Record<string, unknown>
  cleared?: Record<string, unknown>
}

const untouched = { retainedUnknownProperty: { nested: ['keep', 7] } }
const badText = { toString: null }
const badLabel = { value: 'imported-value', label: { unexpected: true } }

function scalarCase(
  nodeType: string,
  tab: string,
  field: string,
  raw: unknown,
  model: 'TBBPM' | 'BPMN' = 'TBBPM'
): PropertyCase {
  return {
    name: nodeType + '.' + field,
    model,
    nodeType,
    tab,
    properties: { ...untouched, [field]: raw },
    cleared: { ...untouched, [field]: undefined },
  }
}

function bpmnLoopCase(field: string, raw: unknown, standard = false): PropertyCase {
  const loop = standard
    ? { type: 'standard', testBefore: false, loopMaximum: 0, loopCondition: '', nestedUnknown: 7 }
    : {
        type: 'multiInstance',
        isSequential: false,
        collection: 'items',
        item: 'item',
        nestedUnknown: 7,
      }
  const cleared = { ...loop, [field]: field === 'collection' || field === 'item' ? '' : undefined }
  if (field === 'isSequential') Reflect.deleteProperty(cleared, field)
  return {
    name: 'BPMN loop ' + field,
    model: 'BPMN',
    nodeType: 'bpmn:ServiceTask',
    tab: 'service',
    properties: { ...untouched, loopCharacteristics: { ...loop, [field]: raw } },
    cleared: {
      ...untouched,
      loopCharacteristics: cleared,
    },
  }
}

const repairs: PropertyCase[] = [
  scalarCase('waitTask', 'wait', 'outcomeVariable', { unexpected: true }),
  scalarCase('waitTask', 'wait', 'resolvedAtVariable', badLabel),
  scalarCase('bpmn:ReceiveTask', 'receive', 'outcomeVariable', badLabel, 'BPMN'),
  scalarCase('bpmn:ReceiveTask', 'receive', 'resolvedAtVariable', badLabel, 'BPMN'),
  scalarCase('foreach', 'loop', 'execution', badLabel),
  scalarCase('foreach', 'loop', 'collection', badText),
  scalarCase('foreach', 'loop', 'itemType', badLabel),
  scalarCase('while', 'loop', 'condition', badText),
  scalarCase('while', 'loop', 'maxIterations', badText),
  {
    name: 'foreach output keeps its other fields',
    model: 'TBBPM',
    nodeType: 'foreach',
    tab: 'loop',
    properties: {
      ...untouched,
      output: { source: 'item', target: badText, nestedUnknown: 7 },
    },
    cleared: {
      ...untouched,
      output: { source: 'item', target: '', nestedUnknown: 7 },
    },
  },
  { ...scalarCase('foreach', 'loop', 'output', 'imported-output'), name: 'foreach.output string' },
  { ...scalarCase('foreach', 'loop', 'output', []), name: 'foreach.output array' },
  { ...scalarCase('foreach', 'loop', 'output', null), name: 'foreach.output null' },
  {
    name: 'invalid BPMN loop mode keeps all other loop fields',
    model: 'BPMN',
    nodeType: 'bpmn:ServiceTask',
    tab: 'service',
    properties: {
      ...untouched,
      loopCharacteristics: {
        type: badLabel,
        collection: 'items',
        item: 'savedItem',
        custom: { keep: true },
      },
    },
    cleared: {
      ...untouched,
      loopCharacteristics: { collection: 'items', item: 'savedItem', custom: { keep: true } },
    },
  },
  scalarCase('bpmn:ServiceTask', 'service', 'loopCharacteristics', [], 'BPMN'),
  bpmnLoopCase('testBefore', badText, true),
  bpmnLoopCase('loopMaximum', badText, true),
  bpmnLoopCase('loopCondition', badText, true),
  bpmnLoopCase('isSequential', badText),
  bpmnLoopCase('collection', badLabel),
  bpmnLoopCase('item', badText),
  bpmnLoopCase('target', badLabel),
  bpmnLoopCase('source', badLabel),
  scalarCase('bpmCall', 'bpmCall', 'code', badText),
  scalarCase('break', 'break', 'condition', badText),
  scalarCase('continue', 'continue', 'condition', badText),
  scalarCase('bpmn:CallActivity', 'callActivity', 'calledElement', badText, 'BPMN'),
  scalarCase('timerTask', 'timer', 'duration', badText),
  scalarCase('waitTask', 'wait', 'timeout', badText),
  scalarCase('waitTask', 'wait', 'event', badText),
]

const drafts: PropertyCase[] = [
  {
    name: 'foreach unfinished text and unknown execution string',
    model: 'TBBPM',
    nodeType: 'foreach',
    tab: 'loop',
    properties: {
      ...untouched,
      execution: 'future-mode',
      collection: '',
      item: '',
      itemType: '',
      index: '',
      output: { source: '', target: '' },
    },
  },
  {
    name: 'standard loop keeps false, zero and unfinished expression',
    model: 'BPMN',
    nodeType: 'bpmn:ServiceTask',
    tab: 'service',
    properties: {
      ...untouched,
      loopCharacteristics: {
        type: 'standard',
        testBefore: false,
        loopMaximum: 0,
        loopCondition: '',
      },
    },
  },
  {
    name: 'multi-instance absent execution keeps its unfinished draft',
    model: 'BPMN',
    nodeType: 'bpmn:ServiceTask',
    tab: 'service',
    properties: {
      ...untouched,
      loopCharacteristics: { type: 'multiInstance', collection: '', item: '', custom: 7 },
    },
  },
  {
    name: 'unknown loop type string remains available to semantic validation',
    model: 'BPMN',
    nodeType: 'bpmn:ServiceTask',
    tab: 'service',
    properties: { ...untouched, loopCharacteristics: { type: 'future-mode' } },
  },
  {
    name: 'incomplete loop record remains unchanged',
    model: 'BPMN',
    nodeType: 'bpmn:ServiceTask',
    tab: 'service',
    properties: { ...untouched, loopCharacteristics: {} },
  },
  {
    name: 'unknown wait target string keeps the existing semantic error',
    model: 'TBBPM',
    nodeType: 'waitTask',
    tab: 'wait',
    properties: { ...untouched, outcomeVariable: 'missing' },
  },
]

beforeEach(() => {
  clearDesignerClipboard()
  store.dispatch(selectNode(null))
})
afterEach(() => {
  cleanup()
  clearDesignerClipboard()
})
let sequence = 0

function pastedNode() {
  const state = store.getState()
  return state.editor.present.currentProcess?.nodes.find(
    (node) => node.id === state.ui.selectedNodeId
  )
}

async function pasteAndOpen(item: PropertyCase) {
  const requestId = 'property-shape-' + ++sequence
  const loopControl = item.nodeType === 'break' || item.nodeType === 'continue'
  const flow = {
    id: requestId,
    code: requestId,
    name: requestId,
    type: item.model,
    nodes: loopControl
      ? [
          {
            id: 'loop',
            type: 'while',
            position: { x: 0, y: 0 },
            properties: { condition: 'false' },
          },
        ]
      : [],
    connections: [],
    variables: [],
    messages: [],
  } as UnifiedProcessDefinition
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
  const raw = JSON.stringify({
    modelType: item.model,
    timestamp: Date.now(),
    nodes: [
      {
        id: 'clipboard-node',
        type: item.nodeType,
        position: { x: 0, y: 0 },
        properties: item.properties,
      },
    ],
    connections: [],
    messages: [],
  })
  expect(parseClipboardData(raw)?.nodes[0].properties).toEqual(item.properties)
  sessionStorage.setItem(DESIGNER_CLIPBOARD_KEY, raw)
  renderWithAntd(
    <Provider store={store}>
      <App>
        <CaptureBoundary>
          <PasteButton scopeId={loopControl ? 'loop' : undefined} />
          {item.model === 'BPMN' ? <BpmnPropertiesPanel /> : <TbbpmPropertiesPanel />}
        </CaptureBoundary>
      </App>
    </Provider>
  )
  await act(async () => {
    fireEvent.click(screen.getByRole('button', { name: 'Paste property draft' }))
  })
  const pasted = pastedNode()
  expect(pasted).toBeDefined()
  expect(pasted!.id).not.toBe('clipboard-node')
  expect(pasted!.parentId).toBe(loopControl ? 'loop' : undefined)
  expect(store.getState().editor.present.currentProcess?.nodes).toHaveLength(loopControl ? 2 : 1)
  expect(pasted!.properties).toEqual(item.properties)
  await act(async () => {
    store.dispatch(selectNode(pasted!.id))
  })
  await act(async () => {
    fireEvent.click(screen.getByRole('tab', { name: 'designer.properties.tab.' + item.tab }))
  })
  expect(screen.queryByTestId('property-render-error')).toBeNull()
  expect(pastedNode()?.properties).toEqual(item.properties)
}

test.each(repairs)(
  'explicitly repairs pasted $name without normalizing other fields',
  async (item) => {
    await pasteAndOpen(item)
    expect(screen.getByText('designer.props.common.propertyValueInvalidShape')).toHaveAttribute(
      'role',
      'alert'
    )
    await act(async () => {
      fireEvent.click(
        screen.getByRole('button', { name: 'designer.props.common.removeInvalidPropertyValue' })
      )
    })
    expect(screen.queryByTestId('property-render-error')).toBeNull()
    expect(pastedNode()?.properties).toEqual(item.cleared)
    expect(
      screen.queryByRole('button', { name: 'designer.props.common.removeInvalidPropertyValue' })
    ).toBeNull()
  }
)

test.each(drafts)('preserves pasted draft: $name', async (item) => {
  await pasteAndOpen(item)
  expect(
    screen.queryByRole('button', { name: 'designer.props.common.removeInvalidPropertyValue' })
  ).toBeNull()
  expect(pastedNode()?.properties).toEqual(item.properties)
})

test('keeps foreach output after explicit repair and continued editing', async () => {
  const item = repairs.find(
    (candidate) => candidate.name === 'foreach output keeps its other fields'
  )!
  await pasteAndOpen(item)
  await act(async () => {
    fireEvent.click(
      screen.getByRole('button', { name: 'designer.props.common.removeInvalidPropertyValue' })
    )
  })
  expect(pastedNode()?.properties).toStrictEqual(item.cleared)
  await act(async () => {
    fireEvent.change(screen.getByLabelText('designer.props.node.loop.outputTarget'), {
      target: { value: 'next' },
    })
  })
  expect(pastedNode()?.properties).toStrictEqual({
    ...untouched,
    output: { source: 'item', target: 'next', nestedUnknown: 7 },
  })
})

test('keeps malformed foreach output sibling during ordinary editing', async () => {
  await pasteAndOpen({
    name: 'invalid sibling',
    model: 'TBBPM',
    nodeType: 'foreach',
    tab: 'loop',
    properties: { ...untouched, output: { target: 'old', source: null, custom: { keep: true } } },
  })
  await act(async () => {
    fireEvent.change(screen.getByLabelText('designer.props.node.loop.outputTarget'), {
      target: { value: 'next' },
    })
  })
  expect(pastedNode()?.properties).toStrictEqual({
    ...untouched,
    output: { target: 'next', source: null, custom: { keep: true } },
  })
  expect(screen.getByText('designer.props.common.propertyValueInvalidShape')).toHaveAttribute(
    'role',
    'alert'
  )
})

test.each(['', undefined])(
  'omits empty foreach output without extra fields: %s',
  async (source) => {
    await pasteAndOpen({
      name: 'empty output',
      model: 'TBBPM',
      nodeType: 'foreach',
      tab: 'loop',
      properties: {
        ...untouched,
        output: source === undefined ? { target: 'old' } : { target: 'old', source },
      },
    })
    await act(async () => {
      fireEvent.change(screen.getByLabelText('designer.props.node.loop.outputTarget'), {
        target: { value: '' },
      })
    })
    expect(pastedNode()?.properties).toStrictEqual({
      ...untouched,
      output: undefined,
    })
  }
)
