import { act, fireEvent, screen } from '@testing-library/react'
import { App } from 'antd'
import { Provider } from 'react-redux'
import { beforeEach, expect, it, vi } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import type { BpmnProcessDefinition } from '@/shared/processes/types/flowDefinition'
import { renderWithAntd as render } from '@/test/renderWithAntd'

import { loadOperateProcess } from '../../../store/editorSlice'
import { selectHasPendingFieldDrafts, selectNode } from '../../../store/uiSlice'
import BpmnPropertiesPanel from '../../BpmnPropertiesPanel'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('@/shared/components/LazyMonacoEditor', () => ({ MonacoEditor: () => null }))

const flow: BpmnProcessDefinition = {
  type: 'BPMN',
  id: 'flow',
  code: 'flow',
  name: 'Flow',
  messages: [{ id: 'message_1', name: 'order.confirmed' }],
  nodes: [
    {
      id: 'receive',
      type: 'bpmn:ReceiveTask',
      position: { x: 0, y: 0 },
      properties: { messageRef: 'message_1' },
    },
  ],
  connections: [],
}

function load(documentRequestId: string) {
  store.dispatch(loadOperateProcess.pending(documentRequestId, 'flow'))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow: structuredClone(flow),
        operateProcessCode: 'flow',
        revision: '00000000-0000-4000-8000-000000000001',
        warnings: [],
      },
      documentRequestId,
      'flow'
    )
  )
  store.dispatch(selectNode('receive'))
}

function receiveNode() {
  const node = store.getState().editor.present.currentProcess?.nodes[0]
  if (node?.type !== 'bpmn:ReceiveTask') throw new Error('Expected the BPMN receive task')
  return node
}

function mount() {
  render(
    <Provider store={store}>
      <App>
        <BpmnPropertiesPanel />
      </App>
    </Provider>
  )
  return screen.getByRole('combobox', { name: 'designer.props.node.receiveTask.messageId' })
}

beforeEach(() => {
  load('initial-document')
  store.dispatch(UndoActionCreators.clearHistory())
})

it('protects a message reference while typing and commits its declaration once on blur', () => {
  const input = mount()
  const past = store.getState().editor.past.length
  fireEvent.change(input, { target: { value: 'message_2' } })
  expect(selectHasPendingFieldDrafts(store.getState())).toBe(true)
  expect(store.getState().editor.present.isModified).toBe(false)
  expect(receiveNode().properties.messageRef).toBe('message_1')
  expect(store.getState().editor.past).toHaveLength(past)

  fireEvent.blur(input)
  expect(selectHasPendingFieldDrafts(store.getState())).toBe(false)
  expect(receiveNode().properties.messageRef).toBe('message_2')
  expect(store.getState().editor.past).toHaveLength(past + 1)
})

it('releases the message-reference draft when its saved value is restored', () => {
  const input = mount()
  fireEvent.change(input, { target: { value: 'message_2' } })
  fireEvent.change(input, { target: { value: 'message_1' } })
  expect(selectHasPendingFieldDrafts(store.getState())).toBe(false)
  expect(store.getState().editor.present.isModified).toBe(false)
})

it('does not carry the uncommitted reference into a reloaded document with the same node ID', () => {
  const input = mount()
  fireEvent.change(input, { target: { value: 'message_2' } })
  act(() => load('replacement-document'))
  expect(selectHasPendingFieldDrafts(store.getState())).toBe(false)
  expect(
    screen.getByRole('combobox', { name: 'designer.props.node.receiveTask.messageId' })
  ).toHaveValue('message_1')
  expect(store.getState().editor.present.isModified).toBe(false)
})
