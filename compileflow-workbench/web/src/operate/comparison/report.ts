import { z } from 'zod'

import { readUtf8File } from '@/shared/fileText'
import { validTokens } from '@/shared/flowRunnerJson'

import { contractSchema, validateContract, verdict } from './contract'
import { bounded, digest, identifier, isJsonText, requireValid, sameJsonText } from './wire'

const limit = 5 * 1024 * 1024
const maxCalls = 2048
const maxCases = 256
const outcome = z.enum([
  'PASS',
  'OUTPUT_MISMATCH',
  'EXECUTION_FAILED',
  'TRIGGER',
  'INVALID_OUTPUT',
  'MODES_DISAGREE',
])

const call = z.strictObject({
  caller: identifier,
  nodeId: identifier,
  before: identifier.nullable(),
  after: identifier.nullable(),
  beforeDigest: digest.nullable(),
  afterDigest: digest.nullable(),
  status: z.enum(['ADDED', 'REMOVED', 'CHANGED', 'UNCHANGED']),
})

const values = z
  .custom<Record<string, string>>(
    (v) => !!v && typeof v === 'object' && !Array.isArray(v) && Object.values(v).every(isJsonText)
  )
  .nullable()
const visits = bounded(z.int().nonnegative(), maxCalls).nullable()
const row = z.strictObject({
  number: z.int().positive(),
  name: identifier.nullable(),
  status: z.enum(['CHANGED', 'UNCHANGED', 'INCOMPLETE']),
  beforeStatus: outcome,
  afterStatus: outcome,
  fields: bounded(z.string(), 4096),
  before: values,
  after: values,
  beforeCalls: visits,
  afterCalls: visits,
})
const report = z.strictObject({
  schemaVersion: z.literal(1),
  model: z.enum(['BPMN', 'TBBPM']),
  code: identifier,
  beforeDigest: digest,
  afterDigest: digest,
  casesSha256: digest,
  showValues: z.boolean(),
  calls: bounded(call, maxCalls),
  cases: bounded(row, maxCases, 1),
  passed: z.int().nonnegative(),
  failed: z.int().nonnegative(),
  changed: z.int().nonnegative(),
  incomplete: z.int().nonnegative(),
  requireCallCoverage: z.boolean(),
  coverageGaps: z.int().nonnegative(),
  contract: contractSchema.nullable(),
  verdict,
})

export type ComparisonOutcome = z.infer<typeof outcome>
export type ComparisonCase = z.infer<typeof row>
export type ComparisonCall = z.infer<typeof call>
export type ComparisonReport = z.infer<typeof report>

function validateCalls(calls: ComparisonCall[]) {
  const sites = new Set<string>()
  for (const c of calls) {
    const site = JSON.stringify([c.caller, c.nodeId])
    requireValid(!sites.has(site))
    sites.add(site)
    requireValid((c.before === null) === (c.status === 'ADDED'))
    requireValid((c.after === null) === (c.status === 'REMOVED'))
    requireValid((c.beforeDigest === null) === (c.before === null))
    requireValid((c.afterDigest === null) === (c.after === null))
    if (c.status === 'UNCHANGED') {
      requireValid(c.before === c.after && c.beforeDigest === c.afterDigest)
    }
  }
}

function hasOutput(status: ComparisonOutcome) {
  return status === 'PASS' || status === 'OUTPUT_MISMATCH'
}

