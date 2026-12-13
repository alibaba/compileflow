import { act, fireEvent, screen } from '@testing-library/react'
import { Provider } from 'react-redux'
import { beforeEach, describe, expect, it, vi } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import type { TbbpmNode } from '@/shared/processes/types/tbbpm'
import { isTbbpmNode } from '@/shared/processes/types/typeGuards'
import { renderWithAntd } from '@/test/renderWithAntd'

import { loadOperateProcess } from '../../store/editorSlice'
import { selectNode } from '../../store/uiSlice'
import { BasePropertiesPanel } from '../BasePropertiesPanel'

vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))
vi.mock('../NodeBehaviorSummary', () => ({ NodeBehaviorSummary: () => null }))

type Patch = (id: string, updates: Partial<TbbpmNode['properties']>) => void
let retained: Patch

function Fields({ node, onUpdate }: { node: TbbpmNode; onUpdate: Patch }) {
  return (
    <>
      <button
        onClick={() => {
          onUpdate(node.id, { event: 'approval' })
          onUpdate(node.id, { timeout: 'PT2S' })
        }}
      >
        Edit two fields
      </button>
      <button
        onClick={() => {
          retained = onUpdate
        }}
      >
        Retain callback
      </button>
    </>
  )
}

const config = { key: 'specific', labelKey: 'Fields', component: Fields }

function load(requestId: string, event: string) {
  store.dispatch(loadOperateProcess.pending(requestId, 'review'))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow: {
          id: 'review',
          code: 'review',
          name: 'Review',
          type: 'TBBPM',
          nodes: [
            {
              id: 'wait',
              type: 'waitTask',
              position: { x: 0, y: 0 },
              properties: { event, timeout: 'PT1S' },
            },
          ],
          connections: [],
        },
        operateProcessCode: 'review',
        revision: '00000000-0000-4000-8000-000000000001',
        warnings: [],
      },
      requestId,
      'review'
    )
  )
  store.dispatch(UndoActionCreators.clearHistory())
  store.dispatch(selectNode('wait'))
}

function renderPanel() {
  renderWithAntd(
    <Provider store={store}>
      <BasePropertiesPanel
        title="Properties"
        getPropertyConfig={() => config}
        isNode={isTbbpmNode}
      />
    </Provider>
  )
}

function properties() {
  return store.getState().editor.present.currentProcess?.nodes[0].properties
}

describe('node property ownership', () => {
  beforeEach(() => load('original-document', 'original'))

  it('merges independent field updates against the current authoritative node in one event', () => {
    renderPanel()
    fireEvent.click(screen.getByRole('button', { name: 'Edit two fields' }))
    expect(properties()).toMatchObject({ event: 'approval', timeout: 'PT2S' })
    act(() => {
      store.dispatch(UndoActionCreators.undo())
    })
    expect(properties()).toMatchObject({ event: 'approval', timeout: 'PT1S' })
    act(() => {
      store.dispatch(UndoActionCreators.redo())
    })
    expect(properties()).toMatchObject({ event: 'approval', timeout: 'PT2S' })
  })

  it('cannot write through a retained callback after loading a replacement document with the same node ID', () => {
    renderPanel()
    fireEvent.click(screen.getByRole('button', { name: 'Retain callback' }))
    act(() => load('replacement-document', 'replacement'))
    const before = store.getState().editor.present
    act(() => retained('wait', { event: 'stale' }))
    expect(store.getState().editor.present).toBe(before)
    expect(properties()).toMatchObject({ event: 'replacement', timeout: 'PT1S' })
  })
})
