import { nanoid } from '@reduxjs/toolkit'
import Dexie from 'dexie'

import type { ProcessModelType } from '@/shared/contracts'

import { LocalProcessConflictError } from './processConflict'
import { db } from './processDatabase'
import { compareProcessSnapshotsNewestFirst } from './processSnapshots'
import type {
  ProcessSnapshot,
  ProcessTemplate,
  StoredProcess,
  NewStoredProcess,
  ProcessDraftQuery,
  LocalWorkspaceData,
  ImportResult,
} from './processStorageTypes'

type SortBy = NonNullable<ProcessDraftQuery['sortBy']>
type SortOrder = NonNullable<ProcessDraftQuery['sortOrder']>

interface ProcessQueryResult {
  processes: StoredProcess[]
  sortedByStorage: boolean
}

const DEFAULT_SORT_BY: SortBy = 'updatedAt'
const DEFAULT_SORT_ORDER: SortOrder = 'desc'
export const MAX_SNAPSHOTS_PER_PROCESS = 100

async function queryProcessesByIndexedFields(
  filters: ProcessDraftQuery,
  sortBy: SortBy,
  sortOrder: SortOrder
): Promise<ProcessQueryResult> {
  const { type } = filters
  if (type && sortBy === 'updatedAt') {
    const query = db.processes
      .where('[type+updatedAt]')
      .between([type, Dexie.minKey], [type, Dexie.maxKey])
    return {
      processes: sortOrder === 'desc' ? await query.reverse().toArray() : await query.toArray(),
      sortedByStorage: true,
    }
  }
  if (type) {
    return {
      processes: await db.processes.where('type').equals(type).toArray(),
      sortedByStorage: false,
    }
  }
  return { processes: await db.processes.toArray(), sortedByStorage: false }
}

function applyProcessFilters(
  processes: StoredProcess[],
  filters: ProcessDraftQuery
): StoredProcess[] {
  return processes
    .filter((process) => matchesTagsAndCategory(process, filters))
    .filter((process) => matchesSearchTerm(process, filters.searchTerm))
}

function matchesTagsAndCategory(process: StoredProcess, filters: ProcessDraftQuery): boolean {
  if (filters.category && process.category !== filters.category) return false
  if (filters.tags?.length && !filters.tags.every((tag) => process.tags?.includes(tag)))
    return false
  return true
}

function matchesSearchTerm(process: StoredProcess, searchTerm?: string): boolean {
  if (!searchTerm) return true
  const term = searchTerm.toLowerCase()
  return process.name.toLowerCase().includes(term) || process.code.toLowerCase().includes(term)
}

function sortProcesses(
  processes: StoredProcess[],
  sortBy: SortBy,
  sortOrder: SortOrder
): StoredProcess[] {
  return processes.sort((a, b) => compareProcessField(a[sortBy], b[sortBy], sortOrder))
}

function compareProcessField(
  aValue: StoredProcess[SortBy],
  bValue: StoredProcess[SortBy],
  sortOrder: SortOrder
): number {
  if (typeof aValue === 'number' && typeof bValue === 'number') {
    return sortOrder === 'asc' ? aValue - bValue : bValue - aValue
  }
  if (typeof aValue === 'string' && typeof bValue === 'string') {
    const comparison = aValue.localeCompare(bValue)
    return sortOrder === 'asc' ? comparison : -comparison
  }
  return 0
}

function requireSameDraftIdentity(
  stored: StoredProcess,
  expected: Pick<NewStoredProcess, 'code' | 'type'>
): void {
  if (stored.code !== expected.code || stored.type !== expected.type) {
    throw new Error(`Draft identity mismatch: ${stored.id}`)
  }
}

function sameSnapshot(left: ProcessSnapshot, right: ProcessSnapshot): boolean {
  return (
    left.id === right.id &&
    left.processId === right.processId &&
    left.definition === right.definition &&
    left.createdAt === right.createdAt &&
    left.changeLog === right.changeLog &&
    left.tag === right.tag
  )
}

