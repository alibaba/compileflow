import { describe, expect, it } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'

import { insertNodeOnConnection, loadProcess, updateProcessInfo } from '../editorSlice'
import { selectNode } from '../uiSlice'

const xml =
  '<bpm code="atomic-insert"><start id="start" g="20,100,32,32"><transition to="task"/></start><scriptTask id="task" g="500,90,140,48"><action type="script" language="qlexpress"><code>1</code></action><transition to="end"/></scriptTask><end id="end" g="900,100,32,32"/></bpm>'
function open(request: string) {
  const flow = parseTbbpmXml(xml).data!
  store.dispatch(loadProcess.pending(request, flow.id))
  store.dispatch(loadProcess.fulfilled({ flow, revision: 'rev-1', warnings: [] }, request, flow.id))
  return flow
}

describe('atomic insertion history and document ownership', () => {
  it('one undo restores both original nodes and edge, and redo restores both new edges', () => {
    const flow = open('insert-a')
    const edge = flow.connections[0]
    store.dispatch(
      insertNodeOnConnection({
        connectionId: edge.id,
        nodeId: 'new-task',
        outgoingId: 'new-edge',
        type: 'scriptTask',
        name: 'Task',
        documentRequestId: 'insert-a',
        expectedChangeToken: null,
      })
    )
    const state = store.getState().editor
    expect(state.past).toHaveLength(1)
    expect(state.present.currentProcess?.nodes).toHaveLength(4)
    expect(state.present.currentProcess?.connections).toHaveLength(3)
    expect(state.present.localRevision).toBe('rev-1')
    store.dispatch(selectNode('new-task'))
    store.dispatch(UndoActionCreators.undo())
    expect(store.getState().ui.selectedNodeId).toBeNull()
    expect(store.getState().editor.present.currentProcess).toEqual(flow)
    expect(store.getState().editor.present.isModified).toBe(false)
    store.dispatch(UndoActionCreators.redo())
    expect(store.getState().editor.present.currentProcess).toEqual(state.present.currentProcess)
  })
  it('rejects stale document and stale content commands without creating history', () => {
    const flow = open('insert-b')
    const command = {
      connectionId: flow.connections[0].id,
      nodeId: 'new-task',
      outgoingId: 'new-edge',
      type: 'scriptTask' as const,
      name: 'Task',
      documentRequestId: 'insert-b',
      expectedChangeToken: null,
    }
    store.dispatch(insertNodeOnConnection({ ...command, documentRequestId: 'insert-a' }))
    expect(store.getState().editor.past).toHaveLength(0)
    store.dispatch(updateProcessInfo({ name: 'Newer content' }))
    store.dispatch(insertNodeOnConnection(command))
    expect(store.getState().editor.present.currentProcess?.nodes).toHaveLength(3)
    expect(store.getState().editor.past).toHaveLength(1)
  })
})
