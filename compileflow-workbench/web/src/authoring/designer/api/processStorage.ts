import { z } from 'zod'

import { APP_BUILD_CONFIG } from '@/shared/config/buildConfig'
import { logger } from '@/shared/logging/logger'

import { compareProcessSnapshotsNewestFirst } from './processSnapshots'
import { processStorage } from './processStorage.indexeddb'
import type {
  ProcessSnapshot,
  ProcessTemplate,
  NewStoredProcess,
  ImportResult,
} from './processStorageTypes'

// ==================== Storage Singleton ====================

export { processStorage }

// ==================== Data Export / Import ====================

/** Workbench full-data export format for backup and cross-device transfer. */
export interface WorkbenchDataExport {
  /** Version of the export format. */
  formatVersion: number
  /** Unix timestamp in milliseconds. */
  exportedAt: number
  workbenchVersion: string
  processes: NewStoredProcess[]
  snapshots: ProcessSnapshot[]
  templates: ProcessTemplate[]
}

export type { ImportResult } from './processStorageTypes'

const EXPORT_FORMAT_VERSION = 1
const requiredString = z.string().refine((value) => value.trim().length > 0)
const sourceContent = z
  .string()
  .refine((value) => value.trim().length > 0, 'Source content must not be blank')
const optionalString = z.string().optional()
const timestamp = z.number().int().nonnegative().finite()

const processSchema: z.ZodType<NewStoredProcess> = z
  .object({
    id: requiredString,
    code: requiredString,
    name: requiredString,
    type: z.enum(['BPMN', 'TBBPM']),
    definition: sourceContent,
    createdAt: timestamp,
    updatedAt: timestamp,
    description: optionalString,
    category: optionalString,
    tags: z.array(requiredString).optional(),
  })
  .strict()

const processSnapshotSchema: z.ZodType<ProcessSnapshot> = z
  .object({
    id: requiredString,
    processId: requiredString,
    definition: sourceContent,
    createdAt: timestamp,
    changeLog: optionalString,
    tag: optionalString,
  })
  .strict()

const processTemplateSchema: z.ZodType<ProcessTemplate> = z
  .object({
    id: requiredString,
    name: requiredString,
    type: z.enum(['BPMN', 'TBBPM']),
    description: optionalString,
    content: sourceContent,
    category: optionalString,
    tags: z.array(requiredString).optional(),
  })
  .strict()

// A full backup explicitly includes every collection.
const workbenchDataExportSchema = z
  .object({
    formatVersion: z.literal(EXPORT_FORMAT_VERSION),
    exportedAt: timestamp,
    workbenchVersion: requiredString,
    processes: z.array(processSchema),
    snapshots: z.array(processSnapshotSchema),
    templates: z.array(processTemplateSchema),
  })
  .strict()

const emptyImportResult = (): ImportResult => ({ success: 0, skipped: 0, failed: 0 })

function validateImportData(data: unknown): WorkbenchDataExport {
  if (!data || typeof data !== 'object') {
    throw new Error('Invalid import data: malformed object')
  }
  const formatVersion = Reflect.get(data, 'formatVersion')
  if (formatVersion !== EXPORT_FORMAT_VERSION) {
    throw new Error(
      `Unsupported export format version: ${String(formatVersion)}. Supported: ${EXPORT_FORMAT_VERSION}`
    )
  }
  const parsed = workbenchDataExportSchema.safeParse(data)
  if (!parsed.success) {
    throw new Error(
      `Invalid import data: ${parsed.error.issues[0]?.message ?? 'schema validation failed'}`
    )
  }
  return parsed.data
}

function addImportResults(target: ImportResult, source: ImportResult): void {
  target.success += source.success
  target.skipped += source.skipped
  target.failed += source.failed
  if (source.skippedAtCapacity) {
    target.skippedAtCapacity = (target.skippedAtCapacity ?? 0) + source.skippedAtCapacity
  }
}

export async function exportAllData(): Promise<WorkbenchDataExport> {
  const { processes, snapshots, templates } = await processStorage.readAll()
  return {
    formatVersion: EXPORT_FORMAT_VERSION,
    exportedAt: Date.now(),
    workbenchVersion: APP_BUILD_CONFIG.appVersion,
    processes: processes.map(({ revision: _revision, ...process }) => process),
    snapshots,
    templates,
  }
}

export async function importData(data: unknown): Promise<ImportResult> {
  const validatedData = validateImportData(data)
  const owners = new Map<string, NewStoredProcess>()
  for (const process of validatedData.processes) {
    const previous = owners.get(process.id)
    if (previous && (previous.code !== process.code || previous.type !== process.type)) {
      throw new Error(`Invalid import data: conflicting draft identity ${process.id}`)
    }
    owners.set(process.id, process)
  }
  const result = emptyImportResult()
  addImportResults(result, await importNewProcesses(validatedData.processes))
  addImportResults(result, await importNewSnapshots(validatedData.snapshots, owners))
  addImportResults(result, await importNewTemplates(validatedData.templates))
  return result
}

async function importNewProcesses(processes: NewStoredProcess[]): Promise<ImportResult> {
  const result = emptyImportResult()
  for (const process of processes) {
    try {
      if (await processStorage.insertProcessIfAbsent(process)) {
        result.success++
      } else {
        result.skipped++
      }
    } catch {
      result.failed++
    }
  }
  return result
}

async function importNewSnapshots(
  snapshots: ProcessSnapshot[],
  owners: ReadonlyMap<string, NewStoredProcess>
): Promise<ImportResult> {
  const result = emptyImportResult()
  const byProcess = new Map<string, ProcessSnapshot[]>()
  for (const snapshot of [...snapshots].sort(compareProcessSnapshotsNewestFirst)) {
    const group = byProcess.get(snapshot.processId)
    if (group) group.push(snapshot)
    else byProcess.set(snapshot.processId, [snapshot])
  }
  for (const [processId, group] of byProcess) {
    try {
      addImportResults(
        result,
        await processStorage.importProcessSnapshots(processId, group, owners.get(processId))
      )
    } catch (error) {
      result.failed += group.length
      logger.warn('[importData] snapshot write failed.', { data: { processId, error } })
    }
  }
  return result
}

async function importNewTemplates(templates: ProcessTemplate[]): Promise<ImportResult> {
  const result = emptyImportResult()
  for (const template of templates) {
    try {
      if (await processStorage.insertTemplateIfAbsent(template)) {
        result.success++
      } else {
        result.skipped++
      }
    } catch {
      result.failed++
    }
  }
  return result
}