async function storeNewSnapshots(
  existing: ProcessSnapshot[],
  additions: ProcessSnapshot[],
  mode: 'save' | 'merge'
): Promise<{ added: number; skippedAtCapacity: number }> {
  const existingIds = new Set(existing.map((snapshot) => snapshot.id))
  const ordered = [...existing, ...additions].sort(compareProcessSnapshotsNewestFirst)
  // A backup can fill vacant slots but must never evict a local recovery point.
  // Read history and reserve those slots in the same transaction as the insert.
  const retained = mode === 'merge' ? new Set(existingIds) : new Set<string>()
  let skippedAtCapacity = 0
  for (let start = 0; start < ordered.length;) {
    let end = start + 1
    while (end < ordered.length && ordered[end].definition === ordered[start].definition) end++
    const run = ordered.slice(start, end)
    const explicit = run.filter(
      (snapshot) =>
        existingIds.has(snapshot.id) ||
        snapshot.changeLog !== undefined ||
        snapshot.tag !== undefined
    )
    // Preserve stored identities and annotations. A new run of automatic snapshots needs one entry.
    const chosen = explicit.length > 0 ? explicit : [ordered[start]]
    for (const snapshot of chosen) {
      if (retained.has(snapshot.id)) continue
      if (retained.size < MAX_SNAPSHOTS_PER_PROCESS) retained.add(snapshot.id)
      else if (mode === 'merge') skippedAtCapacity++
    }
    start = end
  }

  const added = additions.filter((snapshot) => retained.has(snapshot.id))
  if (added.length > 0) {
    await db.snapshots.bulkAdd(added)
    if (mode === 'save') {
      const stale = existing.filter((snapshot) => !retained.has(snapshot.id))
      if (stale.length > 0) await db.snapshots.bulkDelete(stale.map((snapshot) => snapshot.id))
    }
  }
  return { added: added.length, skippedAtCapacity }
}

function escapeRegExp(value: string): string {
  return value.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')
}

async function persistSnapshot(snapshot: ProcessSnapshot): Promise<boolean> {
  if (!(await db.processes.get(snapshot.processId))) {
    throw new Error(`Process not found: ${snapshot.processId}`)
  }

  const sameId = await db.snapshots.get(snapshot.id)
  if (sameId) {
    if (!sameSnapshot(sameId, snapshot)) {
      throw new Error(`Snapshot ID already identifies different content: ${snapshot.id}`)
    }
    return false
  }

  const existing = await db.snapshots.where('processId').equals(snapshot.processId).toArray()
  return (await storeNewSnapshots(existing, [snapshot], 'save')).added === 1
}

export class IndexedDbProcessStorage {
  async insertProcessIfAbsent(process: NewStoredProcess): Promise<boolean> {
    return db.transaction('rw', db.processes, async () => {
      const existing = await db.processes.get(process.id)
      if (existing) {
        requireSameDraftIdentity(existing, process)
        return false
      }
      await db.processes.add({ ...process, revision: nanoid() })
      return true
    })
  }

  async createProcess(process: NewStoredProcess): Promise<StoredProcess> {
    return db.transaction('rw', db.processes, async () => {
      const existing = await db.processes.get(process.id)
      if (existing) throw new LocalProcessConflictError(existing.revision)
      const created = { ...process, revision: nanoid() }
      await db.processes.add(created)
      return created
    })
  }

  async saveProcess(
    process: StoredProcess,
    snapshot?: Omit<ProcessSnapshot, 'definition' | 'processId'>
  ): Promise<StoredProcess> {
    return db.transaction('rw', db.processes, db.snapshots, async () => {
      const existing = await db.processes.get(process.id)
      if (!existing || !process.revision || existing.revision !== process.revision) {
        throw new LocalProcessConflictError(existing?.revision ?? null)
      }
      requireSameDraftIdentity(existing, process)
      const savedProcess: StoredProcess = {
        ...process,
        createdAt: existing.createdAt,
        revision: nanoid(),
      }
      await db.processes.put(savedProcess)
      if (snapshot) {
        await persistSnapshot({
          ...snapshot,
          processId: process.id,
          definition: process.definition,
        })
      }
      return savedProcess
    })
  }

  async loadProcess(id: string): Promise<StoredProcess | null> {
    return (await db.processes.get(id)) ?? null
  }

  async listProcesses(filters?: ProcessDraftQuery): Promise<StoredProcess[]> {
    const activeFilters = filters ?? {}
    const sortBy = activeFilters.sortBy ?? DEFAULT_SORT_BY
    const sortOrder = activeFilters.sortOrder ?? DEFAULT_SORT_ORDER
    const queryResult = await queryProcessesByIndexedFields(activeFilters, sortBy, sortOrder)
    const processes = applyProcessFilters(queryResult.processes, activeFilters)

    return queryResult.sortedByStorage ? processes : sortProcesses(processes, sortBy, sortOrder)
  }

