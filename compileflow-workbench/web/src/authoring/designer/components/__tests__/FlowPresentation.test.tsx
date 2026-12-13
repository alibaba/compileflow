import { fireEvent, render, screen, within } from '@testing-library/react'
import { Provider } from 'react-redux'
import { afterAll, beforeAll, describe, expect, it, vi } from 'vitest'

import { store } from '@/app/store'
import type { TbbpmNode } from '@/shared/processes/types/tbbpm'

import { loadOperateProcess } from '../../store/editorSlice'
import FlowPresentation from '../FlowPresentation'

const graph = vi.hoisted(() => ({
  getCellById: vi.fn((id: string) => ({ id, isNode: () => true })),
  resetSelection: vi.fn(),
}))
vi.mock('../../context', () => ({ useDesignerContext: () => ({ graphRef: { current: graph } }) }))
vi.mock('../../canvas/graphViewport', () => ({ revealGraphCell: vi.fn() }))
vi.mock('react-i18next', () => ({ useTranslation: () => ({ t: (key: string) => key }) }))

// jsdom provides the element but does not implement the native dialog methods.
const prototype = HTMLDialogElement.prototype
const { showModal, close } = prototype
beforeAll(() => {
  prototype.showModal = function () {
    this.open = true
  }
  prototype.close = function () {
    this.open = false
  }
})
afterAll(() => {
  Object.assign(prototype, { showModal, close })
})

function renderFlow(size: number, split = false) {
  const nodes = Array.from({ length: size }, (_, index): TbbpmNode => ({
    id: String(index),
    name: 'Node ' + index,
    type: index === 0 ? 'start' : index === 1 ? 'scriptTask' : 'end',
    position: { x: index * 160, y: 10 },
    properties: {},
  }))
  const connections = [
    { id: 'a', sourceId: '0', targetId: '1' },
    { id: 'b', sourceId: '1', targetId: '2' },
    ...(split ? [{ id: 'c', sourceId: '1', targetId: '3', condition: 'vip' }] : []),
  ]
  store.dispatch(loadOperateProcess.pending('test', 'flow'))
  store.dispatch(
    loadOperateProcess.fulfilled(
      {
        flow: { id: 'flow', code: 'flow', name: 'Demo', type: 'TBBPM', nodes, connections },
        revision: 'rev',
        operateProcessCode: 'flow',
        warnings: [],
      },
      'test',
      'flow'
    )
  )
  return render(
    <Provider store={store}>
      <FlowPresentation />
    </Provider>
  )
}

function openStage() {
  fireEvent.click(screen.getByRole('button', { name: 'studio.presentation' }))
  return screen.getByRole('dialog')
}

describe('flow presentation', () => {
  it.each([0, 2, 101])('hides incomplete or oversized projections (%s nodes)', (size) => {
    renderFlow(size)
    expect(screen.queryByRole('button')).toBeNull()
  })

  it('keeps a real isometric scene separate from the canvas until locate', () => {
    renderFlow(3)
    const original = store.getState().editor
    const stage = openStage()
    expect(stage.querySelectorAll('[data-element-id]')).toHaveLength(3)
    expect(stage.querySelector('svg[data-playing="false"]')).toBeTruthy()
    fireEvent.click(within(stage).getByRole('button', { name: 'Node 2' }))
    expect(store.getState().ui.selectedNodeId).toBeNull()
    fireEvent.keyDown(stage, { key: 'ArrowLeft' })
    fireEvent.click(within(stage).getByRole('button', { name: 'studio.locateSourceNode' }))
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(store.getState().ui.selectedNodeId).toBe('1')
    expect(graph.resetSelection).toHaveBeenCalledWith(expect.objectContaining({ id: '1' }))
    expect(store.getState().editor.present.currentProcess).toBe(original.present.currentProcess)
    expect(store.getState().editor).toStrictEqual(original)
  })

  it('lets the presenter choose a real branch in a free layout, then cancel without editing', () => {
    renderFlow(4, true)
    const original = store.getState()
    const stage = openStage()
    expect(stage.querySelectorAll('[data-element-id]')).toHaveLength(4)
    fireEvent.keyDown(stage, { key: 'ArrowRight' })
    fireEvent.keyDown(stage, { key: 'ArrowRight' })
    const nav = within(stage).getByRole('navigation', { name: 'studio.downstream' })
    const choices = within(nav).getAllByRole('button')
    expect(choices[0]).toHaveFocus()
    fireEvent.keyDown(choices[0], { key: 'ArrowDown' })
    expect(choices[1]).toHaveFocus()
    expect(choices[1]).toHaveTextContent('vip')
    fireEvent.click(choices[1])
    expect(within(stage).getByRole('button', { name: 'Node 3', pressed: true })).toBeDefined()
    fireEvent(stage, new Event('cancel', { cancelable: true }))
    expect(screen.queryByRole('dialog')).toBeNull()
    expect(store.getState()).toBe(original)
  })
})
