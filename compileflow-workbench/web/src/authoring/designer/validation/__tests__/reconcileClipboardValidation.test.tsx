import { fireEvent, screen } from '@testing-library/react'
import { App } from 'antd'
import { Provider } from 'react-redux'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import { EFFECT_RECOVERY_PLAN_TYPE } from '@/shared/processes/types/effectPolicy'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'
import { renderWithAntd } from '@/test/renderWithAntd'

import { DESIGNER_CLIPBOARD_KEY, parseClipboardData } from '../../hooks/clipboardData'
import { clearDesignerClipboard } from '../../hooks/clipboardStorage'
import { useClipboard } from '../../hooks/useClipboard'
import { loadOperateProcess } from '../../store/editorSlice'
import { validateDesignerProcess } from '../designerProcessValidation'
import { ValidationLevel } from '../ProcessTopologyValidator'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))

beforeEach(() => {
  clearDesignerClipboard()
  const process: UnifiedProcessDefinition = {
    id: 'reconcile-clipboard',
    code: 'reconcile-clipboard',
    name: 'Reconcile clipboard',
    type: 'TBBPM',
    nodes: [],
    connections: [],
    variables: [{ name: 'orderId', type: 'java.lang.String', inOutType: 'param' }],
  }
  store.dispatch(loadOperateProcess.pending(process.id, process.code))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow: process,
        operateProcessCode: process.code,
        revision: '00000000-0000-4000-8000-000000000001',
        warnings: [],
      },
      process.id,
      process.code
    )
  )
  store.dispatch(UndoActionCreators.clearHistory())
})

afterEach(() => clearDesignerClipboard())

function PasteButton() {
  const { pasteNodes } = useClipboard()
  return <button onClick={pasteNodes}>Paste Effect</button>
}

const sourceInput = { source: 'requestId', target: 'lookupId', dataType: 'java.lang.String' }
const malformedValues = [
  { name: 'null', value: null },
  { name: 'number', value: 42 },
  { name: 'object', value: { toString: null } },
]
const cases: Array<{ name: string; input: Record<string, unknown>; invalid: boolean }> = [
  ...['dataType', 'target', 'source'].flatMap((field) =>
    malformedValues.map(({ name, value }) => ({
      name: `${field}: ${name}`,
      input: { ...sourceInput, [field]: value },
      invalid: true,
    }))
  ),
  {
    name: 'generated ID with a numeric dataType',
    input: { metadata: 'effectId', target: 'lookupId', dataType: 42 },
    invalid: true,
  },
  {
    name: 'non-coercible metadata object',
    input: {
      metadata: { toString: null },
      target: 'lookupId',
      dataType: 'java.lang.String',
    },
    invalid: true,
  },
  { name: 'valid request field', input: sourceInput, invalid: false },
  {
    name: 'valid generated ID',
    input: { metadata: 'effectId', target: 'lookupId', dataType: 'java.lang.String' },
    invalid: false,
  },
]

it.each(cases)(
  'validates a real pasted Reconcile input with $name without rewriting it',
  ({ input, invalid }) => {
    const properties = {
      action: {
        actionType: 'class',
        className: 'example.Send',
        method: 'send',
        execution: 'effect',
        mappings: [
          {
            direction: 'input',
            source: 'orderId',
            target: 'requestId',
            dataType: 'java.lang.String',
          },
        ],
        effectPolicy: {
          recovery: 'reconcile',
          maxAttempts: 1,
          maxReconcileAttempts: 1,
          recoveryDelay: 'PT1S',
          reconcileAction: {
            actionType: 'class',
            className: 'example.Lookup',
            method: 'lookup',
            inputs: [input],
          },
        },
      },
    }
    const raw = JSON.stringify({
      modelType: 'TBBPM',
      timestamp: Date.now(),
      nodes: [{ id: 'effect', type: 'autoTask', position: { x: 0, y: 0 }, properties }],
      connections: [],
      messages: [],
    })
    expect(parseClipboardData(raw)?.nodes).toHaveLength(1)
    sessionStorage.setItem(DESIGNER_CLIPBOARD_KEY, raw)
    const view = renderWithAntd(
      <Provider store={store}>
        <App>
          <PasteButton />
        </App>
      </Provider>
    )
    fireEvent.click(screen.getByText('Paste Effect'))
    const process = store.getState().editor.present.currentProcess
    if (!process || process.type !== 'TBBPM') throw new Error('Expected the pasted TBBPM process')
    expect(process.nodes).toHaveLength(1)
    const node = process.nodes[0]
    expect(node.type).toBe('autoTask')
    expect(node.id).not.toBe('effect')
    expect(node.position).toEqual({ x: 50, y: 50 })
    expect(node.properties).toEqual(properties)
    const pastedState = structuredClone(process)
    view.unmount()

    const validation = validateDesignerProcess(process)
    const actionIssues = validation.issues.filter(
      (issue) => issue.code?.startsWith('effectPolicy.') || issue.code?.startsWith('action.')
    )
    expect(actionIssues).toEqual(
      invalid
        ? [
            expect.objectContaining({
              code: 'effectPolicy.invalid',
              level: ValidationLevel.ERROR,
              nodeIds: [node.id],
            }),
          ]
        : []
    )
    expect(store.getState().editor.present.currentProcess).toEqual(pastedState)
  }
)

