import { createUniqueId } from '@/shared/identifiers'

export function generateId(prefix = 'node'): string {
  return `${prefix}_${createUniqueId()}`
}

export function generateCode(prefix: string = 'node'): string {
  return generateId(prefix)
}
