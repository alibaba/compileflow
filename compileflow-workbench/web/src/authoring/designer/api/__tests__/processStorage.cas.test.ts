import { beforeEach, describe, expect, it } from 'vitest'

import { LocalProcessConflictError } from '../processConflict'
import { db } from '../processDatabase'
import { exportAllData, importData } from '../processStorage'
import { IndexedDbProcessStorage } from '../processStorage.indexeddb'
import type { NewStoredProcess } from '../processStorageTypes'

const draft: NewStoredProcess = {
  id: 'shared',
  code: 'shared',
  name: 'Original',
  type: 'TBBPM',
  definition: '<bpm code="shared" name="Original"/>',
  createdAt: 1,
  updatedAt: 1,
}
const firstTab = new IndexedDbProcessStorage()
const secondTab = new IndexedDbProcessStorage()

beforeEach(async () => {
  await db.transaction('rw', db.processes, db.snapshots, db.templates, async () => {
    await db.processes.clear()
    await db.snapshots.clear()
    await db.templates.clear()
  })
})

describe('local draft compare-and-set transactions', () => {
  it('allows one winner for simultaneous stale saves and keeps only its snapshot', async () => {
    const original = await firstTab.createProcess(draft)
    const outcomes = await Promise.allSettled([
      firstTab.saveProcess(
        { ...original, name: 'First', definition: '<bpm name="First"/>' },
        { id: 'first', createdAt: 2 }
      ),
      secondTab.saveProcess(
        { ...original, name: 'Second', definition: '<bpm name="Second"/>' },
        { id: 'second', createdAt: 2 }
      ),
    ])
    expect(outcomes.filter((result) => result.status === 'fulfilled')).toHaveLength(1)
    const winner = outcomes.find((result) => result.status === 'fulfilled')!
    const loser = outcomes.find((result) => result.status === 'rejected')!
    expect(loser.reason).toBeInstanceOf(LocalProcessConflictError)
    expect(loser.reason.currentRevision).toBe(winner.value.revision)
    expect(winner.value.revision).not.toBe(original.revision)
    expect(await firstTab.loadProcess(draft.id)).toEqual(winner.value)
    expect(await firstTab.getProcessSnapshots(draft.id)).toMatchObject([
      { definition: winner.value.definition },
    ])
  })

  it('rejects stale deletion, and saving after deletion cannot recreate the draft or snapshots', async () => {
    const original = await firstTab.createProcess(draft)
    const updated = await secondTab.saveProcess({ ...original, name: 'Newer' })
    await expect(firstTab.deleteProcess(draft.id, original.revision)).rejects.toMatchObject({
      currentRevision: updated.revision,
    })
    expect(await firstTab.loadProcess(draft.id)).toEqual(updated)
    await secondTab.deleteProcess(draft.id, updated.revision)
    await expect(
      firstTab.saveProcess(updated, { id: 'stale', createdAt: 3 })
    ).rejects.toMatchObject({ currentRevision: null })
    expect(await firstTab.loadProcess(draft.id)).toBeNull()
    expect(await firstTab.getProcessSnapshots(draft.id)).toEqual([])
  })

  it('does not let concurrent creation replace the first identity', async () => {
    const results = await Promise.allSettled([
      firstTab.createProcess(draft),
      secondTab.createProcess({ ...draft, name: 'Other' }),
    ])
    expect(results.filter((result) => result.status === 'fulfilled')).toHaveLength(1)
    expect(results.filter((result) => result.status === 'rejected')).toHaveLength(1)
    expect(await firstTab.loadProcess(draft.id)).toMatchObject({ name: 'Original' })
  })

  it('does not export revisions and keeps existing draft revisions on merge import', async () => {
    const original = await firstTab.createProcess(draft)
    const backup = await exportAllData()
    expect(backup.processes[0]).not.toHaveProperty('revision')
    await expect(importData(backup)).resolves.toEqual({ success: 0, skipped: 1, failed: 0 })
    await expect(firstTab.loadProcess(draft.id)).resolves.toEqual(original)
    await expect(
      secondTab.saveProcess({ ...original, name: 'Edited after import' })
    ).resolves.toMatchObject({ name: 'Edited after import' })
  })

  it.each([{ code: 'unrelated' }, { type: 'BPMN' as const }])(
    'rejects a save that changes the immutable draft identity: %j',
    async (identity) => {
      const original = await firstTab.createProcess(draft)
      await expect(
        secondTab.saveProcess({ ...original, ...identity }, { id: 'bad-history', createdAt: 2 })
      ).rejects.toThrow('Draft identity')
      await expect(firstTab.loadProcess(draft.id)).resolves.toEqual(original)
      await expect(firstTab.getProcessSnapshots(draft.id)).resolves.toEqual([])
    }
  )

  it.each([{ code: 'unrelated' }, { type: 'BPMN' as const }])(
    'does not merge a conflicting draft identity or attach its backup history: %j',
    async (identity) => {
      const original = await firstTab.createProcess(draft)
      await firstTab.saveSnapshot({
        id: 'original-snapshot',
        processId: draft.id,
        definition: draft.definition,
        createdAt: 1,
      })
      const before = await firstTab.readAll()
      const backup = await exportAllData()
      backup.processes = [{ ...draft, ...identity }]
      backup.snapshots = [
        {
          id: 'foreign-snapshot',
          processId: draft.id,
          definition: '<bpm code="foreign"/>',
          createdAt: 2,
        },
      ]
      await expect(importData(backup)).resolves.toEqual({ success: 0, skipped: 0, failed: 2 })
      await expect(secondTab.loadProcess(draft.id)).resolves.toEqual(original)
      await expect(secondTab.readAll()).resolves.toEqual(before)
    }
  )

  it('allocates a fresh token after deletion/recreation and merge import', async () => {
    const original = await firstTab.createProcess(draft)
    const backup = await exportAllData()
    await firstTab.deleteProcess(draft.id, original.revision)
    await importData(backup)
    expect((await firstTab.loadProcess(draft.id))?.revision).not.toBe(original.revision)
    await expect(secondTab.saveProcess(original)).rejects.toBeInstanceOf(LocalProcessConflictError)
  })
})
