import { cleanup, fireEvent, screen } from '@testing-library/react'
import { Provider } from 'react-redux'
import { afterEach, expect, test, vi } from 'vitest'

import { store } from '@/app/store'
import type {
  BpmnNode,
  ProcessNode,
  UnifiedProcessDefinition,
} from '@/shared/processes/types/flowDefinition'
import type { TbbpmNode } from '@/shared/processes/types/tbbpm'
import { renderWithAntd } from '@/test/renderWithAntd'

import { parseClipboardData } from '../../../hooks/clipboardData'
import { loadOperateProcess } from '../../../store/editorSlice'
import { AutoTaskPropertiesTab } from '../AutoTaskPropertiesTab'
import ScriptTaskPropertiesTab from '../ScriptTaskPropertiesTab'
import { ScriptTaskTbbpmPropertiesTab } from '../ScriptTaskTbbpmPropertiesTab'
import ServiceTaskPropertiesTab from '../ServiceTaskPropertiesTab'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('@/shared/components/LazyMonacoEditor', () => ({
  preloadMonacoEditor: vi.fn(),
  MonacoEditor: ({ value, options }: { value: string; options: { ariaLabel: string } }) => (
    <textarea aria-label={options.ariaLabel} value={value} readOnly />
  ),
}))

afterEach(cleanup)

const entryConfig = {
  auto: { modelType: 'TBBPM', nodeType: 'autoTask' },
  service: { modelType: 'BPMN', nodeType: 'bpmn:ServiceTask' },
  tbbpmScript: { modelType: 'TBBPM', nodeType: 'scriptTask' },
  bpmnScript: { modelType: 'BPMN', nodeType: 'bpmn:ScriptTask' },
} as const
type Entry = keyof typeof entryConfig
type OnUpdate = (nodeId: string, updates: Partial<ProcessNode['properties']>) => void

const dangerous = { toString: null }
const keepInput = {
  direction: 'input',
  target: 'requestId',
  source: 'requestId',
  dataType: 'java.lang.String',
  custom: { retained: true },
}
const keepOutput = { direction: 'output', target: 'result', dataType: 'java.lang.String' }

function baseAction(entry: Entry): Record<string, unknown> {
  return {
    ...(entry === 'auto' || entry === 'service'
      ? { actionType: 'class', className: 'example.Send', method: 'send' }
      : { actionType: 'script', language: 'qlexpress', source: 'return requestId;' }),
    execution: 'replayable',
    invocationPolicy: { timeout: 'PT2S' },
    effectPolicy: { recovery: 'manual' },
    mappings: [keepInput, keepOutput],
    custom: { retained: true },
  }
}

function actionOf(entry: Entry, node: ProcessNode): Record<string, unknown> {
  if (entry !== 'bpmnScript') {
    return node.properties.action as unknown as Record<string, unknown>
  }
  const properties = node.properties as BpmnNode['properties']
  return {
    actionType: 'script',
    language: properties.scriptFormat,
    source: properties.script,
    execution: properties.execution,
    mappings: properties.mappings,
    invocationPolicy: properties.invocationPolicy,
    effectPolicy: properties.effectPolicy,
  }
}

function panel(entry: Entry, node: ProcessNode, onUpdate: OnUpdate) {
  if (entry === 'auto') {
    return <AutoTaskPropertiesTab node={node as TbbpmNode} onUpdate={onUpdate} />
  }
  if (entry === 'service') {
    return <ServiceTaskPropertiesTab node={node as BpmnNode} onUpdate={onUpdate} />
  }
  if (entry === 'tbbpmScript') {
    return <ScriptTaskTbbpmPropertiesTab node={node as TbbpmNode} onUpdate={onUpdate} />
  }
  return <ScriptTaskPropertiesTab node={node as BpmnNode} onUpdate={onUpdate} />
}

let nextRequest = 0