  async deleteProcess(id: string, expectedRevision: string): Promise<void> {
    await db.transaction('rw', db.processes, db.snapshots, async () => {
      const existing = await db.processes.get(id)
      if (!existing || !expectedRevision || existing.revision !== expectedRevision) {
        throw new LocalProcessConflictError(existing?.revision ?? null)
      }
      await db.processes.delete(id)
      await db.snapshots.where('processId').equals(id).delete()
    })
  }

  async getRecentProcesses(limit = 10): Promise<StoredProcess[]> {
    if (!Number.isSafeInteger(limit) || limit < 1) {
      throw new Error('Recent process limit must be a positive integer')
    }
    return db.processes.orderBy('updatedAt').reverse().limit(limit).toArray()
  }

  async saveSnapshot(snapshot: ProcessSnapshot): Promise<boolean> {
    return db.transaction('rw', db.processes, db.snapshots, () => persistSnapshot(snapshot))
  }

  async importProcessSnapshots(
    processId: string,
    snapshots: ProcessSnapshot[],
    expectedOwner?: Pick<NewStoredProcess, 'code' | 'type'>
  ): Promise<ImportResult> {
    return db.transaction('rw', db.processes, db.snapshots, async () => {
      const owner = await db.processes.get(processId)
      if (!owner) throw new Error(`Process not found: ${processId}`)
      if (expectedOwner) requireSameDraftIdentity(owner, expectedOwner)
      const existing = await db.snapshots.where('processId').equals(processId).toArray()
      const stored = await db.snapshots.bulkGet(snapshots.map((snapshot) => snapshot.id))
      const additions = new Map<string, ProcessSnapshot>()
      let failed = 0
      for (const [index, snapshot] of snapshots.entries()) {
        const known = stored[index] ?? additions.get(snapshot.id)
        if (snapshot.processId !== processId || (known && !sameSnapshot(known, snapshot))) {
          failed++
        } else if (!known) {
          additions.set(snapshot.id, snapshot)
        }
      }
      const { added: success, skippedAtCapacity } = await storeNewSnapshots(
        existing,
        [...additions.values()],
        'merge'
      )
      return {
        success,
        skipped: snapshots.length - success - failed,
        failed,
        ...(skippedAtCapacity ? { skippedAtCapacity } : {}),
      }
    })
  }

  async getProcessSnapshots(processId: string): Promise<ProcessSnapshot[]> {
    const snapshots = await db.snapshots.where('processId').equals(processId).toArray()
    snapshots.sort(compareProcessSnapshotsNewestFirst)
    return snapshots
  }

  async saveTemplate(template: ProcessTemplate): Promise<ProcessTemplate> {
    await db.templates.put(template)
    return template
  }

  async insertTemplateIfAbsent(template: ProcessTemplate): Promise<boolean> {
    return db.templates
      .add(template)
      .then(() => true)
      .catch('ConstraintError', () => false)
  }

  async listTemplates(): Promise<ProcessTemplate[]> {
    return db.templates.toArray()
  }

  async getTemplate(id: string): Promise<ProcessTemplate | null> {
    return (await db.templates.get(id)) ?? null
  }

  async suggestAvailableProcessName(baseName: string, type: ProcessModelType): Promise<string> {
    const suffixPattern = new RegExp(`^${escapeRegExp(baseName)} #(\\d+)$`)
    const existingProcesses = await db.processes.where('type').equals(type).toArray()
    let nextSuffix = 0n

    for (const process of existingProcesses) {
      if (process.name === baseName) {
        if (nextSuffix === 0n) nextSuffix = 1n
        continue
      }
      const match = suffixPattern.exec(process.name)
      if (match) {
        const suffix = BigInt(match[1])
        if (suffix >= nextSuffix) nextSuffix = suffix + 1n
      }
    }

    return nextSuffix === 0n ? baseName : `${baseName} #${nextSuffix}`
  }

  async readAll(): Promise<LocalWorkspaceData> {
    return db.transaction('r', db.processes, db.snapshots, db.templates, async () => {
      const [processes, snapshots, templates] = await Promise.all([
        db.processes.toArray(),
        db.snapshots.toArray(),
        db.templates.toArray(),
      ])
      return {
        processes,
        snapshots,
        templates,
      }
    })
  }
}

export const processStorage = new IndexedDbProcessStorage()
