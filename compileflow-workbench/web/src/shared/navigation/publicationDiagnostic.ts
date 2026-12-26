import { requireProcessRevision } from '@/shared/contracts/processContract'

/** A location belongs to the exact draft that the host rejected, not the latest draft. */
export interface PublicationDiagnosticTarget {
  processCode: string
  revision: string
  nodeId: string
  problemCode: string
  fieldPath?: string
}

function boundedIdentifier(value: unknown, maxLength: number): string | undefined {
  return typeof value === 'string' &&
    value.length > 0 &&
    value.length <= maxLength &&
    !/[^a-zA-Z0-9._:-]/.test(value)
    ? value
    : undefined
}

/** Mirrors ProcessPreflightDiagnostic.safeNodeId, measured in Unicode code points. */
export function diagnosticNodeId(value: unknown): string | undefined {
  return typeof value === 'string' &&
    value.length > 0 &&
    value.length <= 1024 &&
    Array.from(value).length <= 512 &&
    !/[^\p{L}\p{M}\p{N}\p{So}._:$-]/u.test(value)
    ? value
    : undefined
}

export function parsePublicationDiagnosticTarget(
  value: unknown
): PublicationDiagnosticTarget | null {
  if (!value || typeof value !== 'object') return null
  const record = value as Record<string, unknown>
  const processCode = boundedIdentifier(record.processCode, 128)
  const nodeId = diagnosticNodeId(record.nodeId)
  const problemCode = boundedIdentifier(record.problemCode, 256)
  if (!processCode || !nodeId || !problemCode) return null
  try {
    const revision = requireProcessRevision(record.revision)
    if (revision.length !== 36) return null
    const fieldPath = boundedIdentifier(record.fieldPath, 128)
    return { processCode, revision, nodeId, problemCode, ...(fieldPath ? { fieldPath } : {}) }
  } catch {
    return null
  }
}

export function readPublicationDiagnosticState(state: unknown, processCode: string | null) {
  if (!processCode || !state || typeof state !== 'object') return null
  const target = parsePublicationDiagnosticTarget(Reflect.get(state, 'publicationDiagnostic'))
  return target?.processCode === processCode ? target : null
}