function mountAction(entry: Entry, rawAction: unknown) {
  const config = entryConfig[entry]
  const script = rawAction as Record<string, unknown>
  const properties =
    entry === 'bpmnScript'
      ? {
          scriptFormat: script.language,
          script: script.source,
          execution: script.execution,
          mappings: script.mappings,
          invocationPolicy: script.invocationPolicy,
          effectPolicy: script.effectPolicy,
          custom: script.custom,
        }
      : { action: rawAction, custom: { retained: true } }
  const parsed = parseClipboardData(
    JSON.stringify({
      modelType: config.modelType,
      timestamp: Date.now(),
      nodes: [{ id: 'work', type: config.nodeType, position: { x: 0, y: 0 }, properties }],
      connections: [],
      messages: [],
    })
  )
  expect(parsed).not.toBeNull()
  const node = parsed!.nodes[0] as ProcessNode
  expect(node.properties).toEqual(properties)
  const common = {
    id: 'raw-action',
    code: 'review.raw.action',
    name: 'Raw action',
    connections: [],
    variables: [],
  }
  const flow: UnifiedProcessDefinition =
    config.modelType === 'TBBPM'
      ? { ...common, type: config.modelType, nodes: [node as TbbpmNode] }
      : { ...common, type: config.modelType, nodes: [node as BpmnNode] }
  const requestId = 'main-action-shape-' + ++nextRequest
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
  const original = structuredClone(node)
  const onUpdate = vi.fn<OnUpdate>()
  const view = renderWithAntd(<Provider store={store}>{panel(entry, node, onUpdate)}</Provider>)
  const unchanged = () => {
    expect(node).toEqual(original)
    expect(store.getState().editor.present.currentProcess?.nodes[0]).toEqual(original)
  }
  const updatedNode = () => {
    expect(onUpdate).toHaveBeenCalledTimes(1)
    const [nodeId, updates] = onUpdate.mock.calls[0]!
    expect(nodeId).toBe(node.id)
    return { ...node, properties: { ...node.properties, ...updates } } as ProcessNode
  }
  const rerender = (updated: ProcessNode) =>
    view.rerender(<Provider store={store}>{panel(entry, updated, onUpdate)}</Provider>)
  return { node, onUpdate, unchanged, updatedNode, rerender }
}

const invalidActions: Array<{
  entry: Entry
  label: string
  patch: Record<string, unknown>
  invalidFields: string[]
}> = [
  {
    entry: 'auto',
    label: 'action type',
    patch: { actionType: dangerous },
    invalidFields: ['actionType'],
  },
  {
    entry: 'service',
    label: 'class and method',
    patch: { className: dangerous, method: dangerous },
    invalidFields: ['className', 'method'],
  },
  {
    entry: 'auto',
    label: 'bean',
    patch: { actionType: 'bean', bean: dangerous },
    invalidFields: ['bean'],
  },
  {
    entry: 'tbbpmScript',
    label: 'script language and source',
    patch: { language: dangerous, source: dangerous },
    invalidFields: ['language', 'source'],
  },
  {
    entry: 'bpmnScript',
    label: 'native script language and source',
    patch: { language: dangerous, source: dangerous },
    invalidFields: ['language', 'source'],
  },
  {
    entry: 'service',
    label: 'execution',
    patch: { execution: dangerous },
    invalidFields: ['execution'],
  },
]

test.each(invalidActions)(
  'preserves $entry clipboard $label until explicitly removing invalid fields',
  ({ entry, patch, invalidFields }) => {
    const fixture = mountAction(entry, { ...baseAction(entry), ...patch })
    const originalAction = actionOf(entry, fixture.node)
    expect(screen.getByText('designer.props.common.actionFieldsInvalidShape')).toBeInTheDocument()
    expect(fixture.onUpdate).not.toHaveBeenCalled()
    fixture.unchanged()

    fireEvent.click(
      screen.getByRole('button', { name: 'designer.props.common.removeInvalidActionFields' })
    )

    const updated = fixture.updatedNode()
    const repaired = actionOf(entry, updated)
    for (const field of invalidFields) expect(repaired[field]).toBeUndefined()
    for (const [field, value] of Object.entries(originalAction)) {
      if (!invalidFields.includes(field)) expect(repaired[field]).toStrictEqual(value)
    }
    expect(updated.properties).toHaveProperty('custom', { retained: true })
    fixture.unchanged()
    fixture.rerender(updated)
    expect(
      screen.queryByText('designer.props.common.actionFieldsInvalidShape')
    ).not.toBeInTheDocument()
    expect(fixture.onUpdate).toHaveBeenCalledTimes(1)
  }
)

const invalidMappings = [
  { label: 'object container', raw: {} },
  { label: 'null container', raw: null },
  { label: 'false container', raw: false },
  { label: 'null entry', raw: [keepInput, null, keepOutput] },
  { label: 'array entry', raw: [keepInput, [], keepOutput] },
  ...(['direction', 'target', 'source', 'dataType', 'value', 'metadata'] as const).map((field) => ({
    label: 'object ' + field,
    raw: [
      keepInput,
      { direction: 'input', target: 'broken', dataType: 'java.lang.String', [field]: dangerous },
      keepOutput,
    ],
  })),
]

