import { readUtf8File } from '@/shared/fileText'

import { type JavaSuite, maxJavaCases } from './designerJavaExport'

const outcomes = [
  'PASS',
  'TRIGGER',
  'OUTPUT_MISMATCH',
  'INVALID_OUTPUT',
  'EXECUTION_FAILED',
  'PREFLIGHT_FAILED',
  'NOT_RUN',
  'ENGINE_FAILED',
] as const

export type JavaOutcome = (typeof outcomes)[number]
type Result = { compiled: JavaOutcome; interpreted: JavaOutcome }
export type JavaReport = { results: Result[] }
type Issue = 'invalidReport' | 'differentXml' | 'differentCases' | 'digestUnavailable'
type Source = { type: 'BPMN' | 'TBBPM'; code: string; file: Blob }

const invalid = { issue: 'invalidReport' } as const
const hex = /^[a-f0-9]{64}$/

// This reader accepts the versioned FlowCaseReport dialect only. Reconstruct each row
// from its two status codes so conflicting counters, extra tags and skipped rows fail closed.
function requireLine(condition: boolean): asserts condition {
  if (!condition) throw new Error('Invalid CompileFlow report')
}

function outcome(value: string): JavaOutcome {
  const result = outcomes.find((known) => known === value)
  if (!result) throw new Error('Unknown test outcome')
  return result
}

function blocked({ compiled, interpreted }: Result) {
  if (compiled === 'ENGINE_FAILED' || interpreted === 'ENGINE_FAILED') {
    requireLine(compiled === 'ENGINE_FAILED' && interpreted === 'ENGINE_FAILED')
    return true
  }
  const stopped = (v: JavaOutcome) => v === 'NOT_RUN' || v === 'PREFLIGHT_FAILED'
  if (!stopped(compiled) && !stopped(interpreted)) return false
  requireLine(stopped(compiled) && stopped(interpreted))
  requireLine(compiled === 'PREFLIGHT_FAILED' || interpreted === 'PREFLIGHT_FAILED')
  return true
}

function problem(result: Result) {
  const states = [result.compiled, result.interpreted]
  if (states.every((v) => v === 'PASS')) return null
  return states.every((v) => v === 'PASS' || v === 'TRIGGER' || v === 'OUTPUT_MISMATCH')
    ? 'failure'
    : 'error'
}

function parse(text: string) {
  // Reports are written directly to stdout. Do not interpret arbitrary XML or display its text.
  const lines = text.replace(/\r\n/g, '\n').trimEnd().split('\n')
  let i = 0
  const take = () => lines[i++]?.trim() ?? ''
  const expectLine = (line: string) => requireLine(take() === line)
  expectLine('<?xml version="1.0" encoding="UTF-8"?>')
  const suite = take()
  expectLine('<properties>')
  expectLine('<property name="compileflow.binding" value="1"/>')
  function digest(key: string) {
    const line = take()
    const value = line.split('"')[3]
    requireLine(
      hex.test(value) &&
        line === '<property name="compileflow.' + key + '.sha256" value="' + value + '"/>'
    )
    return value
  }
  const definition = digest('definition')
  const cases = digest('cases')
  expectLine('</properties>')
  const results: Result[] = []
  let failures = 0
  let errors = 0
  let stopped: string | undefined
  while (i < lines.length - 1) {
    expectLine('<testcase classname="CompileFlow" name="case-' + (results.length + 1) + '">')
    const first = take()
    const output = first.startsWith('<system-out>') ? first : take()
    const match = /^<system-out>COMPILED ([A-Z_]+) INTERPRETED ([A-Z_]+)<\/system-out>$/.exec(
      output
    )
    if (!match) throw new Error('Missing test status')
    const result = { compiled: outcome(match[1]), interpreted: outcome(match[2]) }
    const status = 'COMPILED ' + result.compiled + ' INTERPRETED ' + result.interpreted
    const stop = blocked(result) ? status : undefined
    if (results.length === 0) stopped = stop
    requireLine(stopped === stop)
    const tag = problem(result)
    if (tag) {
      if (tag === 'failure') failures++
      else errors++
      requireLine(
        first ===
          '<' + tag + ' type="CompileFlow" message="' + status + '">' + status + '</' + tag + '>'
      )
    } else requireLine(first === output)
    expectLine('</testcase>')
    results.push(result)
  }
  requireLine(results.length > 0 && results.length <= maxJavaCases)
  requireLine(
    suite ===
      '<testsuite name="CompileFlow" tests="' +
        results.length +
        '" failures="' +
        failures +
        '" errors="' +
        errors +
        '" skipped="0">'
  )
  expectLine('</testsuite>')
  return { definition, cases, results }
}

async function sha256(file: Blob): Promise<string> {
  const digest = await globalThis.crypto.subtle.digest('SHA-256', await file.arrayBuffer())
  return Array.from(new Uint8Array(digest), (b) => b.toString(16).padStart(2, '0')).join('')
}

export async function readJavaReport(
  file: File,
  source: Source,
  suite: JavaSuite
): Promise<JavaReport | { issue: Issue }> {
  if (!file.name.toLowerCase().endsWith('.xml') || file.size > 256 * 1024) return invalid
  if (!globalThis.crypto?.subtle) return { issue: 'digestUnavailable' }
  try {
    const report = parse(await readUtf8File(file))
    const definition = new Blob([source.type, '\n', source.code, '\n', source.file])
    if ((await sha256(definition)) !== report.definition) return { issue: 'differentXml' }
    if ((await sha256(suite.file)) !== report.cases) return { issue: 'differentCases' }
    return report.results.length === suite.cases.length ? { results: report.results } : invalid
  } catch {
    return invalid
  }
}
