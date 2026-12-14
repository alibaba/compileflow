import { act, fireEvent, screen } from '@testing-library/react'
import { App } from 'antd'
import { Provider } from 'react-redux'
import { beforeEach, expect, it, vi } from 'vitest'

import { useAppSelector } from '@/app/hooks'
import { store, UndoActionCreators } from '@/app/store'
import { parseBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'
import { generateProcessXml } from '@/shared/processes/serialization/flowXml'
import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'
import type {
  TbbpmProcessDefinition,
  UnifiedProcessDefinition,
} from '@/shared/processes/types/flowDefinition'
import { renderWithAntd as render } from '@/test/renderWithAntd'

import { DesignerProvider } from '../../context'
import { loadOperateProcess, selectCurrentProcess } from '../../store/editorSlice'
import { selectHasPendingFieldDrafts } from '../../store/uiSlice'
import { validateDesignerProcess } from '../../validation/designerProcessValidation'
import EdgePropertiesPanel from '../EdgePropertiesPanel'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))

const flow: TbbpmProcessDefinition = {
  type: 'TBBPM',
  id: 'flow',
  code: 'flow',
  name: 'Flow',
  nodes: [
    { id: 'gateway', type: 'exclusive', position: { x: 0, y: 0 }, properties: {} },
    { id: 'end', type: 'end', position: { x: 100, y: 0 }, properties: {} },
    { id: 'fallback', type: 'end', position: { x: 100, y: 100 }, properties: {} },
  ],
  connections: [
    {
      id: 'conditional',
      sourceId: 'gateway',
      targetId: 'end',
      name: 'Approved',
      condition: 'amount > 0',
    },
    { id: 'fallback-edge', sourceId: 'gateway', targetId: 'fallback' },
  ],
}

function load(documentRequestId: string, definition: UnifiedProcessDefinition = flow) {
  store.dispatch(loadOperateProcess.pending(documentRequestId, 'flow'))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow: structuredClone(definition),
        operateProcessCode: 'flow',
        revision: '00000000-0000-4000-8000-000000000001',
        warnings: [],
      },
      documentRequestId,
      'flow'
    )
  )
}

function SelectedPanel() {
  const process = useAppSelector(selectCurrentProcess)
  return <EdgePropertiesPanel edge={process?.connections[0] ?? null} />
}

function mount() {
  return render(
    <Provider store={store}>
      <App>
        <DesignerProvider>
          <SelectedPanel />
        </DesignerProvider>
      </App>
    </Provider>
  )
}

beforeEach(() => {
  load('initial-document')
  store.dispatch(UndoActionCreators.clearHistory())
})

it.each([
  { field: 'name', label: 'designer.edge.name', original: 'Approved', next: 'Reviewed branch' },
  {
    field: 'condition',
    label: 'designer.edge.condition',
    original: 'amount > 0',
    next: 'amount > 100',
  },
] as const)(
  'protects an uncommitted $field and keeps one edit per undo step',
  ({ field, label, original, next }) => {
    mount()
    const input = screen.getByRole('textbox', { name: label })
    fireEvent.change(input, { target: { value: next } })
    expect(selectHasPendingFieldDrafts(store.getState())).toBe(true)
    expect(store.getState().editor.present.isModified).toBe(false)
    expect(store.getState().editor.present.currentProcess?.connections[0][field]).toBe(original)
    expect(store.getState().editor.past).toHaveLength(0)

    fireEvent.blur(input)
    expect(selectHasPendingFieldDrafts(store.getState())).toBe(false)
    expect(store.getState().editor.present.currentProcess?.connections[0][field]).toBe(next)
    expect(store.getState().editor.past).toHaveLength(1)
    act(() => {
      store.dispatch(UndoActionCreators.undo())
    })
    expect(store.getState().editor.present.currentProcess?.connections[0][field]).toBe(original)
    expect(input).toHaveValue(original)
  }
)