test.each(invalidMappings)(
  'preserves clipboard mappings with $label until explicitly removing invalid mappings',
  ({ raw }) => {
    const fixture = mountAction('auto', { ...baseAction('auto'), mappings: raw })
    const originalAction = actionOf('auto', fixture.node)
    const mappings = originalAction.mappings
    const retained = Array.isArray(mappings) ? [mappings[0], mappings[2]] : []
    expect(screen.getByText('designer.props.common.actionMappingsInvalidShape')).toBeInTheDocument()
    expect(fixture.onUpdate).not.toHaveBeenCalled()
    fixture.unchanged()

    fireEvent.click(
      screen.getByRole('button', { name: 'designer.props.common.removeInvalidActionMappings' })
    )

    const updated = fixture.updatedNode()
    expect(actionOf('auto', updated)).toStrictEqual({ ...originalAction, mappings: retained })
    fixture.unchanged()
    fixture.rerender(updated)
    expect(
      screen.queryByText('designer.props.common.actionMappingsInvalidShape')
    ).not.toBeInTheDocument()
    expect(fixture.onUpdate).toHaveBeenCalledTimes(1)
  }
)

test.each([
  { entry: 'auto' as const, label: 'array', raw: [] },
  { entry: 'service' as const, label: 'number', raw: 42 },
])('preserves a truthy non-object $entry $label action until replacement', ({ entry, raw }) => {
  const fixture = mountAction(entry, raw)
  expect(screen.getByText('designer.props.common.actionInvalidShape')).toBeInTheDocument()
  expect(fixture.onUpdate).not.toHaveBeenCalled()
  fixture.unchanged()
  fireEvent.click(
    screen.getByRole('button', { name: 'designer.props.common.replaceInvalidAction' })
  )
  const updated = fixture.updatedNode()
  expect(actionOf(entry, updated)).toStrictEqual({ actionType: 'class' })
  fixture.unchanged()
  fixture.rerender(updated)
  expect(screen.queryByText('designer.props.common.actionInvalidShape')).not.toBeInTheDocument()
  expect(fixture.onUpdate).toHaveBeenCalledTimes(1)
})

test('keeps unknown direction text when an unrelated mapping field is edited', () => {
  const mapping = {
    direction: 'future-direction',
    target: 'keptTarget',
    source: 'keptSource',
    dataType: 'review.Before',
    value: '',
    custom: { retained: true },
  }
  const fixture = mountAction('auto', { ...baseAction('auto'), mappings: [mapping] })
  const originalAction = actionOf('auto', fixture.node)
  expect(
    screen.queryByText('designer.props.common.actionMappingsInvalidShape')
  ).not.toBeInTheDocument()
  expect(fixture.onUpdate).not.toHaveBeenCalled()
  fixture.unchanged()

  fireEvent.change(screen.getByDisplayValue('review.Before'), { target: { value: 'review.After' } })

  const updated = fixture.updatedNode()
  expect(actionOf('auto', updated)).toStrictEqual({
    ...originalAction,
    mappings: [{ ...mapping, dataType: 'review.After' }],
  })
  fixture.unchanged()
  fixture.rerender(updated)
  expect(screen.getByDisplayValue('review.After')).toBeInTheDocument()
  expect(fixture.onUpdate).toHaveBeenCalledTimes(1)
})

test.each([
  {
    entry: 'auto' as const,
    patch: {
      className: '',
      mappings: [{ direction: 'input', target: '', source: 'requestId', value: '' }],
    },
  },
  { entry: 'bpmnScript' as const, patch: { language: '', source: '', mappings: [] } },
])(
  'keeps $entry string-valued incomplete drafts editable without normalization',
  ({ entry, patch }) => {
    const fixture = mountAction(entry, { ...baseAction(entry), ...patch })
    expect(
      screen.queryByText('designer.props.common.actionFieldsInvalidShape')
    ).not.toBeInTheDocument()
    expect(
      screen.queryByText('designer.props.common.actionMappingsInvalidShape')
    ).not.toBeInTheDocument()
    expect(fixture.onUpdate).not.toHaveBeenCalled()
    fixture.unchanged()
  }
)
