import { isExactIdentity } from '@/shared/processes/types/exactIdentity'

export interface ProcessCallReferenceFields {
  code?: unknown
  classpath?: unknown
  version?: unknown
}

export type ProcessCallReferenceIssue = 'invalidReference' | 'targetRequired' | 'targetConflict'

const IDENTIFIER = /^[A-Za-z0-9][A-Za-z0-9._-]*$/

export function processCallReferenceIssue(
  fields: ProcessCallReferenceFields
): ProcessCallReferenceIssue | undefined {
  const { code, classpath, version } = fields
  if (!isValidProcessCode(code)) return 'invalidReference'
  if (classpath === undefined && version === undefined) return 'targetRequired'
  if (classpath !== undefined && version !== undefined) return 'targetConflict'
  if (version !== undefined) {
    return validIdentifier(version, 64) ? undefined : 'invalidReference'
  }
  return typeof classpath === 'string' && validClasspath(classpath) ? undefined : 'invalidReference'
}

function validClasspath(value: string): boolean {
  if (
    !isExactIdentity(value) ||
    value.startsWith('/') ||
    value.includes('\\') ||
    value.includes('*') ||
    value.includes(':')
  ) {
    return false
  }
  return value.split('/').every((segment) => segment !== '' && segment !== '.' && segment !== '..')
}

export function isValidProcessCode(code: unknown): boolean {
  return validIdentifier(code, 128)
}

function validIdentifier(value: unknown, maxLength: number): boolean {
  return (
    typeof value === 'string' &&
    value.length <= maxLength &&
    value === value.trim() &&
    IDENTIFIER.test(value)
  )
}