const actionEntries = [
  { name: 'TBBPM autoTask', modelType: 'TBBPM', nodeType: 'autoTask' },
  { name: 'TBBPM scriptTask', modelType: 'TBBPM', nodeType: 'scriptTask' },
  { name: 'BPMN ServiceTask', modelType: 'BPMN', nodeType: 'bpmn:ServiceTask' },
  { name: 'BPMN ScriptTask', modelType: 'BPMN', nodeType: 'bpmn:ScriptTask' },
] as const

const requestMapping = {
  direction: 'input',
  source: 'orderId',
  target: 'requestId',
  dataType: 'java.lang.String',
}
const reconcileInvocation = {
  actionType: 'class',
  className: 'example.Lookup',
  method: 'lookup',
}
const validAdapter = { ...reconcileInvocation, inputs: [sourceInput] }
const shapeCases: Array<{
  name: string
  field: 'reconcileAction' | 'mappings'
  value: unknown
  codes: string[]
}> = [
  ...[
    { name: 'null adapter', value: null },
    { name: 'false adapter', value: false },
    { name: 'numeric adapter', value: 42 },
    { name: 'array adapter', value: [] },
    { name: 'inputs object', value: { ...reconcileInvocation, inputs: {} } },
    { name: 'inputs null', value: { ...reconcileInvocation, inputs: null } },
    { name: 'null input element', value: { ...reconcileInvocation, inputs: [null] } },
    { name: 'array input element', value: { ...reconcileInvocation, inputs: [[]] } },
    { name: 'non-string method', value: { ...validAdapter, method: { toString: null } } },
  ].map(({ name, value }) => ({
    name,
    field: 'reconcileAction' as const,
    value,
    codes: ['effectPolicy.invalid'],
  })),
  {
    name: 'adapter without inputs',
    field: 'reconcileAction',
    value: reconcileInvocation,
    codes: [],
  },
  {
    name: 'adapter with empty inputs',
    field: 'reconcileAction',
    value: { ...reconcileInvocation, inputs: [] },
    codes: [],
  },
  {
    name: 'adapter with valid inputs',
    field: 'reconcileAction',
    value: validAdapter,
    codes: [],
  },
  ...[
    { name: 'mappings object', value: {} },
    { name: 'null mapping element', value: [null] },
  ].map(({ name, value }) => ({
    name,
    field: 'mappings' as const,
    value,
    codes: ['effectPolicy.invalid', '{dialect}.mapping.incomplete'],
  })),
  {
    name: 'Action input metadata object',
    field: 'mappings',
    value: [
      requestMapping,
      {
        direction: 'input',
        metadata: { toString: null },
        target: 'operationId',
        dataType: 'java.lang.String',
      },
    ],
    codes: ['effectPolicy.invalid', '{dialect}.mapping.incomplete'],
  },
  {
    name: 'Action input metadata effectId control',
    field: 'mappings',
    value: [
      requestMapping,
      {
        direction: 'input',
        metadata: 'effectId',
        target: 'operationId',
        dataType: 'java.lang.String',
      },
    ],
    codes: [],
  },
  {
    name: 'Action input metadata unknown string control',
    field: 'mappings',
    value: [
      requestMapping,
      {
        direction: 'input',
        metadata: 'unknownMetadata',
        target: 'operationId',
        dataType: 'java.lang.String',
      },
    ],
    codes: ['effectPolicy.invalid'],
  },
  {
    name: 'empty String literal mapping',
    field: 'mappings',
    value: [{ direction: 'input', target: 'requestId', dataType: 'java.lang.String', value: '' }],
    codes: [],
  },
  {
    name: 'duplicate mapping diagnostic',
    field: 'mappings',
    value: [requestMapping, requestMapping],
    codes: ['{dialect}.mapping.duplicate'],
  },
  {
    name: 'source and literal conflict diagnostic',
    field: 'mappings',
    value: [{ ...requestMapping, value: 'literal' }],
    codes: ['mapping.inapplicableValue'],
  },
]

