import { handleApiError } from '@/shared/api/errorHandler'

/** Serializable conflict metadata kept separately from editable/undoable content. */
export interface ProcessConflict {
  source: 'local' | 'remote'
  code: string
  status: number
  currentRevision: string | null
  reason: 'changed' | 'deleted'
}

export class LocalProcessConflictError extends Error {
  readonly code = 'LOCAL_PROCESS_CONFLICT'
  constructor(readonly currentRevision: string | null) {
    super(
      currentRevision === null
        ? 'The local draft was deleted'
        : 'The local draft changed in another tab'
    )
    this.name = 'LocalProcessConflictError'
  }
}

export function processConflict(error: unknown): ProcessConflict | null {
  if (error instanceof LocalProcessConflictError) {
    return {
      source: 'local',
      code: error.code,
      status: 409,
      currentRevision: error.currentRevision,
      reason: error.currentRevision === null ? 'deleted' : 'changed',
    }
  }
  const remoteError = handleApiError(error)
  const status = remoteError.context?.statusCode
  if (status === 409 || status === 404) {
    const extensions = remoteError.context?.extensions as Record<string, unknown> | undefined
    const revision = extensions?.currentRevision
    return {
      source: 'remote',
      code: remoteError.code,
      status,
      currentRevision: typeof revision === 'string' ? revision : null,
      reason: status === 404 ? 'deleted' : 'changed',
    }
  }
  return null
}
