import { describe, expect, it } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import { dismissDocumentSession } from '../documentSessions'
import { loadProcess, loadOperateProcess, saveProcess, updateProcessInfo } from '../editorSlice'

let request = 0
const id = () => `session-test-${++request}`
const flow = (key: string, name: string): UnifiedProcessDefinition => ({
  id: key,
  code: key,
  name,
  type: 'TBBPM',
  nodes: [],
  connections: [],
})
function openLocal(key: string, name: string, revision: string) {
  const token = id()
  store.dispatch(loadProcess.pending(token, key))
  store.dispatch(
    loadProcess.fulfilled({ flow: flow(key, name), revision, warnings: [] }, token, key)
  )
}
function openRemote(key: string, name: string, revision: string) {
  const token = id()
  store.dispatch(loadOperateProcess.pending(token, key))
  store.dispatch(
    loadOperateProcess.fulfilled(
      { flow: flow(key, name), operateProcessCode: key, revision, warnings: [] },
      token,
      key
    )
  )
}
function markSaved(revision: string) {
  const present = store.getState().editor.present
  const token = id()
  store.dispatch(saveProcess.pending(token, undefined))
  store.dispatch(
    saveProcess.fulfilled(
      {
        id: present.currentProcess!.id,
        updatedAt: Date.now(),
        localRevision: present.operateBinding ? null : revision,
        operateRevision: present.operateBinding ? revision : null,
        savedChangeToken: present.changeToken,
        documentRequestId: present.documentRequestId,
      },
      token,
      undefined
    )
  )
}
describe('revision-checked document sessions', () => {
  it('recovers saved undo/redo per document without reusing persistence authority', () => {
    openLocal('session-a', 'A', 'a1')
    store.dispatch(updateProcessInfo({ name: 'A saved' }))
    markSaved('a2')
    openLocal('session-b', 'B', 'b1')
    expect(store.getState().editor.past).toHaveLength(0)
    store.dispatch(updateProcessInfo({ name: 'B saved' }))
    markSaved('b2')
    openLocal('session-a', 'A saved', 'a2')
    expect(store.getState().editor.past).toHaveLength(1)
    const requestId = store.getState().editor.present.documentRequestId
    store.dispatch(UndoActionCreators.undo())
    expect(store.getState().editor.present).toMatchObject({
      currentProcess: { name: 'A' },
      localRevision: 'a2',
      documentRequestId: requestId,
      isModified: true,
    })
    store.dispatch(UndoActionCreators.redo())
    expect(store.getState().editor.present).toMatchObject({
      currentProcess: { name: 'A saved' },
      localRevision: 'a2',
      isModified: false,
    })
    openLocal('session-b', 'B saved', 'b2')
    store.dispatch(UndoActionCreators.undo())
    expect(store.getState().editor.present.currentProcess?.name).toBe('B')
  })
  it('invalidates history when persistence changed or same document is explicitly reloaded', () => {
    openLocal('session-c', 'C', 'c1')
    store.dispatch(updateProcessInfo({ name: 'C saved' }))
    markSaved('c2')
    openLocal('session-d', 'D', 'd1')
    openLocal('session-c', 'C external edit', 'c3')
    expect(store.getState().editor.past).toHaveLength(0)
    store.dispatch(updateProcessInfo({ name: 'C local edit' }))
    markSaved('c4')
    openLocal('session-c', 'C local edit', 'c4')
    expect(store.getState().editor.past).toHaveLength(0)
  })
  it('does not retain discarded changes or mix local and remote documents with the same ID', () => {
    openLocal('shared-session', 'Local', 'l1')
    store.dispatch(updateProcessInfo({ name: 'discard me' }))
    openRemote('shared-session', 'Remote', 'r1')
    expect(
      store
        .getState()
        .editor.sessions.some((item) => item.id === 'shared-session' && item.owner === 'local')
    ).toBe(false)
    store.dispatch(updateProcessInfo({ name: 'Remote saved' }))
    markSaved('r2')
    openLocal('shared-session', 'Local', 'l1')
    expect(store.getState().editor.past).toHaveLength(0)
    expect(store.getState().editor.present.operateBinding).toBeNull()
    openRemote('shared-session', 'Remote saved', 'r2')
    store.dispatch(UndoActionCreators.undo())
    expect(store.getState().editor.present).toMatchObject({
      currentProcess: { name: 'Remote' },
      operateBinding: { revision: 'r2' },
      localRevision: null,
    })
  })
  it('closing an inactive document drops its saved history, not the persisted document', () => {
    openLocal('close-session', 'Close', 'z1')
    store.dispatch(updateProcessInfo({ name: 'Closed saved' }))
    markSaved('z2')
    openLocal('other-session', 'Other', 'o1')
    const saved = store.getState().editor.sessions.find((item) => item.id === 'close-session')!
    expect(saved.past).toHaveLength(1)
    store.dispatch(dismissDocumentSession(saved.key))
    openLocal('close-session', 'Closed saved', 'z2')
    expect(store.getState().editor.past).toHaveLength(0)
    expect(store.getState().editor.present.currentProcess?.name).toBe('Closed saved')
  })
})