function loadShapeProcess(modelType: 'TBBPM' | 'BPMN'): void {
  const definition = {
    id: 'reconcile-shape-clipboard',
    code: 'reconcile-shape-clipboard',
    name: 'Reconcile shape clipboard',
    nodes: [],
    connections: [],
    variables: [
      { name: 'orderId', type: 'java.lang.String', inOutType: 'param' as const },
      { name: 'plan', type: EFFECT_RECOVERY_PLAN_TYPE, inOutType: 'inner' as const },
    ],
  }
  const process: UnifiedProcessDefinition =
    modelType === 'BPMN' ? { ...definition, type: 'BPMN' } : { ...definition, type: 'TBBPM' }
  store.dispatch(loadOperateProcess.pending(process.id, process.code))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow: process,
        operateProcessCode: process.code,
        revision: '00000000-0000-4000-8000-000000000002',
        warnings: [],
      },
      process.id,
      process.code
    )
  )
  store.dispatch(UndoActionCreators.clearHistory())
}

describe.each(actionEntries)('$name clipboard shape validation', ({ modelType, nodeType }) => {
  it.each(shapeCases)('validates $name without rewriting it', ({ field, value, codes }) => {
    loadShapeProcess(modelType)
    const mappings = field === 'mappings' ? value : [requestMapping]
    const effectPolicy = {
      recoveryPlanVariable: 'plan',
      reconcileAction: field === 'reconcileAction' ? value : validAdapter,
    }
    const invocation =
      nodeType === 'scriptTask'
        ? { actionType: 'script', language: 'qlexpress', source: 'return null;' }
        : { actionType: 'class', className: 'example.Send', method: 'send' }
    const properties =
      nodeType === 'bpmn:ScriptTask'
        ? {
            scriptFormat: 'qlexpress',
            script: 'return null;',
            execution: 'effect',
            mappings,
            effectPolicy,
          }
        : { action: { ...invocation, execution: 'effect', mappings, effectPolicy } }
    const raw = JSON.stringify({
      modelType,
      timestamp: Date.now(),
      nodes: [{ id: 'effect', type: nodeType, position: { x: 0, y: 0 }, properties }],
      connections: [],
      messages: [],
    })
    expect(parseClipboardData(raw)?.nodes).toHaveLength(1)
    sessionStorage.setItem(DESIGNER_CLIPBOARD_KEY, raw)
    const view = renderWithAntd(
      <Provider store={store}>
        <App>
          <PasteButton />
        </App>
      </Provider>
    )
    fireEvent.click(screen.getByText('Paste Effect'))
    const process = store.getState().editor.present.currentProcess
    if (!process || process.type !== modelType) throw new Error('Expected the pasted process')
    expect(process.nodes).toHaveLength(1)
    const node = process.nodes[0]
    expect(node.type).toBe(nodeType)
    expect(node.id).not.toBe('effect')
    expect(node.position).toEqual({ x: 50, y: 50 })
    expect(node.properties).toEqual(properties)
    const pastedState = structuredClone(process)
    view.unmount()

    const validation = validateDesignerProcess(process)
    const dialect = modelType === 'BPMN' ? 'bpmn' : 'tbbpm'
    const actionIssues = validation.issues.filter(
      (issue) =>
        issue.code?.startsWith('effectPolicy.') ||
        issue.code?.startsWith('action.') ||
        issue.code?.startsWith('mapping.') ||
        issue.code?.startsWith(`${dialect}.mapping.`)
    )
    expect(actionIssues.map((issue) => issue.code).sort()).toEqual(
      codes.map((code) => code.replace('{dialect}', dialect)).sort()
    )
    for (const issue of actionIssues) {
      expect(issue).toEqual(
        expect.objectContaining({ level: ValidationLevel.ERROR, nodeIds: [node.id] })
      )
    }
    expect(store.getState().editor.present.currentProcess).toEqual(pastedState)
  })
})