function validateFields(item: ComparisonCase, showValues: boolean) {
  const fields = new Set(item.fields)
  requireValid(fields.size === item.fields.length)
  requireValid((item.name !== null) === showValues)
  const comparable = hasOutput(item.beforeStatus) && hasOutput(item.afterStatus)
  requireValid((item.status === 'INCOMPLETE') === !comparable)
  requireValid((item.status === 'CHANGED') === Boolean(fields.size))
  for (const side of ['before', 'after'] as const) {
    const map = item[side]
    requireValid(
      (map !== null) ===
        (showValues && hasOutput(side === 'before' ? item.beforeStatus : item.afterStatus))
    )
    if (map) requireValid(Object.keys(map).every((k) => fields.has(k)))
  }
  if (item.before && item.after) {
    for (const field of fields) {
      const a = Object.prototype.hasOwnProperty.call(item.before, field)
        ? item.before[field]
        : undefined
      const b = Object.prototype.hasOwnProperty.call(item.after, field)
        ? item.after[field]
        : undefined
      requireValid(!sameJsonText(a, b))
    }
  }
}

function recordVisits(
  calls: ComparisonCall[],
  seen: Set<number>,
  side: 'before' | 'after',
  indices: number[] | null,
  status: ComparisonOutcome
) {
  if (indices === null) return
  requireValid(hasOutput(status))
  let last = -1
  for (const index of indices) {
    requireValid(index > last && index < calls.length && calls[index][side] !== null)
    seen.add(index)
    last = index
  }
}

function validateRows(calls: ComparisonCall[], cases: ComparisonCase[], showValues: boolean) {
  const before = new Set<number>()
  const after = new Set<number>()
  const names = new Set<string>()
  let passed = 0,
    changed = 0,
    incomplete = 0
  cases.forEach((item, index) => {
    requireValid(item.number === index + 1)
    validateFields(item, showValues)
    if (item.name !== null) {
      requireValid(!names.has(item.name))
      names.add(item.name)
    }
    recordVisits(calls, before, 'before', item.beforeCalls, item.beforeStatus)
    recordVisits(calls, after, 'after', item.afterCalls, item.afterStatus)
    if (item.beforeStatus === 'PASS' && item.afterStatus === 'PASS') passed++
    if (item.status === 'CHANGED') changed++
    if (item.status === 'INCOMPLETE') incomplete++
  })
  const gaps = calls.filter(
    (c, i) =>
      c.status !== 'UNCHANGED' &&
      ((c.before !== null && !before.has(i)) || (c.after !== null && !after.has(i)))
  )
  return { passed, failed: cases.length - passed, changed, incomplete, coverageGaps: gaps.length }
}

function overallVerdict(data: ComparisonReport): ComparisonReport['verdict'] {
  const mismatch = data.cases.some(
    (item) => item.beforeStatus === 'OUTPUT_MISMATCH' || item.afterStatus === 'OUTPUT_MISMATCH'
  )
  if (mismatch || data.contract?.status === 'FAIL') return 'FAIL'
  if (
    data.incomplete ||
    data.contract?.status === 'INCOMPLETE' ||
    (data.requireCallCoverage && data.coverageGaps)
  )
    return 'INCOMPLETE'
  return 'PASS'
}

function decode(source: string): ComparisonReport {
  const parsed: unknown = JSON.parse(source)
  requireValid(validTokens(source))
  const data = report.parse(parsed)
  validateCalls(data.calls)
  const actual = validateRows(data.calls, data.cases, data.showValues)
  for (const key of ['passed', 'failed', 'changed', 'incomplete', 'coverageGaps'] as const) {
    requireValid(data[key] === actual[key])
  }
  if (data.contract) validateContract(data.contract, data.showValues, data.cases.length)
  requireValid(data.verdict === overallVerdict(data))
  return data
}

export function parseComparisonReport(source: string): ComparisonReport {
  if (source.length > limit || new TextEncoder().encode(source).length > limit)
    throw new Error('size')
  try {
    return decode(source)
  } catch {
    // Never show file contents, values or parser diagnostics in a notification.
    throw new Error('invalid')
  }
}

export async function readComparisonReport(file: File): Promise<ComparisonReport> {
  if (file.size > limit) throw new Error('size')
  let source: string
  try {
    source = await readUtf8File(file)
  } catch {
    throw new Error('invalid')
  }
  return parseComparisonReport(source)
}
