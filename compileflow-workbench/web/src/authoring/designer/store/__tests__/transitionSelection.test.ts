import { readFileSync } from 'node:fs'

import { describe, expect, it } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'

import { db } from '../../api/processDatabase'
import {
  createProcess,
  loadProcess,
  moveExclusiveCondition,
  replaceImportedProcess,
  saveProcess,
  updateConnection,
} from '../editorSlice'
import { selectEdge } from '../uiSlice'

const first = '<transition to="discount" condition="tier == 1"/>'
const second = '<transition to="discount" condition="tier == 2"/>'
function source(routes: string, prefix = '<start id="s"><transition to="gateway"/></start>') {
  return `<bpm code="pricing">${prefix}<exclusive id="gateway">${routes}</exclusive><end id="discount"/></bpm>`
}

function apply(xml: string) {
  store.dispatch(
    replaceImportedProcess({
      xml,
      type: 'TBBPM',
      documentRequestId: store.getState().editor.present.documentRequestId,
    })
  )
}

function selected() {
  const { editor, ui } = store.getState()
  return editor.present.currentProcess?.connections.find((edge) => edge.id === ui.selectedEdgeId)
}

describe('TBBPM transition identity across parses', () => {
  it('persists a platinum-only edit after reordering, switching documents, undo and redo', async () => {
    const definition = readFileSync(
      '../../examples/spring-boot-order-fulfillment/src/main/resources/flows/order-pricing.bpm',
      'utf8'
    )
    const { flow } = await store
      .dispatch(createProcess({ type: 'TBBPM', name: 'order', definition }))
      .unwrap()
    const platinum = flow.connections.find((edge) => edge.targetId === 'platinumDiscount')!
    store.dispatch(selectEdge(platinum.id))
    store.dispatch(moveExclusiveCondition({ connectionId: platinum.id, offset: 1 }))
    await store.dispatch(saveProcess(undefined)).unwrap()
    await store.dispatch(createProcess({ type: 'TBBPM', name: 'other' })).unwrap()
    await store.dispatch(loadProcess(flow.id)).unwrap()
    expect(selected()).toMatchObject({ id: 'transition_2', targetId: 'platinumDiscount' })
    expect(store.getState().ui.rightPanelTab).toBe('edge')
    store.dispatch(UndoActionCreators.undo())
    expect(selected()).toMatchObject({ id: 'transition_1', targetId: 'platinumDiscount' })
    store.dispatch(UndoActionCreators.redo())
    expect(selected()).toMatchObject({ id: 'transition_2', targetId: 'platinumDiscount' })
    store.dispatch(
      updateConnection({
        id: selected()!.id,
        updates: { condition: 'customerTier.equals("NEW_PLATINUM")' },
      })
    )
    await store.dispatch(saveProcess(undefined)).unwrap()
    const saved = await db.processes.get(flow.id)
    const persisted = parseTbbpmXml(saved!.definition).data!
    expect(persisted.connections.find((e) => e.targetId === 'goldDiscount')?.condition).toBe(
      'customerTier.equals("GOLD")'
    )
    expect(persisted.connections.find((e) => e.targetId === 'platinumDiscount')?.condition).toBe(
      'customerTier.equals("NEW_PLATINUM")'
    )
  })

  it('matches parallel branches by condition, including removal of earlier nodes and stale form submissions', async () => {
    await store
      .dispatch(createProcess({ type: 'TBBPM', definition: source(first + second) }))
      .unwrap()
    store.dispatch(selectEdge('transition_1'))
    const expectedScope = store.getState().editor.present.connectionScope
    apply(source(second + first))
    expect(selected()).toMatchObject({ id: 'transition_2', condition: 'tier == 1' })
    store.dispatch(
      updateConnection({ id: 'transition_1', expectedScope, updates: { condition: 'stale' } })
    )
    expect(store.getState().editor.present.currentProcess?.connections[1].condition).toBe(
      'tier == 2'
    )
    apply(source(second + first, ''))
    expect(selected()).toMatchObject({ id: 'transition_1', condition: 'tier == 1' })
    store.dispatch(UndoActionCreators.undo())
    expect(selected()).toMatchObject({ id: 'transition_2', condition: 'tier == 1' })
    store.dispatch(UndoActionCreators.redo())
    expect(selected()).toMatchObject({ id: 'transition_1', condition: 'tier == 1' })
    store.dispatch(updateConnection({ id: 'transition_1', updates: { condition: 'tier == 3' } }))
    store.dispatch(UndoActionCreators.undo())
    expect(selected()?.condition).toBe('tier == 1')
  })

  it.each([
    [first + first, first + second],
    [first + second, first + first],
    [first + second, second],
  ])('drops ambiguous or removed branches between %s and %s', async (before, after) => {
    await store.dispatch(createProcess({ type: 'TBBPM', definition: source(before) })).unwrap()
    store.dispatch(selectEdge('transition_1'))
    apply(source(after))
    expect(store.getState().ui).toMatchObject({ selectedEdgeId: null, rightPanelTab: 'none' })
  })
})
