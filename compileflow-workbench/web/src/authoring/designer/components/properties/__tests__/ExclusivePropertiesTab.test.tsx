import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { App, ConfigProvider } from 'antd'
import { Provider } from 'react-redux'
import { beforeEach, describe, expect, it } from 'vitest'

import { useAppSelector } from '@/app/hooks'
import { store, UndoActionCreators } from '@/app/store'
import i18n, { i18nReady } from '@/shared/i18n'

import {
  addConnection,
  deleteConnection,
  loadOperateProcess,
  replaceImportedProcess,
  selectCurrentProcess,
} from '../../../store/editorSlice'
import { TbbpmRoutingPropertiesTab } from '../TbbpmRoutingPropertiesTab'

function loadDocument(
  requestId = 'document',
  condition = 'amount > 100',
  gatewayType: 'exclusive' | 'inclusive' = 'exclusive'
) {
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
              type: gatewayType,
              name: 'Gateway',
              position: { x: 0, y: 0 },
              properties: {},
            },
            {
              id: 'other-gateway',
              type: gatewayType,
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
  return node ? <TbbpmRoutingPropertiesTab node={node} onUpdate={() => {}} /> : null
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
    screen.getByRole('button', {
      name: new RegExp(i18n.t('designer.props.common.exprBuilderTooltip')),
    })
  )
  return within(screen.getByRole('dialog')).getByRole('textbox')
}

describe.each(['exclusive', 'inclusive'] as const)(
  '%s routing expression authority',
  (gatewayType) => {
    beforeEach(async () => {
      await i18nReady
      await i18n.changeLanguage('en')
      loadDocument('document', 'amount > 100', gatewayType)
      store.dispatch(UndoActionCreators.clearHistory())
    })

    it('distinguishes an incomplete condition from an explicitly chosen default', () => {
      store.dispatch(
        addConnection({
          id: 'second',
          sourceId: 'gateway',
          targetId: 'accepted',
          condition: 'ready',
        })
      )
      render(panel())
      const field = screen.getByDisplayValue('amount > 100')
      fireEvent.change(field, { target: { value: '' } })
      const current = () => selectCurrentProcess(store.getState())!.connections[0]
      expect(current().condition).toBe('')
      expect(field).toHaveAttribute('aria-invalid', 'true')
      const row = within(screen.getAllByRole('group')[0])
      fireEvent.click(row.getByRole('button', { name: 'Set as default branch' }))
      expect(current().condition).toBeUndefined()
      expect(
        screen.queryByRole('button', { name: 'Set as default branch' })
      ).not.toBeInTheDocument()
      fireEvent.click(row.getByRole('button', { name: 'Use condition' }))
      expect(current().condition).toBe('')
      fireEvent.change(field, { target: { value: 'ready2' } })
      expect(current().condition).toBe('ready2')
    })

    it('allows removing an invalid condition on a join without offering to create one', () => {
      for (const sourceId of ['first', 'second']) {
        store.dispatch(addConnection({ id: sourceId, sourceId, targetId: 'gateway' }))
      }
      render(panel())
      expect(screen.getByText(i18n.t('designer.props.common.gatewayJoinNoConfig'))).toBeVisible()
      expect(screen.queryByRole('textbox')).not.toBeInTheDocument()
      const remove = i18n.t('designer.edge.removeCondition')
      fireEvent.click(screen.getByRole('button', { name: remove }))
      expect(selectCurrentProcess(store.getState())!.connections[0].condition).toBeUndefined()
      expect(screen.queryByRole('button', { name: remove })).not.toBeInTheDocument()
    })

    it('preserves mixed line endings in the advanced expression editor', () => {
      loadDocument('mixed-breaks', 'ready &&\r\namount > 0 &&\ractive', gatewayType)
      render(panel())
      const input = openBuilder()
      fireEvent.change(input, { target: { value: 'ready &&\namount > 0 &&\nactive2' } })
      expect(selectCurrentProcess(store.getState())!.connections[0].condition).toBe(
        'ready &&\r\namount > 0 &&\ractive2'
      )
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

    it('closes the old builder when XML reuses an outgoing ID under the same gateway', async () => {
      const apply = (condition: string) =>
        store.dispatch(
          replaceImportedProcess({
            type: 'TBBPM',
            documentRequestId: 'document',
            xml: `<bpm code="flow"><${gatewayType} id="gateway"><transition to="accepted" condition="${condition}"/></${gatewayType}><end id="accepted"/></bpm>`,
          })
        )
      apply('amount > 100')
      render(panel())
      const old = openBuilder()
      expect(old).toHaveValue('amount > 100')
      act(() => {
        apply('amount > 300')
        fireEvent.change(old, { target: { value: 'amount > 900' } })
      })
      await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
      expect(openBuilder()).toHaveValue('amount > 300')
      await act(() => store.dispatch(UndoActionCreators.undo()))
      await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
      expect(openBuilder()).toHaveValue('amount > 100')
    })

    it('ends the builder session when a same-ID document is reloaded', async () => {
      render(panel())
      openBuilder()
      await act(() => loadDocument('reloaded-document', 'amount > 300', gatewayType))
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
  }
)