interface PrimaryClipboardCase {
  name: string
  modelType: 'TBBPM' | 'BPMN'
  nodeType: (typeof actionEntries)[number]['nodeType']
  properties: Record<string, unknown>
  codes: string[]
}

const primaryClassCases: Array<{ name: string; action: unknown; codes: string[] }> = [
  { name: 'array action', action: [], codes: ['action.missingType'] },
  {
    name: 'object action type',
    action: { actionType: { toString: null } },
    codes: ['action.unsupportedType'],
  },
  {
    name: 'numeric class name',
    action: { actionType: 'class', className: 42, method: 'send' },
    codes: ['action.invalidClass'],
  },
  {
    name: 'null method',
    action: { actionType: 'class', className: 'example.Send', method: null },
    codes: ['action.invalidMethod'],
  },
  {
    name: 'object bean name',
    action: { actionType: 'bean', bean: { toString: null }, className: 'example.Send' },
    codes: ['action.invalidBean'],
  },
  {
    name: 'missing class name',
    action: { actionType: 'class', className: null },
    codes: ['action.missingClass'],
  },
  {
    name: 'valid class with default method',
    action: { actionType: 'class', className: 'example.Send' },
    codes: [],
  },
  {
    name: 'valid bean with default method',
    action: { actionType: 'bean', bean: 'sender', className: 'example.Send' },
    codes: [],
  },
]

const primaryScriptCases: Array<{
  name: string
  language: unknown
  source: unknown
  codes: string[]
  bpmnCodes?: string[]
}> = [
  {
    name: 'object script language',
    language: { toString: null },
    source: 'return null;',
    codes: ['action.invalidScriptLanguage'],
  },
  {
    name: 'array script source',
    language: 'qlexpress',
    source: [],
    codes: ['action.missingScriptSource'],
  },
  {
    name: 'missing script language',
    language: null,
    source: 'return null;',
    codes: ['action.missingScriptLanguage'],
    bpmnCodes: ['bpmn.scriptTask.missingScriptFormat'],
  },
  {
    name: 'missing script source',
    language: 'qlexpress',
    source: null,
    codes: ['action.missingScriptSource'],
    bpmnCodes: ['bpmn.scriptTask.missingScript'],
  },
  {
    name: 'valid script',
    language: 'qlexpress',
    source: 'return null;',
    codes: [],
  },
]

const primaryExecutionCases: Array<{ name: string; execution: unknown; codes: string[] }> = [
  { name: 'unknown execution', execution: 'future-mode', codes: ['action.invalidExecution'] },
  { name: 'empty execution', execution: '', codes: ['action.invalidExecution'] },
  { name: 'padded execution', execution: ' effect ', codes: ['action.invalidExecution'] },
  { name: 'null execution', execution: null, codes: ['action.invalidExecution'] },
  {
    name: 'object execution',
    execution: { toString: null },
    codes: ['action.invalidExecution'],
  },
  { name: 'default execution', execution: undefined, codes: [] },
  { name: 'replayable execution', execution: 'replayable', codes: [] },
  { name: 'effect execution', execution: 'effect', codes: [] },
]

