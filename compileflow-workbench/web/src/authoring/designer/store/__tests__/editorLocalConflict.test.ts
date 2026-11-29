import { beforeEach, describe, expect, it } from 'vitest'

import { store, UndoActionCreators } from '@/app/store'

import { db } from '../../api/processDatabase'
import { processStorage } from '../../api/processStorage'
import {
  createProcess,
  loadProcess,
  replaceImportedProcess,
  saveLocalCopy,
  saveProcess,
  updateProcessInfo,
} from '../editorSlice'

beforeEach(async () => {
  await db.processes.clear()
  await db.snapshots.clear()
  await store.dispatch(createProcess({ type: 'TBBPM', name: 'Original' })).unwrap()
  store.dispatch(UndoActionCreators.clearHistory())
})

describe('editor persistence ownership and recovery', () => {
  it('keeps the latest local revision through import/snapshot restore, undo and redo', async () => {
    const original = store.getState().editor.present
    store.dispatch(updateProcessInfo({ name: 'Saved' }))
    await store.dispatch(saveProcess({ createSnapshot: true })).unwrap()
    const revision = store.getState().editor.present.localRevision
    expect(revision).not.toBe(original.localRevision)
    store.dispatch(
      replaceImportedProcess({
        xml: '<bpm code="foreign" name="Imported"/>',
        type: 'TBBPM',
        documentRequestId: original.documentRequestId,
        preferXmlName: true,
      })
    )
    expect(store.getState().editor.present.currentProcess?.id).toBe(original.currentProcess?.id)
    store.dispatch(UndoActionCreators.undo())
    expect(store.getState().editor.present.localRevision).toBe(revision)
    store.dispatch(UndoActionCreators.redo())
    expect(store.getState().editor.present.localRevision).toBe(revision)
    await store.dispatch(saveProcess()).unwrap()
    expect(store.getState().editor.present.isModified).toBe(false)
    const stored = await processStorage.loadProcess(original.currentProcess!.id)
    expect(stored?.name).toBe('Imported')
    expect(stored?.revision).toBe(store.getState().editor.present.localRevision)
  })

  it('retains conflicting edits and revisions, blocks retries, and saves a recovery copy without replacing the editor', async () => {
    const original = store.getState().editor.present
    const stored = (await processStorage.loadProcess(original.currentProcess!.id))!
    const other = await processStorage.saveProcess({ ...stored, name: 'Other tab' })
    store.dispatch(updateProcessInfo({ name: 'My edits' }))
    await expect(store.dispatch(saveProcess()).unwrap()).rejects.toMatchObject({
      conflict: { source: 'local', currentRevision: other.revision, reason: 'changed' },
    })
    expect(store.getState().editor.present).toMatchObject({
      currentProcess: { name: 'My edits' },
      isModified: true,
      localRevision: stored.revision,
    })
    store.dispatch(UndoActionCreators.undo())
    store.dispatch(UndoActionCreators.redo())
    expect(store.getState().editor.present.conflict?.currentRevision).toBe(other.revision)
    const blocked = await store.dispatch(saveProcess({ createSnapshot: false }))
    expect(blocked.meta).toMatchObject({ condition: true })
    const copy = await store.dispatch(saveLocalCopy(' (copy)')).unwrap()
    expect(copy.id).not.toBe(stored.id)
    expect(copy.name).toBe('My edits (copy)')
    expect(store.getState().editor.present.currentProcess?.id).toBe(stored.id)
    expect(store.getState().editor.present.isModified).toBe(true)
    expect(await processStorage.loadProcess(stored.id)).toEqual(other)
    await store.dispatch(loadProcess(stored.id)).unwrap()
    expect(store.getState().editor.present).toMatchObject({
      currentProcess: { name: 'Other tab' },
      conflict: null,
      localRevision: other.revision,
      isModified: false,
    })
  })
})
