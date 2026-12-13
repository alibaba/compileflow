import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { Provider } from 'react-redux'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { useAppSelector } from '@/app/hooks'
import { store } from '@/app/store'
import type { TbbpmProcessDefinition } from '@/shared/processes/types/flowDefinition'
import { renderWithAntd } from '@/test/renderWithAntd'

import { DesignerProvider } from '../../context'
import {
  loadOperateProcess,
  selectCurrentProcess,
  updateProcessInfo,
} from '../../store/editorSlice'
import { selectEdge, selectSelectedEdgeId } from '../../store/uiSlice'
import EdgePropertiesPanel from '../EdgePropertiesPanel'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))

const definition: TbbpmProcessDefinition = {
  type: 'TBBPM',
  id: 'flow',
  code: 'flow',
  name: 'Flow',
  variables: [{ name: 'amount', type: 'java.lang.Integer', inOutType: 'param' }],
  nodes: [
    { id: 'gateway', type: 'exclusive', position: { x: 0, y: 0 }, properties: {} },
    { id: 'accepted', type: 'end', position: { x: 100, y: 0 }, properties: {} },
    { id: 'fallback', type: 'end', position: { x: 100, y: 100 }, properties: {} },
  ],
  connections: [
    { id: 'conditional', sourceId: 'gateway', targetId: 'accepted', condition: 'amount > 0' },
    { id: 'default', sourceId: 'gateway', targetId: 'fallback' },
  ],
}

function load(requestId: string) {
  store.dispatch(loadOperateProcess.pending(requestId, 'flow'))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow: structuredClone(definition),
        warnings: [],
        operateProcessCode: 'flow',
        revision: '00000000-0000-4000-8000-000000000001',
      },
      requestId,
      'flow'
    )
  )
}

function SelectedEdgePanel() {
  const process = useAppSelector(selectCurrentProcess)
  const edgeId = useAppSelector(selectSelectedEdgeId)
  return (
    <EdgePropertiesPanel edge={process?.connections.find((edge) => edge.id === edgeId) ?? null} />
  )
}

function editCondition() {
  renderWithAntd(
    <Provider store={store}>
      <DesignerProvider>
        <SelectedEdgePanel />
      </DesignerProvider>
    </Provider>
  )
  fireEvent.click(screen.getByRole('button', { name: /designer.edge.advancedEdit/ }))
  fireEvent.change(
    within(screen.getByRole('dialog')).getByRole('textbox', { name: 'designer.condition.content' }),
    { target: { value: 'amount > 200' } }
  )
}

describe('advanced condition document ownership', () => {
  beforeEach(() => {
    load('old-document')
    store.dispatch(selectEdge('conditional'))
  })

  it('discards the old draft when a reload preserves the same edge ID and saved condition', async () => {
    editCondition()
    act(() => load('replacement-document'))

    const dialog = screen.queryByRole('dialog')
    if (dialog) fireEvent.click(within(dialog).getByRole('button', { name: 'common.confirm' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())

    expect(store.getState().editor.present.documentRequestId).toBe('replacement-document')
    expect(store.getState().editor.present.currentProcess?.connections[0].condition).toBe(
      'amount > 0'
    )
  })

  it('closes the old condition editor when another edge is selected', async () => {
    editCondition()
    await act(async () => {
      store.dispatch(selectEdge('default'))
    })
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
    expect(store.getState().editor.present.currentProcess?.connections[0].condition).toBe(
      'amount > 0'
    )
    expect(store.getState().editor.present.currentProcess?.connections[1].condition).toBeUndefined()
  })

  it('retains a draft while unrelated metadata in the same document changes', async () => {
    editCondition()
    act(() => {
      store.dispatch(updateProcessInfo({ name: 'Renamed' }))
    })
    fireEvent.click(
      within(screen.getByRole('dialog')).getByRole('button', { name: 'common.confirm' })
    )
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())

    expect(store.getState().editor.present.currentProcess?.connections[0].condition).toBe(
      'amount > 200'
    )
    expect(store.getState().editor.present.currentProcess?.name).toBe('Renamed')
  })
})