const primaryClipboardCases: PrimaryClipboardCase[] = [
  ...actionEntries.flatMap((entry) =>
    primaryExecutionCases.map(({ name, execution, codes }) => {
      const executionField = execution === undefined ? {} : { execution }
      const invocation =
        entry.nodeType === 'scriptTask'
          ? { actionType: 'script', language: 'qlexpress', source: 'return null;' }
          : { actionType: 'class', className: 'example.Send', method: 'send' }
      return {
        ...entry,
        name: `${entry.name}: ${name}`,
        properties:
          entry.nodeType === 'bpmn:ScriptTask'
            ? { scriptFormat: 'qlexpress', script: 'return null;', ...executionField }
            : { action: { ...invocation, ...executionField } },
        codes,
      }
    })
  ),
  ...actionEntries
    .filter(({ nodeType }) => nodeType === 'autoTask' || nodeType === 'bpmn:ServiceTask')
    .flatMap((entry) =>
      primaryClassCases.map(({ name, action, codes }) => ({
        ...entry,
        name: `${entry.name}: ${name}`,
        properties: { action },
        codes,
      }))
    ),
  ...actionEntries
    .filter(({ nodeType }) => nodeType === 'scriptTask' || nodeType === 'bpmn:ScriptTask')
    .flatMap((entry) =>
      primaryScriptCases.map(({ name, language, source, codes, bpmnCodes }) => ({
        ...entry,
        name: `${entry.name}: ${name}`,
        properties:
          entry.nodeType === 'bpmn:ScriptTask'
            ? { scriptFormat: language, script: source }
            : { action: { actionType: 'script', language, source } },
        codes: entry.modelType === 'BPMN' ? [...codes, ...(bpmnCodes ?? [])] : codes,
      }))
    ),
  {
    name: 'TBBPM scriptTask: missing action type',
    modelType: 'TBBPM',
    nodeType: 'scriptTask',
    properties: { action: {} },
    codes: ['action.missingType', 'scriptTask.unsupportedActionType'],
  },
  {
    name: 'TBBPM scriptTask: object action type',
    modelType: 'TBBPM',
    nodeType: 'scriptTask',
    properties: { action: { actionType: { toString: null } } },
    codes: ['action.unsupportedType', 'scriptTask.unsupportedActionType'],
  },
]

it.each(primaryClipboardCases)(
  'validates pasted primary $name without throwing or rewriting it',
  ({ modelType, nodeType, properties, codes }) => {
    loadShapeProcess(modelType)
    const raw = JSON.stringify({
      modelType,
      timestamp: Date.now(),
      nodes: [{ id: 'primary', type: nodeType, position: { x: 0, y: 0 }, properties }],
      connections: [],
      messages: [],
    })
    expect(parseClipboardData(raw)?.nodes).toHaveLength(1)
    sessionStorage.setItem(DESIGNER_CLIPBOARD_KEY, raw)
    const view = renderWithAntd(
      <Provider store={store}>
        <App>
          <PasteButton />
        </App>
      </Provider>
    )
    fireEvent.click(screen.getByText('Paste Effect'))
    const process = store.getState().editor.present.currentProcess
    if (!process || process.type !== modelType) throw new Error('Expected the pasted process')
    expect(process.nodes).toHaveLength(1)
    const node = process.nodes[0]
    expect(node.type).toBe(nodeType)
    expect(node.id).not.toBe('primary')
    expect(node.position).toEqual({ x: 50, y: 50 })
    expect(node.properties).toEqual(properties)
    const pastedState = structuredClone(process)
    view.unmount()

    const validation = validateDesignerProcess(process)
    const actionIssues = validation.issues.filter(
      (issue) =>
        issue.code?.startsWith('action.') ||
        issue.code?.startsWith('scriptTask.') ||
        issue.code?.startsWith('bpmn.scriptTask.')
    )
    expect(actionIssues.map((issue) => issue.code).sort()).toEqual([...codes].sort())
    for (const issue of actionIssues) {
      expect(issue).toEqual(
        expect.objectContaining({ level: ValidationLevel.ERROR, nodeIds: [node.id] })
      )
      expect(
        Object.values(issue.params ?? {}).every(
          (value) => typeof value === 'string' || typeof value === 'number'
        )
      ).toBe(true)
    }
    expect(store.getState().editor.present.currentProcess).toEqual(pastedState)
  }
)
