import { fireEvent, screen, within } from '@testing-library/react'
import { App } from 'antd'
import { useState } from 'react'
import { Provider } from 'react-redux'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import type { ReconcileActionDefinition } from '@/shared/processes/types/action'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'
import { isTbbpmNode } from '@/shared/processes/types/typeGuards'
import { renderWithAntd } from '@/test/renderWithAntd'

import { DESIGNER_CLIPBOARD_KEY } from '../../../hooks/clipboardData'
import { clearDesignerClipboard } from '../../../hooks/clipboardStorage'
import { useClipboard } from '../../../hooks/useClipboard'
import { loadOperateProcess } from '../../../store/editorSlice'
import { ReconcileActionEditor } from '../ActionEditor'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('../ScriptSourceEditor', () => ({ ScriptSourceEditor: () => null }))

beforeEach(() => {
  clearDesignerClipboard()
  const process: UnifiedProcessDefinition = {
    id: 'reconcile-clipboard',
    code: 'reconcile-clipboard',
    name: 'Reconcile clipboard',
    type: 'TBBPM',
    nodes: [],
    connections: [],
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
  return <button onClick={pasteNodes}>Paste reconciliation input</button>
}

it.each([
  { choice: 'inputFromRequest', expected: { source: 'requestId', metadata: undefined } },
  { choice: 'inputFromGeneratedRequest', expected: { source: undefined, metadata: 'effectId' } },
])('repairs a real pasted input only after choosing $choice', async ({ choice, expected }) => {
  sessionStorage.setItem(
    DESIGNER_CLIPBOARD_KEY,
    JSON.stringify({
      modelType: 'TBBPM',
      timestamp: Date.now(),
      connections: [],
      messages: [],
      nodes: [
        {
          id: 'send',
          type: 'autoTask',
          position: { x: 0, y: 0 },
          properties: {
            action: {
              actionType: 'class',
              className: 'example.Send',
              execution: 'effect',
              effectPolicy: {
                recovery: 'reconcile',
                reconcileAction: {
                  actionType: 'class',
                  className: 'example.Query',
                  inputs: [
                    {
                      source: 'requestId',
                      value: 'unsupported literal',
                      target: 'key',
                      dataType: 'String',
                    },
                    { source: 'orderId', target: 'orderKey', dataType: 'String' },
                  ],
                },
              },
            },
          },
        },
      ],
    })
  )
  const paste = renderWithAntd(
    <Provider store={store}>
      <App>
        <PasteButton />
      </App>
    </Provider>
  )
  fireEvent.click(screen.getByText('Paste reconciliation input'))
  const process = store.getState().editor.present.currentProcess
  expect(process?.nodes).toHaveLength(1)
  const node = process?.nodes[0]
  if (!node || !isTbbpmNode(node)) throw new Error('Expected the pasted TBBPM node')
  expect(node.id).not.toBe('send')
  const initial = node.properties.action?.effectPolicy?.reconcileAction
  if (!initial) throw new Error('Expected the pasted reconciliation action')
  expect(initial.inputs).toHaveLength(2)
  expect(initial.inputs?.[0]).toHaveProperty('value', 'unsupported literal')
  expect(initial.inputs?.[1]).toEqual({ source: 'orderId', target: 'orderKey', dataType: 'String' })
  const pastedState = structuredClone(process)
  paste.unmount()

  const onChange = vi.fn()
  let saved: ReconcileActionDefinition = initial
  function Editor() {
    const [action, setAction] = useState<ReconcileActionDefinition>(saved)
    saved = action
    return (
      <ReconcileActionEditor
        value={action}
        onChange={(next) => {
          onChange(next)
          setAction(next)
        }}
      />
    )
  }
  renderWithAntd(
    <Provider store={store}>
      <Editor />
    </Provider>
  )
  const group = within(screen.getByRole('group', { name: 'designer.props.section.varParams 1' }))
  expect(group.getByText('designer.props.common.invalidInputSource')).toBeInTheDocument()
  expect(onChange).not.toHaveBeenCalled()
  expect(saved.inputs?.[0]).toHaveProperty('value', 'unsupported literal')

  fireEvent.mouseDown(group.getByRole('combobox', { name: 'designer.props.col.inputValueSource' }))
  fireEvent.click(
    await screen.findByText('designer.props.common.' + choice, {
      selector: '.ant-select-item-option-content',
    })
  )

  expect(onChange).toHaveBeenCalledTimes(1)
  expect(saved.inputs?.[0]).toMatchObject({ ...expected, target: 'key', dataType: 'String' })
  expect(saved.inputs?.[0]).not.toHaveProperty('value')
  expect(saved.inputs).toHaveLength(2)
  expect(saved.inputs?.[1]).toEqual({ source: 'orderId', target: 'orderKey', dataType: 'String' })
  expect(store.getState().editor.present.currentProcess).toEqual(pastedState)
  expect(group.queryByText('designer.props.common.invalidInputSource')).not.toBeInTheDocument()
})
