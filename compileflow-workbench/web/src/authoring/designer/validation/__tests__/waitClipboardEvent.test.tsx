import { fireEvent, screen } from '@testing-library/react'
import { App } from 'antd'
import { Provider } from 'react-redux'
import { afterEach, beforeEach, expect, it, vi } from 'vitest'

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

beforeEach(() => {
  clearDesignerClipboard()
  const process: UnifiedProcessDefinition = {
    id: 'wait-clipboard',
    code: 'wait-clipboard',
    name: 'Wait clipboard',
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
  return <button onClick={pasteNodes}>Paste Wait</button>
}

const cases: Array<{ name: string; properties: Record<string, unknown>; invalid: boolean }> = [
  { name: 'null', properties: { event: null }, invalid: true },
  { name: 'number', properties: { event: 42 }, invalid: true },
  { name: 'object', properties: { event: { topic: 'ready' } }, invalid: true },
  { name: 'array', properties: { event: ['ready'] }, invalid: true },
  { name: 'omitted', properties: {}, invalid: false },
  { name: 'valid exact name', properties: { event: 'reply.ready' }, invalid: false },
  { name: 'explicitly blank', properties: { event: '' }, invalid: true },
  { name: 'surrounding whitespace', properties: { event: ' ready ' }, invalid: true },
]

it.each(cases)(
  'validates a real pasted Wait with $name event without rewriting it',
  ({ properties, invalid }) => {
    const raw = JSON.stringify({
      modelType: 'TBBPM',
      timestamp: Date.now(),
      nodes: [{ id: 'wait', type: 'waitTask', position: { x: 0, y: 0 }, properties }],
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
    fireEvent.click(screen.getByText('Paste Wait'))
    const process = store.getState().editor.present.currentProcess
    if (!process || process.type !== 'TBBPM') throw new Error('Expected the pasted TBBPM process')
    expect(process.nodes).toHaveLength(1)
    const node = process.nodes[0]
    expect(node.type).toBe('waitTask')
    expect(node.id).not.toBe('wait')
    expect(node.position).toEqual({ x: 50, y: 50 })
    expect(node.properties).toEqual(properties)
    const pastedState = structuredClone(process)
    view.unmount()

    const validation = validateDesignerProcess(process)
    const eventIssues = validation.issues.filter((issue) => issue.code === 'wait.event.invalid')
    expect(eventIssues).toEqual(
      invalid ? [expect.objectContaining({ level: ValidationLevel.ERROR, nodeIds: [node.id] })] : []
    )
    expect(store.getState().editor.present.currentProcess).toEqual(pastedState)
  }
)
