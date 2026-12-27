import { isEqual } from 'lodash-es'
import { z } from 'zod'

import { jsonTokens, validTokens } from '@/shared/flowRunnerJson'

export const digest = z.string().regex(/^[a-f0-9]{64}$/)
export const identifier = z.string().refine((s) => s.trim().length > 0)

// Check collection lengths before constructing per-element diagnostics for an imported file.
export function bounded<T>(item: z.ZodType<T>, max: number, min = 0) {
  return z
    .custom<unknown[]>((v) => Array.isArray(v) && v.length >= min && v.length <= max)
    .transform((v) => v.map((entry) => item.parse(entry)))
}

export function isJsonText(value: unknown) {
  if (typeof value !== 'string') return false
  // Validate only. Re-encoding a parsed number would lose the original decimal or integer.
  JSON.parse(value)
  return validTokens(value)
}

// Match FlowCases.same on validated JSON. Prefix strings (including keys) to keep
// them distinct from numbers, and normalize decimals before JS can round them.
function comparableToken(token: string) {
  if (token.startsWith('"')) return '"s' + token.slice(1)
  if (!/^-?\d/.test(token)) return token
  const [mantissa, exponent = '0'] = token.split(/[eE]/)
  const digits = BigInt(mantissa.replace('.', '')).toString()
  if (digits === '0') return '"n0"'
  const coefficient = digits.replace(/0+$/, '')
  const decimals = mantissa.split('.')[1]?.length ?? 0
  const power = Number(exponent) - decimals + (digits.length - coefficient.length)
  return `"n${coefficient}e${power}"`
}

export function sameJsonText(a?: string | null, b?: string | null) {
  if (a === b) return true
  if (a == null || b == null) return false
  return isEqual(
    JSON.parse(a.replace(jsonTokens, comparableToken)),
    JSON.parse(b.replace(jsonTokens, comparableToken))
  )
}

export function requireValid(condition: unknown): asserts condition {
  if (!condition) throw new Error('invalid')
}
