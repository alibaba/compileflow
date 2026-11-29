import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { App, ConfigProvider } from 'antd'
import { Provider } from 'react-redux'
import { beforeEach, describe, expect, it } from 'vitest'

import { useAppSelector } from '@/app/hooks'
import { store, UndoActionCreators } from '@/app/store'
import i18n, { i18nReady } from '@/shared/i18n'

import {
  deleteConnection,
  loadOperateProcess,
  selectCurrentProcess,
} from '../../../store/editorSlice'
import { ExclusivePropertiesTab } from '../ExclusivePropertiesTab'

function loadDocument(requestId = 'document', condition = 'amount > 100') {
  store.dispatch(loadOperateProcess.pending(requestId, 'flow'))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow: {
          type: 'TBBPM',
          id: 'flow',
          code: 'flow',
          name: 'Flow',
          nodes: [
            {
              id: 'gateway',
              type: 'exclusive',
              name: 'Gateway',
              position: { x: 0, y: 0 },
              properties: {},
            },
            {
              id: 'other-gateway',
              type: 'exclusive',
              name: 'Other gateway',
              position: { x: 0, y: 120 },
              properties: {},
            },
            {
              id: 'accepted',
              type: 'autoTask',
              name: 'Accepted',
              position: { x: 200, y: 0 },
              properties: {},
            },
          ],
          connections: [
            { id: 'conditional', sourceId: 'gateway', targetId: 'accepted', condition },
            {
              id: 'other-condition',
              sourceId: 'other-gateway',
              targetId: 'accepted',
              condition: 'amount > 500',
            },
          ],
        },
        warnings: [],
        operateProcessCode: 'flow',
        revision: '00000000-0000-4000-8000-000000000001',
      },
      requestId,
      'flow'
    )
  )
}

function CanonicalPanel({ nodeId = 'gateway' }: { nodeId?: string }) {
  const process = useAppSelector(selectCurrentProcess)
  const node = process?.type === 'TBBPM' ? process.nodes.find((node) => node.id === nodeId) : null
  return node ? <ExclusivePropertiesTab node={node} onUpdate={() => {}} /> : null
}

function panel(nodeId = 'gateway') {
  return (
    <Provider store={store}>
      <ConfigProvider theme={{ token: { motion: false } }}>
        <App>
          <CanonicalPanel nodeId={nodeId} />
        </App>
      </ConfigProvider>
    </Provider>
  )
}

function openBuilder() {
  fireEvent.click(
    screen.getByRole('button', { name: i18n.t('designer.props.common.exprBuilderTooltip') })
  )
  return within(screen.getByRole('dialog')).getByRole('textbox')
}

describe('ExclusivePropertiesTab expression authority', () => {
  beforeEach(async () => {
    await i18nReady
    await i18n.changeLanguage('en')
    loadDocument()
    store.dispatch(UndoActionCreators.clearHistory())
  })

  it('reflects undo and redo in the open builder without restoring an old connection snapshot', async () => {
    render(panel())
    const input = openBuilder()
    fireEvent.change(input, { target: { value: 'amount > 200' } })
    expect(store.getState().editor.present.currentProcess?.connections[0].condition).toBe(
      'amount > 200'
    )

    await act(() => store.dispatch(UndoActionCreators.undo()))
    expect(input).toHaveValue('amount > 100')
    await act(() => store.dispatch(UndoActionCreators.redo()))
    expect(input).toHaveValue('amount > 200')
  })

  it('closes the builder when its connection is deleted and does not reopen on undo', async () => {
    render(panel())
    openBuilder()
    await act(() => store.dispatch(deleteConnection('conditional')))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())

    await act(() => store.dispatch(UndoActionCreators.undo()))
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
  })

  it('ends the builder session when another gateway is selected', async () => {
    const { rerender } = render(panel())
    openBuilder()
    rerender(panel('other-gateway'))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())

    rerender(panel())
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument()
    expect(openBuilder()).toHaveValue('amount > 100')
  })

  it('ends the builder session when a same-ID document is reloaded', async () => {
    render(panel())
    openBuilder()
    await act(() => loadDocument('reloaded-document', 'amount > 300'))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    expect(openBuilder()).toHaveValue('amount > 300')
  })

  it('keeps immediate edits canonical after closing and reopening', async () => {
    render(panel())
    fireEvent.change(openBuilder(), { target: { value: 'amount > 200' } })
    fireEvent.click(
      within(screen.getByRole('dialog')).getByRole('button', {
        name: i18n.t('designer.props.common.done'),
      })
    )
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    expect(openBuilder()).toHaveValue('amount > 200')
  })
})
