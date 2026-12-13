import { beforeEach, describe, expect, it } from 'vitest'

import { db } from '../processDatabase'
import type { WorkbenchDataExport } from '../processStorage'
import {
  IndexedDbProcessStorage,
  MAX_SNAPSHOTS_PER_PROCESS as maxSnapshotsPerProcess,
} from '../processStorage.indexeddb'
import type { NewStoredProcess } from '../processStorageTypes'

const EMPTY_XML = '<definitions><process id="empty" /></definitions>'
const TEMPLATE_XML =
  '<definitions><process id="template"><startEvent id="start" /></process></definitions>'

function processDraft(id: string, overrides: Partial<NewStoredProcess> = {}): NewStoredProcess {
  return {
    id,
    code: id.toUpperCase(),
    name: id,
    type: 'BPMN',
    definition: EMPTY_XML,
    createdAt: 1,
    updatedAt: 1,
    ...overrides,
  }
}

describe('IndexedDbProcessStorage', () => {
  let storage: IndexedDbProcessStorage

  beforeEach(async () => {
    storage = new IndexedDbProcessStorage()
    await Promise.all([db.processes.clear(), db.snapshots.clear(), db.templates.clear()])
  })

  it('preserves current drafts and CAS revisions across a database reopen', async () => {
    const created = await storage.createProcess(
      processDraft('reopened-draft', { description: 'Stored description', tags: ['orders'] })
    )
    const saved = await storage.saveProcess({ ...created, name: 'Saved draft', updatedAt: 2 })

    db.close()
    await db.open()

    const loaded = await storage.loadProcess(saved.id)
    expect(loaded).toEqual(saved)
    if (!loaded) throw new Error('Current draft was lost after reopening the database')

    const updated = await storage.saveProcess({ ...loaded, name: 'Edited after reopen' })
    expect(updated.revision).not.toBe(saved.revision)
    await expect(storage.saveProcess(saved)).rejects.toThrow('changed')
    await expect(storage.deleteProcess(saved.id, saved.revision)).rejects.toThrow('changed')
    await expect(storage.loadProcess(saved.id)).resolves.toEqual(updated)
    await storage.deleteProcess(updated.id, updated.revision)
    await expect(storage.loadProcess(updated.id)).resolves.toBeNull()
  })

  it('creates, updates, loads, lists, searches, and deletes local drafts', async () => {
    const original = processDraft('process-a', { name: 'Order approval', tags: ['orders'] })
    const created = await storage.createProcess(original)
    const updated = await storage.saveProcess({
      ...created,
      name: 'Updated order approval',
      updatedAt: 2,
    })
    await storage.createProcess(
      processDraft('process-b', { name: 'Inventory', type: 'TBBPM', updatedAt: 3 })
    )

    await expect(storage.loadProcess(original.id)).resolves.toMatchObject({
      name: 'Updated order approval',
      createdAt: 1,
      updatedAt: 2,
    })
    await expect(storage.listProcesses({ type: 'BPMN' })).resolves.toHaveLength(1)
    await expect(storage.listProcesses({ tags: ['orders'] })).resolves.toHaveLength(1)
    await expect(storage.listProcesses({ searchTerm: 'ORDER' })).resolves.toHaveLength(1)
    await expect(storage.getRecentProcesses(1)).resolves.toMatchObject([{ id: 'process-b' }])

    await storage.deleteProcess(original.id, updated.revision)
    await expect(storage.loadProcess(original.id)).resolves.toBeNull()
  })

  it('rejects invalid recent-process limits', async () => {
    await expect(storage.getRecentProcesses(0)).rejects.toThrow('positive integer')
  })

  it.each(['process', 'template'] as const)(
    'preserves the first record when concurrent merge imports share a %s ID',
    async (kind) => {
      const { importData } = await import('../processStorage')
      const backup = (name: string) => ({
        formatVersion: 1,
        exportedAt: 1,
        workbenchVersion: '2.0.0',
        processes: kind === 'process' ? [processDraft('shared-id', { name })] : [],
        snapshots: [],
        templates:
          kind === 'template'
            ? [{ id: 'shared-id', name, type: 'BPMN', content: TEMPLATE_XML }]
            : [],
      })

      const results = await Promise.all([
        importData(backup('First import')),
        importData(backup('Second import')),
      ])

      expect(results).toEqual([
        { success: 1, skipped: 0, failed: 0 },
        { success: 0, skipped: 1, failed: 0 },
      ])
      const stored =
        kind === 'process'
          ? await storage.loadProcess('shared-id')
          : await storage.getTemplate('shared-id')
      expect(stored?.name).toBe('First import')
    }
  )

  it('stores immutable snapshots newest first', async () => {
    await storage.createProcess(processDraft('snapshot-process'))
    await storage.saveSnapshot({
      id: 'snapshot-1',
      processId: 'snapshot-process',
      definition: '<process id="one" />',
      createdAt: 1,
    })
    await storage.saveSnapshot({
      id: 'snapshot-2',
      processId: 'snapshot-process',
      definition: '<process id="two" />',
      createdAt: 2,
    })
    await storage.saveSnapshot({
      id: 'snapshot-3',
      processId: 'snapshot-process',
      definition: '<process id="three" />',
      createdAt: 2,
    })

    await expect(storage.getProcessSnapshots('snapshot-process')).resolves.toMatchObject([
      { id: 'snapshot-3' },
      { id: 'snapshot-2' },
      { id: 'snapshot-1' },
    ])
  })

  it('atomically saves a process and its snapshot', async () => {
    const created = await storage.createProcess(
      processDraft('snapshot-process', { name: 'Original' })
    )
    const snapshot = {
      id: 'snapshot-1',
      createdAt: 1,
    }
    const original = await storage.saveProcess(created, snapshot)

    const updated = {
      ...original,
      name: 'Updated',
      definition: '<process id="updated" />',
      updatedAt: 2,
    }
    await expect(storage.saveProcess(updated, snapshot)).rejects.toThrow(
      'Snapshot ID already identifies different content'
    )

    await expect(storage.loadProcess(original.id)).resolves.toEqual(original)
    await expect(storage.getProcessSnapshots(original.id)).resolves.toEqual([
      { ...snapshot, processId: original.id, definition: original.definition },
    ])
  })

  it('deduplicates unchanged snapshots', async () => {
    await storage.createProcess(processDraft('snapshot-process'))
    const first = {
      id: 'snapshot-1',
      processId: 'snapshot-process',
      definition: EMPTY_XML,
      createdAt: 1,
    }
    await expect(storage.saveSnapshot(first)).resolves.toBe(true)
    await expect(storage.saveSnapshot({ ...first, id: 'snapshot-2', createdAt: 2 })).resolves.toBe(
      false
    )
    await expect(storage.saveSnapshot({ ...first, id: 'snapshot-0' })).resolves.toBe(false)
    await expect(storage.getProcessSnapshots('snapshot-process')).resolves.toHaveLength(1)
  })

  it('preserves historical state recurrence during out-of-order import', async () => {
    await storage.createProcess(processDraft('snapshot-process'))
    await storage.saveSnapshot({
      id: 'snapshot-new-a',
      processId: 'snapshot-process',
      definition: '<process id="a" />',
      createdAt: 3,
    })
    await storage.saveSnapshot({
      id: 'snapshot-middle-b',
      processId: 'snapshot-process',
      definition: '<process id="b" />',
      createdAt: 2,
    })

    await expect(
      storage.saveSnapshot({
        id: 'snapshot-old-a',
        processId: 'snapshot-process',
        definition: '<process id="a" />',
        createdAt: 1,
      })
    ).resolves.toBe(true)
    await expect(storage.getProcessSnapshots('snapshot-process')).resolves.toMatchObject([
      { id: 'snapshot-new-a' },
      { id: 'snapshot-middle-b' },
      { id: 'snapshot-old-a' },
    ])
  })

  it.each([[1], [5], [1, 4]])(
    'merges a complete backup with existing snapshots at %j without losing repeated transitions',
    async (...existingPositions: number[]) => {
      const { importData } = await import('../processStorage')
      const process = await storage.createProcess(processDraft('overlap'))
      const snapshots = ['A', 'B', 'A', 'B', 'A'].map((name, index) => ({
        id: `snap-${index + 1}`,
        processId: process.id,
        definition: `<${name}/>`,
        createdAt: index + 1,
      }))
      for (const position of existingPositions) await storage.saveSnapshot(snapshots[position - 1])
      const backup = {
        formatVersion: 1,
        workbenchVersion: '2.0.0',
        exportedAt: 5,
        processes: [],
        snapshots,
        templates: [],
      }
      await expect(importData(backup)).resolves.toEqual({
        success: snapshots.length - existingPositions.length,
        skipped: existingPositions.length,
        failed: 0,
      })
      await expect(storage.getProcessSnapshots(process.id)).resolves.toEqual(
        [...snapshots].reverse()
      )
      await expect(importData(backup)).resolves.toEqual({ success: 0, skipped: 5, failed: 0 })
    }
  )

  it('keeps valid backup snapshots when another ID conflicts or its parent is missing', async () => {
    const { importData } = await import('../processStorage')
    const process = await storage.createProcess(processDraft('merge'))
    const existing = { id: 'existing', processId: process.id, definition: '<A/>', createdAt: 1 }
    const added = { ...existing, id: 'new', createdAt: 3, definition: '<B/>' }
    const annotation = { ...existing, id: 'note', createdAt: 2, tag: 'kept' }
    await storage.saveSnapshot(existing)
    const result = await importData({
      formatVersion: 1,
      workbenchVersion: '2.0.0',
      exportedAt: 4,
      processes: [],
      templates: [],
      snapshots: [
        { ...existing, definition: '<C/>' },
        annotation,
        added,
        { ...added, id: 'orphan', processId: 'missing' },
      ],
    })
    expect(result).toEqual({ success: 2, skipped: 0, failed: 2 })
    await expect(storage.getProcessSnapshots(process.id)).resolves.toEqual([
      added,
      annotation,
      existing,
    ])
  })

  it('deduplicates adjacent historical states during out-of-order import', async () => {
    await storage.createProcess(processDraft('snapshot-process'))
    await storage.saveSnapshot({
      id: 'snapshot-new-b',
      processId: 'snapshot-process',
      definition: '<process id="b" />',
      createdAt: 3,
    })
    await storage.saveSnapshot({
      id: 'snapshot-old-a',
      processId: 'snapshot-process',
      definition: '<process id="a" />',
      createdAt: 1,
    })

    await expect(
      storage.saveSnapshot({
        id: 'snapshot-middle-a',
        processId: 'snapshot-process',
        definition: '<process id="a" />',
        createdAt: 2,
      })
    ).resolves.toBe(false)
    await expect(storage.getProcessSnapshots('snapshot-process')).resolves.toMatchObject([
      { id: 'snapshot-new-b' },
      { id: 'snapshot-old-a' },
    ])
  })

  it('preserves annotated snapshots when the definition is unchanged', async () => {
    await storage.createProcess(processDraft('snapshot-process'))
    await storage.saveSnapshot({
      id: 'snapshot-1',
      processId: 'snapshot-process',
      definition: EMPTY_XML,
      createdAt: 1,
    })

    await expect(
      storage.saveSnapshot({
        id: 'snapshot-2',
        processId: 'snapshot-process',
        definition: EMPTY_XML,
        createdAt: 2,
        tag: 'release',
      })
    ).resolves.toBe(true)
  })

  it.each([0, 1])('only fills %i vacant history slots when merging newer backups', async (free) => {
    const { importData } = await import('../processStorage')
    const process = await storage.createProcess(processDraft('merge'))
    const history = (prefix: string, count: number, offset: number) =>
      Array.from({ length: count }, (_, index) => ({
        id: prefix + index,
        processId: process.id,
        definition: `<process id="${prefix}${index}" />`,
        createdAt: offset + index,
      }))
    const local = history('local', maxSnapshotsPerProcess - free, 1)
    const remote = history('remote', maxSnapshotsPerProcess, 1000)
    await db.snapshots.bulkAdd(local)
    const backup = {
      formatVersion: 1,
      workbenchVersion: '2.0.0',
      exportedAt: 3000,
      processes: [],
      snapshots: [...remote, local[0]],
      templates: [],
    }
    const atCapacity = remote.length - free
    await expect(importData(backup)).resolves.toEqual({
      success: free,
      skipped: atCapacity + 1,
      failed: 0,
      skippedAtCapacity: atCapacity,
    })
    await expect(importData(backup)).resolves.toEqual({
      success: 0,
      skipped: remote.length + 1,
      failed: 0,
      skippedAtCapacity: atCapacity,
    })
    db.close()
    await db.open()
    await expect(storage.loadProcess(process.id)).resolves.toEqual(process)
    await expect(storage.getProcessSnapshots(process.id)).resolves.toEqual([
      ...remote.slice(atCapacity),
      ...local.slice().reverse(),
    ])
  })

  it('retains only the newest bounded snapshot set', async () => {
    await storage.createProcess(processDraft('snapshot-process'))
    for (let index = 0; index <= maxSnapshotsPerProcess; index += 1) {
      await storage.saveSnapshot({
        id: `snapshot-${index}`,
        processId: 'snapshot-process',
        definition: `<process id="${index}" />`,
        createdAt: index,
      })
    }

    const snapshots = await storage.getProcessSnapshots('snapshot-process')
    expect(snapshots).toHaveLength(maxSnapshotsPerProcess)
    expect(snapshots[0].id).toBe(`snapshot-${maxSnapshotsPerProcess}`)
    expect(snapshots[snapshots.length - 1]?.id).toBe('snapshot-1')
  })

  it('does not displace a retained snapshot with an older imported candidate', async () => {
    await storage.createProcess(processDraft('snapshot-process'))
    for (let index = 1; index <= maxSnapshotsPerProcess; index += 1) {
      await storage.saveSnapshot({
        id: `snapshot-${index}`,
        processId: 'snapshot-process',
        definition: `<process id="${index}" />`,
        createdAt: index,
      })
    }

    await expect(
      storage.saveSnapshot({
        id: 'snapshot-old',
        processId: 'snapshot-process',
        definition: '<process id="old" />',
        createdAt: 0,
      })
    ).resolves.toBe(false)

    const snapshots = await storage.getProcessSnapshots('snapshot-process')
    expect(snapshots).toHaveLength(maxSnapshotsPerProcess)
    expect(snapshots[snapshots.length - 1]?.id).toBe('snapshot-1')
  })

  it('treats snapshot IDs as immutable identities', async () => {
    await storage.createProcess(processDraft('snapshot-process'))
    const snapshot = {
      id: 'snapshot-1',
      processId: 'snapshot-process',
      definition: '<process id="one" />',
      createdAt: 1,
    }

    await expect(storage.saveSnapshot(snapshot)).resolves.toBe(true)
    await expect(storage.saveSnapshot(snapshot)).resolves.toBe(false)
    await expect(
      storage.saveSnapshot({ ...snapshot, definition: '<process id="changed" />' })
    ).rejects.toThrow('Snapshot ID already identifies different content')
  })

  it('rejects orphan snapshots and deletes snapshots with their draft', async () => {
    await expect(
      storage.saveSnapshot({
        id: 'orphan',
        processId: 'missing',
        definition: EMPTY_XML,
        createdAt: 1,
      })
    ).rejects.toThrow('Process not found: missing')

    const owned = await storage.createProcess(processDraft('owned'))
    await storage.saveSnapshot({
      id: 'owned-snapshot',
      processId: 'owned',
      definition: EMPTY_XML,
      createdAt: 1,
    })
    await storage.deleteProcess('owned', owned.revision)
    await expect(storage.getProcessSnapshots('owned')).resolves.toEqual([])
  })

  it('stores and loads templates', async () => {
    await storage.saveTemplate({
      id: 'template',
      name: 'Template',
      type: 'BPMN',
      content: TEMPLATE_XML,
    })

    await expect(storage.getTemplate('template')).resolves.toMatchObject({
      name: 'Template',
      type: 'BPMN',
      content: TEMPLATE_XML,
    })
  })

  it('opens a built-in or imported template directly without seeding other records', async () => {
    const { BUILT_IN_TEMPLATES, loadDesignerTemplate } = await import('../builtInTemplates')
    const custom = { id: 'custom', type: 'BPMN' as const, name: 'Custom', content: TEMPLATE_XML }
    await storage.saveTemplate(custom)
    await expect(loadDesignerTemplate(BUILT_IN_TEMPLATES[0].id)).resolves.toEqual(
      BUILT_IN_TEMPLATES[0]
    )
    await expect(loadDesignerTemplate(custom.id)).resolves.toEqual(custom)
    await expect(loadDesignerTemplate('missing')).resolves.toBeNull()
    await expect(storage.listTemplates()).resolves.toEqual([custom])
  })

  it('reads a complete workspace view in one storage operation', async () => {
    const process = processDraft('exported')
    await storage.createProcess(process)
    await storage.saveSnapshot({
      id: 'exported-snapshot',
      processId: process.id,
      definition: EMPTY_XML,
      createdAt: 2,
    })
    await storage.saveTemplate({
      id: 'exported-template',
      name: 'Exported template',
      type: 'BPMN',
      content: TEMPLATE_XML,
    })
    await expect(storage.readAll()).resolves.toMatchObject({
      processes: [{ id: process.id }],
      snapshots: [{ id: 'exported-snapshot', processId: process.id }],
      templates: [{ id: 'exported-template' }],
    })
  })

  it('generates names after the largest existing numeric suffix', async () => {
    await storage.createProcess(processDraft('one', { name: 'Order' }))
    await storage.createProcess(processDraft('two', { name: 'Order #3' }))
    await expect(storage.suggestAvailableProcessName('Order', 'BPMN')).resolves.toBe('Order #4')
    await expect(storage.suggestAvailableProcessName('Order', 'TBBPM')).resolves.toBe('Order')
  })

  it('advances a numeric suffix beyond JavaScript number precision', async () => {
    await storage.createProcess(processDraft('imported', { name: 'Order #9007199254740992' }))
    await expect(storage.suggestAvailableProcessName('Order', 'BPMN')).resolves.toBe(
      'Order #9007199254740993'
    )
  })

  it.each(['snapshots', 'templates'] as const)(
    'rejects imports missing %s without changing stored data',
    async (missingSection) => {
      const { exportAllData, importData } = await import('../processStorage')
      const existing = await storage.createProcess(processDraft('existing-process'))
      await storage.saveSnapshot({
        id: 'existing-snapshot',
        processId: existing.id,
        definition: EMPTY_XML,
        createdAt: 2,
      })
      await storage.saveTemplate({
        id: 'existing-template',
        name: 'Existing template',
        type: 'BPMN',
        content: TEMPLATE_XML,
      })
      const before = await storage.readAll()
      const incomplete: Partial<WorkbenchDataExport> = await exportAllData()
      delete incomplete[missingSection]

      const failure = await importData(incomplete).then(
        () => undefined,
        (error: unknown) => error
      )

      await expect(storage.readAll()).resolves.toEqual(before)
      expect(failure).toBeInstanceOf(Error)
      expect((failure as Error).message).toContain('Invalid import data')
    }
  )

  it('keeps stored snapshots and templates when imported sections are explicitly empty', async () => {
    const { exportAllData, importData } = await import('../processStorage')
    const existing = await storage.createProcess(processDraft('existing-process'))
    await storage.saveSnapshot({
      id: 'existing-snapshot',
      processId: existing.id,
      definition: EMPTY_XML,
      createdAt: 2,
    })
    await storage.saveTemplate({
      id: 'existing-template',
      name: 'Existing template',
      type: 'BPMN',
      content: TEMPLATE_XML,
    })
    const before = await storage.readAll()
    const backup = await exportAllData()

    await expect(importData({ ...backup, snapshots: [], templates: [] })).resolves.toEqual({
      success: 0,
      skipped: 1,
      failed: 0,
    })
    await expect(storage.readAll()).resolves.toEqual(before)
  })
})
