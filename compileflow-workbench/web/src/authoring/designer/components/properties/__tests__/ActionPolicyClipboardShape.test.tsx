import { cleanup, fireEvent, screen } from '@testing-library/react'
import { Provider } from 'react-redux'
import { afterEach, expect, test, vi } from 'vitest'

import { store } from '@/app/store'
import type { ActionDefinition } from '@/shared/processes/types/action'
import type {
  BpmnNode,
  ProcessNode,
  UnifiedProcessDefinition,
} from '@/shared/processes/types/flowDefinition'
import type { TbbpmNode } from '@/shared/processes/types/tbbpm'
import { renderWithAntd } from '@/test/renderWithAntd'

import { parseClipboardData } from '../../../hooks/clipboardData'
import { loadOperateProcess } from '../../../store/editorSlice'
import { validateDesignerProcess } from '../../../validation/designerProcessValidation'
import { ActionPolicyFields } from '../ActionPolicyFields'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))

afterEach(cleanup)

const malformed = [
  { shape: 'null', raw: null },
  { shape: 'array', raw: [] },
  { shape: 'text', raw: 'invalid-policy' },
  { shape: 'number', raw: 42 },
  { shape: 'zero', raw: 0 },
  { shape: 'false', raw: false },
] as const
const cases = (['effectPolicy', 'invocationPolicy'] as const).flatMap((kind) =>
  malformed.map((item) => ({ kind, ...item }))
)
let nextRequest = 0

function parsedCase(
  kind: 'effectPolicy' | 'invocationPolicy',
  raw: unknown,
  modelType: 'TBBPM' | 'BPMN' = 'TBBPM'
) {
  const parsed = parseClipboardData(
    JSON.stringify({
      modelType,
      timestamp: Date.now(),
      nodes: [
        {
          id: 'work',
          type: modelType === 'TBBPM' ? 'autoTask' : 'bpmn:ServiceTask',
          position: { x: 0, y: 0 },
          properties: {
            action: {
              actionType: 'class',
              className: 'example.Send',
              execution: kind === 'effectPolicy' ? 'effect' : 'replayable',
              [kind]: raw,
            },
          },
        },
      ],
      connections: [],
      messages: [],
    })
  )
  expect(parsed).not.toBeNull()
  const node = parsed!.nodes[0] as ProcessNode
  const action = node.properties.action as ActionDefinition
  expect(action[kind]).toEqual(raw)
  const common = {
    id: 'raw-policy',
    code: 'review.raw.policy',
    name: 'Raw policy',
    connections: [],
    variables: [],
  }
  const flow: UnifiedProcessDefinition =
    modelType === 'TBBPM'
      ? { ...common, type: modelType, nodes: [node as TbbpmNode] }
      : { ...common, type: modelType, nodes: [node as BpmnNode] }
  return { node, action, flow }
}

test.each(cases)(
  'renders clipboard $kind $shape as an unchanged removable invalid draft',
  ({ kind, raw }) => {
    const { node, action, flow } = parsedCase(kind, raw)
    const requestId = `policy-shape-${++nextRequest}`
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
    const original = structuredClone(action)
    const onChange = vi.fn()
    const view = renderWithAntd(
      <Provider store={store}>
        <ActionPolicyFields node={node} action={action} onChange={onChange} />
      </Provider>
    )
    const toggle = screen.getByRole('switch', {
      name: `designer.props.common.${kind}Enabled`,
    })
    expect(toggle).toBeChecked()
    expect(toggle).toBeEnabled()
    expect(view.container.querySelector('.ant-form-item-has-error')).not.toBeNull()
    expect(onChange).not.toHaveBeenCalled()
    expect(action).toEqual(original)
    fireEvent.click(toggle)
    expect(onChange).toHaveBeenCalledTimes(1)
    expect(onChange).toHaveBeenLastCalledWith({ ...action, [kind]: undefined })
    expect(action).toEqual(original)
    expect(store.getState().editor.present.currentProcess?.nodes[0]?.properties.action).toEqual(
      original
    )
  }
)

const validationCases = (['TBBPM', 'BPMN'] as const).flatMap((modelType) =>
  cases.map((item) => ({ modelType, ...item }))
)

