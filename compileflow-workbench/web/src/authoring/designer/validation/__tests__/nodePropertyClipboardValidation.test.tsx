import { fireEvent, screen } from '@testing-library/react'
import { App } from 'antd'
import { Provider } from 'react-redux'
import { afterEach, expect, it, vi } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'
import { renderWithAntd } from '@/test/renderWithAntd'

import { DESIGNER_CLIPBOARD_KEY, parseClipboardData } from '../../hooks/clipboardData'
import { clearDesignerClipboard } from '../../hooks/clipboardStorage'
import { useClipboard } from '../../hooks/useClipboard'
import { loadOperateProcess } from '../../store/editorSlice'
import { validateDesignerProcess } from '../designerProcessValidation'
import { ValidationLevel } from '../ProcessTopologyValidator'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))

afterEach(() => clearDesignerClipboard())

function PasteButton({ scopeId }: { scopeId?: string }) {
  const { pasteNodes, pasteIntoScope } = useClipboard()
  return (
    <button onClick={() => (scopeId ? pasteIntoScope(scopeId) : pasteNodes())}>Paste node</button>
  )
}

const malformed = [
  { name: 'null', value: null },
  { name: 'number', value: 42 },
  { name: 'object', value: { toString: null } },
  { name: 'array', value: ['PT1S'] },
]

interface ClipboardCase {
  name: string
  modelType: 'TBBPM' | 'BPMN'
  nodeType: string
  properties: Record<string, unknown>
  code?: string
}

const cases: ClipboardCase[] = [
  {
    name: 'ReceiveTask valid messageRef',
    modelType: 'BPMN',
    nodeType: 'bpmn:ReceiveTask',
    properties: { messageRef: 'reply' },
  },
  {
    name: 'CallActivity valid calledElement',
    modelType: 'BPMN',
    nodeType: 'bpmn:CallActivity',
    properties: { calledElement: 'child', version: 'v1' },
  },
  ...['break', 'continue'].map((nodeType) => ({
    name: `${nodeType} mutating condition`,
    modelType: 'TBBPM' as const,
    nodeType,
    properties: { condition: 'counter++ > 0' },
    code: 'condition.directMutation',
  })),

  ...['duration', 'durationExpression', 'wakeAt', 'wakeAtExpression'].flatMap((field) =>
    malformed.map(({ name, value }) => ({
      name: `Timer ${field}: ${name}`,
      modelType: 'TBBPM' as const,
      nodeType: 'timerTask',
      properties: { [field]: value },
      code: 'timerTask.schedule',
    }))
  ),
  ...['break', 'continue'].flatMap((nodeType) =>
    malformed.map(({ name, value }) => ({
      name: `${nodeType} condition: ${name}`,
      modelType: 'TBBPM' as const,
      nodeType,
      properties: { condition: value },
      code: 'condition.invalidType',
    }))
  ),
  ...malformed.map(({ name, value }) => ({
    name: `ReceiveTask messageRef: ${name}`,
    modelType: 'BPMN' as const,
    nodeType: 'bpmn:ReceiveTask',
    properties: { messageRef: value },
    code: 'bpmn.receiveTask.missingMessageRef',
  })),
  ...malformed.map(({ name, value }) => ({
    name: `CallActivity calledElement: ${name}`,
    modelType: 'BPMN' as const,
    nodeType: 'bpmn:CallActivity',
    properties: { calledElement: value, version: 'v1' },
    code:
      value === null
        ? 'bpmn.callActivity.missingCalledElement'
        : 'bpmn.callActivity.invalidCalledElement',
  })),
  ...[
    { duration: 'PT1S' },
    { durationExpression: 'delay' },
    { wakeAt: '2026-11-30T08:00:00Z' },
    { wakeAtExpression: 'wakeAt' },
  ].map((properties) => ({
    name: `Timer valid ${Object.keys(properties)[0]}`,
    modelType: 'TBBPM' as const,
    nodeType: 'timerTask',
    properties,
  })),
  ...['break', 'continue'].flatMap((nodeType) =>
    [undefined, '', '   ', 'ready'].map((condition) => ({
      name: `${nodeType} optional condition: ${String(condition)}`,
      modelType: 'TBBPM' as const,
      nodeType,
      properties: condition === undefined ? {} : { condition },
      code: condition !== undefined && !condition.trim() ? 'condition.blank' : undefined,
    }))
  ),
]

it.each(cases)(
  'reports pasted $name without throwing or rewriting authored fields',
  ({ modelType, nodeType, properties, code }) => {
    clearDesignerClipboard()
    const loopControl = nodeType === 'break' || nodeType === 'continue'
    const common = {
      id: 'clipboard-validation',
      code: 'clipboard-validation',
      name: 'Clipboard validation',
      nodes: [],
      connections: [],
      messages: [{ id: 'reply', name: 'reply.ready' }],
    }
    const initial: UnifiedProcessDefinition =
      modelType === 'BPMN'
        ? { ...common, type: 'BPMN' }
        : {
            ...common,
            type: 'TBBPM',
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
          }
    store.dispatch(loadOperateProcess.pending(initial.id, initial.code))
    store.dispatch(
      loadOperateProcess.fulfilled(
        {
          flow: initial,
          operateProcessCode: initial.code,
          revision: '00000000-0000-4000-8000-000000000003',
          warnings: [],
        },
        initial.id,
        initial.code
      )
    )
    store.dispatch(UndoActionCreators.clearHistory())
    const raw = JSON.stringify({
      modelType,
      timestamp: Date.now(),
      nodes: [{ id: 'node', type: nodeType, position: { x: 0, y: 0 }, properties }],
      connections: [],
      messages: [],
    })
    expect(parseClipboardData(raw)?.nodes).toHaveLength(1)
    sessionStorage.setItem(DESIGNER_CLIPBOARD_KEY, raw)
    const view = renderWithAntd(
      <Provider store={store}>
        <App>
          <PasteButton scopeId={loopControl ? 'loop' : undefined} />
        </App>
      </Provider>
    )
    fireEvent.click(screen.getByText('Paste node'))
    const flow = store.getState().editor.present.currentProcess
    if (!flow || flow.type !== modelType) throw new Error('Expected pasted process')
    expect(flow.nodes).toHaveLength(loopControl ? 2 : 1)
    const node = flow.nodes[flow.nodes.length - 1]
    expect(node.parentId).toBe(loopControl ? 'loop' : undefined)
    expect(node.id).not.toBe('node')
    expect(node.properties).toEqual(properties)
    const before = structuredClone(flow)
    view.unmount()

    const validation = validateDesignerProcess(flow)
    const issues = validation.issues.filter(
      (issue) =>
        issue.code?.startsWith('timerTask.') ||
        issue.code?.startsWith('condition.') ||
        issue.code?.startsWith('bpmn.receiveTask.') ||
        issue.code?.startsWith('bpmn.callActivity.')
    )
    expect(issues).toEqual(
      code
        ? [expect.objectContaining({ code, level: ValidationLevel.ERROR, nodeIds: [node.id] })]
        : []
    )
    expect(store.getState().editor.present.currentProcess).toEqual(before)
  }
)
