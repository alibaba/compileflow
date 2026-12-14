import { z } from 'zod'

import { decimalLongSchema } from '@/shared/contracts/decimalLong'

import { bounded, digest, identifier, isJsonText, requireValid, sameJsonText } from './wire'

const sample = z.int().min(1).max(256)
const input = decimalLongSchema(-(1n << 63n)).nullable()
const output = z.string().refine(isJsonText).nullable()
const violation = z.strictObject({
  sample,
  conflictingCases: bounded(z.int().positive(), 2),
  at: input,
  previousAt: input,
  before: output,
  after: output,
  previous: output,
})
const incomplete = z.strictObject({
  sample,
  reason: z.enum(['NO_OUTPUT', 'MISSING_FIELD', 'NOT_NUMERIC']),
})
const rule = z.strictObject({
  kind: z.enum(['MAX_INCREASE', 'MAX_DECREASE', 'NON_DECREASING', 'UNCHANGED']),
  field: identifier,
  limit: z
    .string()
    .regex(/^(?:0|[1-9]\d{0,1999})(?:\.\d{1,1000})?$/)
    .nullable(),
  violations: z.int().nonnegative(),
  incomplete: z.int().nonnegative(),
  firstViolation: violation.nullable(),
  firstIncomplete: incomplete.nullable(),
})
const probe = z.strictObject({
  id: z.string().regex(/^[A-Za-z][A-Za-z0-9_-]{0,63}$/),
  vary: identifier.nullable(),
  samples: sample,
  rules: bounded(rule, 16, 1),
})
export const verdict = z.enum(['FAIL', 'INCOMPLETE', 'PASS'])
export const contractSchema = z.strictObject({
  sha256: digest,
  status: verdict,
  probes: bounded(probe, 32, 1),
})

export type AcceptanceContract = z.infer<typeof contractSchema>
export type AcceptanceProbe = z.infer<typeof probe>
export type AcceptanceRule = z.infer<typeof rule>

// Runner numeric checks allow scale -1000..1000. Compare at one common scale,
// including integers beyond JS safe precision, without expanding unbounded exponents.
function scaled(value: string | null) {
  requireValid(value !== null && /^-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?$/.test(value))
  const [mantissa, exponent = '0'] = value.split(/[eE]/)
  const scale = (mantissa.split('.')[1]?.length ?? 0) - Number(exponent)
  requireValid(Math.abs(scale) <= 1000)
  return BigInt(mantissa.replace('.', '')) * 10n ** BigInt(1000 - scale)
}

function validateViolation(
  entry: z.infer<typeof violation>,
  rule: AcceptanceRule,
  varies: boolean,
  showValues: boolean
) {
  const { kind, limit } = rule
  const adjacent = kind === 'NON_DECREASING'
  requireValid((entry.at !== null) === (showValues && varies))
  requireValid((entry.previousAt !== null) === (showValues && adjacent))
  if (entry.previousAt !== null && entry.at !== null) {
    requireValid(BigInt(entry.previousAt) < BigInt(entry.at))
  }
  for (const field of ['before', 'after', 'previous'] as const) {
    requireValid((entry[field] !== null) === (showValues && (field !== 'previous' || adjacent)))
  }
  if (!showValues) return
  if (kind === 'UNCHANGED') return requireValid(!sameJsonText(entry.before, entry.after))
  const before = scaled(entry.before)
  const after = scaled(entry.after)
  if (adjacent) requireValid(after < scaled(entry.previous))
  else requireValid((kind === 'MAX_INCREASE' ? after - before : before - after) > scaled(limit))
}

function validateObservations(item: AcceptanceRule, first: number, samples: number) {
  const { violations, incomplete, firstViolation, firstIncomplete } = item
  requireValid((firstViolation !== null) === violations > 0)
  requireValid((firstIncomplete !== null) === incomplete > 0)
  // Counts describe disjoint checks. There must be room after each first observation
  // for all remaining checks of that kind, and after the earlier one for both kinds.
  const end = samples + 1
  const a = firstViolation?.sample ?? end
  const b = firstIncomplete?.sample ?? end
  requireValid(a >= first && b >= first && (a !== b || a === end))
  requireValid(a + violations <= end && b + incomplete <= end)
  requireValid(Math.min(a, b) + violations + incomplete <= end)
}

function validateRule(
  item: AcceptanceRule,
  source: AcceptanceProbe,
  showValues: boolean,
  caseCount: number
) {
  const adjacent = item.kind === 'NON_DECREASING'
  const boundedChange = item.kind === 'MAX_INCREASE' || item.kind === 'MAX_DECREASE'
  requireValid(!adjacent || source.vary !== null)
  requireValid((item.limit !== null) === (showValues && boundedChange))
  requireValid(item.kind !== 'UNCHANGED' || item.firstIncomplete?.reason !== 'NOT_NUMERIC')
  validateObservations(item, adjacent ? 2 : 1, source.samples)
  if (item.firstViolation) {
    // The order is the probe's previous/current input order. Expectations can
    // conflict even when a referenced case failed to execute.
    const cases = item.firstViolation.conflictingCases
    requireValid(cases.length === 0 || cases.length === (adjacent ? 2 : 1))
    requireValid(new Set(cases).size === cases.length && cases.every((n) => n <= caseCount))
    validateViolation(item.firstViolation, item, source.vary !== null, showValues)
  }
}

export function validateContract(
  contract: AcceptanceContract,
  showValues: boolean,
  caseCount: number
) {
  const ids = new Set<string>()
  let samples = 0
  let status: AcceptanceContract['status'] = 'PASS'
  for (const probe of contract.probes) {
    requireValid(!ids.has(probe.id))
    ids.add(probe.id)
    samples += probe.samples
    requireValid(samples <= 256 && (probe.vary === null) === (probe.samples === 1))
    const keys = new Set<string>()
    for (const rule of probe.rules) {
      const key = JSON.stringify([rule.kind, rule.field])
      requireValid(!keys.has(key))
      keys.add(key)
      validateRule(rule, probe, showValues, caseCount)
      if (rule.violations) status = 'FAIL'
      else if (rule.incomplete && status === 'PASS') status = 'INCOMPLETE'
    }
  }
  requireValid(contract.status === status)
}