test.each(validationCases)(
  'reports $modelType clipboard $kind $shape without throwing or mutating the draft',
  ({ modelType, kind, raw }) => {
    const { flow } = parsedCase(kind, raw, modelType)
    const original = structuredClone(flow)
    let result: ReturnType<typeof validateDesignerProcess> | undefined
    expect(() => {
      result = validateDesignerProcess(flow)
    }).not.toThrow()
    expect(result?.issues).toContainEqual(
      expect.objectContaining({
        code:
          modelType === 'BPMN' && kind === 'invocationPolicy'
            ? 'bpmn.invocationPolicy.invalid'
            : `${kind}.invalid`,
        nodeIds: ['work'],
      })
    )
    expect(flow).toEqual(original)
  }
)

const reconcileBase = {
  actionType: 'class',
  className: 'example.Lookup',
  method: 'lookup',
}
const requestInput = {
  source: 'requestId',
  target: 'lookupId',
  dataType: 'java.lang.String',
}
const invalidReconcileActions = [
  { shape: 'null action', raw: null },
  { shape: 'array action', raw: [] },
  { shape: 'object inputs', raw: { ...reconcileBase, inputs: {} } },
  { shape: 'null input', raw: { ...reconcileBase, inputs: [null] } },
  ...(['source', 'target', 'dataType', 'metadata'] as const).map((field) => ({
    shape: `object input ${field}`,
    raw: {
      ...reconcileBase,
      inputs: [{ ...requestInput, [field]: { toString: null } }],
    },
  })),
  {
    shape: 'object class name',
    raw: { ...reconcileBase, className: { toString: null } },
  },
]

function renderReconcileCase(raw: unknown) {
  const { node, action, flow } = parsedCase('effectPolicy', {
    recovery: 'reconcile',
    maxAttempts: 1,
    maxReconcileAttempts: 1,
    recoveryDelay: 'PT1S',
    reconcileAction: raw,
  })
  const requestId = `reconcile-shape-${++nextRequest}`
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
  const original = structuredClone(action)
  const onChange = vi.fn()
  const view = renderWithAntd(
    <Provider store={store}>
      <ActionPolicyFields node={node} action={action} onChange={onChange} />
    </Provider>
  )
  return { node, action, original, onChange, view }
}

test.each(invalidReconcileActions)(
  'keeps clipboard reconcile $shape until the author explicitly removes the action',
  ({ raw }) => {
    const { node, action, original, onChange, view } = renderReconcileCase(raw)
    expect(
      screen.getByText('designer.props.common.reconcileActionInvalidShape')
    ).toBeInTheDocument()
    expect(onChange).not.toHaveBeenCalled()
    expect(action).toEqual(original)
    expect(store.getState().editor.present.currentProcess?.nodes[0]?.properties.action).toEqual(
      original
    )

    fireEvent.click(
      screen.getByRole('button', {
        name: 'designer.props.common.removeInvalidReconcileAction',
      })
    )

    const updated = {
      ...action,
      effectPolicy: { ...action.effectPolicy, reconcileAction: undefined },
    }
    expect(onChange).toHaveBeenCalledTimes(1)
    expect(onChange).toHaveBeenLastCalledWith(updated)
    expect(updated.effectPolicy.recovery).toBe('reconcile')
    expect(action).toEqual(original)
    expect(store.getState().editor.present.currentProcess?.nodes[0]?.properties.action).toEqual(
      original
    )

    view.rerender(
      <Provider store={store}>
        <ActionPolicyFields node={node} action={updated} onChange={onChange} />
      </Provider>
    )
    expect(
      screen.queryByText('designer.props.common.reconcileActionInvalidShape')
    ).not.toBeInTheDocument()
    expect(onChange).toHaveBeenCalledTimes(1)
  }
)

test.each([
  { shape: 'no inputs', raw: reconcileBase },
  {
    shape: 'generated effect ID input',
    raw: {
      ...reconcileBase,
      inputs: [{ metadata: 'effectId', target: 'lookupId', dataType: 'java.lang.String' }],
    },
  },
])('renders clipboard reconcile $shape without changing the draft', ({ shape, raw }) => {
  const { action, original, onChange } = renderReconcileCase(raw)
  expect(
    screen.queryByText('designer.props.common.reconcileActionInvalidShape')
  ).not.toBeInTheDocument()
  expect(screen.getByDisplayValue('example.Lookup')).toBeInTheDocument()
  if (shape === 'generated effect ID input') {
    expect(screen.getByDisplayValue('lookupId')).toBeInTheDocument()
  }
  expect(onChange).not.toHaveBeenCalled()
  expect(action).toEqual(original)
  expect(store.getState().editor.present.currentProcess?.nodes[0]?.properties.action).toEqual(
    original
  )
})
