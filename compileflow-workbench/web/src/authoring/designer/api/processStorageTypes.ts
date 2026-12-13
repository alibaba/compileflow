import type { ProcessModelType } from '@/shared/contracts'

/** Process draft persisted in the browser-local workspace. */
export interface StoredProcess {
  id: string
  /** Opaque CAS token, freshly assigned on every write; never imported or reused. */
  revision: string
  code: string
  name: string
  type: ProcessModelType
  definition: string
  createdAt: number
  updatedAt: number
  description?: string
  category?: string
  tags?: string[]
}

export type NewStoredProcess = Omit<StoredProcess, 'revision'>

export interface ProcessDraftQuery {
  type?: ProcessModelType
  tags?: string[]
  category?: string
  searchTerm?: string
  sortBy?: 'createdAt' | 'updatedAt' | 'name'
  sortOrder?: 'asc' | 'desc'
}

/** Immutable browser-local snapshot of a process definition. */
export interface ProcessSnapshot {
  id: string
  processId: string
  definition: string
  createdAt: number
  changeLog?: string
  tag?: string
}

export interface ProcessTemplate {
  id: string
  name: string
  type: ProcessModelType
  description?: string
  content: string
  category?: string
  tags?: string[]
}

/** Consistent point-in-time view of all browser-local workspace data. */
export interface LocalWorkspaceData {
  processes: StoredProcess[]
  snapshots: ProcessSnapshot[]
  templates: ProcessTemplate[]
}

export interface ImportResult {
  success: number
  skipped: number
  failed: number
  /** Subset of skipped snapshots that did not fit alongside local history. */
  skippedAtCapacity?: number
}