it('releases an edge field when its original value is restored without a commit', () => {
  mount()
  const input = screen.getByRole('textbox', { name: 'designer.edge.name' })
  fireEvent.change(input, { target: { value: 'Reviewed branch' } })
  fireEvent.change(input, { target: { value: 'Approved' } })
  expect(selectHasPendingFieldDrafts(store.getState())).toBe(false)
  expect(store.getState().editor.present.isModified).toBe(false)
  expect(store.getState().editor.past).toHaveLength(0)
})

it('does not retain a previous lifetime field when the same connection ID is reloaded', () => {
  mount()
  fireEvent.change(screen.getByRole('textbox', { name: 'designer.edge.name' }), {
    target: { value: 'Obsolete branch' },
  })
  act(() => load('replacement-document'))
  expect(selectHasPendingFieldDrafts(store.getState())).toBe(false)
  expect(screen.getByRole('textbox', { name: 'designer.edge.name' })).toHaveValue('Approved')
  expect(store.getState().editor.present.isModified).toBe(false)
})

it.each(['', '   ', '  amount > 50  '])(
  'renaming an edge leaves the original condition %j untouched',
  (condition) => {
    const document = structuredClone(flow)
    document.connections[0].condition = condition
    load('rename', document)
    mount()
    const input = screen.getByRole('textbox', { name: 'designer.edge.name' })
    fireEvent.change(input, { target: { value: 'Renamed' } })
    fireEvent.blur(input)
    const saved = selectCurrentProcess(store.getState())!
    const reopened = parseTbbpmXml(generateProcessXml(saved)).data!
    expect(reopened.connections[0]).toMatchObject({ name: 'Renamed', condition })
    expect(
      validateDesignerProcess(reopened).issues.some((issue) => issue.code === 'condition.blank')
    ).toBe(!condition.trim())
    expect(
      screen.queryByRole('button', { name: 'designer.edge.makeDefault' })
    ).not.toBeInTheDocument()
  }
)

it.each(['TBBPM', 'BPMN'] as const)(
  'only explicit default selection removes the %s condition',
  (type) => {
    const document: UnifiedProcessDefinition =
      type === 'TBBPM'
        ? structuredClone(flow)
        : {
            type: 'BPMN',
            id: 'flow',
            code: 'flow',
            name: 'Flow',
            nodes: flow.nodes.map((n) => ({
              ...n,
              properties: {},
              type: n.id === 'gateway' ? 'bpmn:ExclusiveGateway' : 'bpmn:EndEvent',
            })),
            connections: structuredClone(flow.connections),
          }
    document.connections[1].condition = 'amount < 0'
    load('set-default', document)
    mount()
    const input = screen.getByRole('textbox', { name: 'designer.edge.condition' })
    fireEvent.change(input, { target: { value: '' } })
    fireEvent.blur(input)
    const current = () => selectCurrentProcess(store.getState())!
    expect(current().connections[0].condition).toBe('')
    expect(
      validateDesignerProcess(current()).issues.some((issue) => issue.code === 'condition.blank')
    ).toBe(true)
    const parse = type === 'TBBPM' ? parseTbbpmXml : parseBpmnXml
    expect(parse(generateProcessXml(current())).data!.connections[0].condition).toBe('')
    fireEvent.click(screen.getByRole('button', { name: 'designer.edge.makeDefault' }))
    const reopened = parse(generateProcessXml(current())).data!
    expect(reopened.connections[0].condition).toBeUndefined()
    if (reopened.type === 'BPMN') expect(reopened.nodes[0].properties.default).toBe('conditional')
    expect(screen.getByText('designer.edge.defaultBranch')).toBeInTheDocument()
    act(() => {
      store.dispatch(UndoActionCreators.undo())
    })
    expect(current().connections[0].condition).toBe('')
    expect(screen.getByRole('button', { name: 'designer.edge.makeDefault' })).toBeInTheDocument()
  }
)
