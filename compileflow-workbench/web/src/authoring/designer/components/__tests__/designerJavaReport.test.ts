import { createHash, webcrypto } from 'node:crypto'

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

import { importJavaCases, type JavaSuite, prepareJavaCases } from '../designerJavaExport'
import { readJavaReport } from '../designerJavaReport'

const xml = '<bpm code="demo" name="你好">\r\n</bpm>'
const source = { type: 'TBBPM', code: 'demo', file: new Blob([xml]) } as const
const example = (name: string) => ({ name, input: '{}', expected: '{"a":9007199254740993}' })
function suite(...names: string[]): JavaSuite {
  const result = prepareJavaCases(names.map(example), [])
  if ('issue' in result) throw new Error(result.issue)
  return result
}

const pair = suite('a', 'b')
const hash = (value: string) => createHash('sha256').update(value).digest('hex')
const file = (value: string) => new File([value], 'checks.xml')
const pass = 'COMPILED PASS INTERPRETED PASS'
const mismatch = 'COMPILED PASS INTERPRETED OUTPUT_MISMATCH'

async function report(statuses: string[] = [pass, mismatch], cases = pair, tag = 'failure') {
  const failed = statuses.filter((s) => s !== pass).length
  const rows = statuses.map((status, i) =>
    [
      '<testcase classname="CompileFlow" name="case-' + (i + 1) + '">',
      ...(status === pass
        ? []
        : [
            '<' + tag + ' type="CompileFlow" message="' + status + '">' + status + '</' + tag + '>',
          ]),
      '<system-out>' + status + '</system-out>',
      '</testcase>',
    ].join('\n')
  )
  return [
    '<?xml version="1.0" encoding="UTF-8"?>',
    '<testsuite name="CompileFlow" tests="' +
      rows.length +
      '" failures="' +
      (tag === 'failure' ? failed : 0) +
      '" errors="' +
      (tag === 'error' ? failed : 0) +
      '" skipped="0">',
    '<properties>',
    '<property name="compileflow.binding" value="1"/>',
    '<property name="compileflow.definition.sha256" value="' + hash('TBBPM\ndemo\n' + xml) + '"/>',
    '<property name="compileflow.cases.sha256" value="' + hash(await cases.file.text()) + '"/>',
    '</properties>',
    ...rows,
    '</testsuite>',
  ].join('\n')
}

describe('Java test report import', () => {
  beforeEach(() => {
    vi.stubGlobal('crypto', webcrypto)
  })
  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('binds exact UTF-8 bytes and keeps the outcome of each mode in case order', async () => {
    const value = file((await report()).replace(/\n/g, '\r\n'))
    expect(await readJavaReport(value, source, pair)).toEqual({
      results: [
        { compiled: 'PASS', interpreted: 'PASS' },
        { compiled: 'PASS', interpreted: 'OUTPUT_MISMATCH' },
      ],
    })
    for (const changed of [
      { type: 'BPMN' } as const,
      { code: 'other' },
      { file: new Blob([xml.trim() + ' ']) },
    ]) {
      expect(await readJavaReport(value, { ...source, ...changed }, pair)).toEqual({
        issue: 'differentXml',
      })
    }
    for (const changed of [
      suite('b', 'a'),
      suite('a'),
      { ...pair, file: new Blob([pair.file, ' ']) },
    ]) {
      expect(await readJavaReport(value, source, changed)).toEqual({ issue: 'differentCases' })
    }
  })

  it.each([
    ['TRIGGER', 'OUTPUT_MISMATCH', 'failure'],
    ['PREFLIGHT_FAILED', 'NOT_RUN', 'error'],
    ['NOT_RUN', 'PREFLIGHT_FAILED', 'error'],
    ['ENGINE_FAILED', 'ENGINE_FAILED', 'error'],
    ['INVALID_OUTPUT', 'EXECUTION_FAILED', 'error'],
  ])(
    'retains %s and %s without treating a trigger or missing result as success',
    async (compiled, interpreted, tag) => {
      const status = 'COMPILED ' + compiled + ' INTERPRETED ' + interpreted
      expect(
        await readJavaReport(file(await report([status, status], pair, tag)), source, pair)
      ).toEqual({ results: Array(2).fill({ compiled, interpreted }) })
    }
  )

  it('reopens a report bound to the imported bytes, not to a reformatted copy', async () => {
    const bytes =
      '[\r\n  {"expected":{"a":9007199254740993},"name":"a","input":{}},\r\n' +
      '  {"name":"b","expected":{"a":9007199254740993},"input":{}}\r\n]\r\n'
    const original = new File([bytes], 'original.cases.json')
    const bound = file(await report([pass, mismatch], { ...pair, file: original }))
    const reopened = await importJavaCases(original, [], [])
    if ('issue' in reopened) throw new Error(reopened.issue)
    expect(reopened.cases).toEqual(pair.cases)
    expect(await readJavaReport(bound, source, reopened)).toHaveProperty('results.length', 2)
    expect(await reopened.file.text()).toEqual(bytes)
    expect(await readJavaReport(bound, source, pair)).toEqual({ issue: 'differentCases' })

    const merged = await importJavaCases(original, [example('other')], [])
    if ('issue' in merged) throw new Error(merged.issue)
    expect(await readJavaReport(bound, source, merged)).toEqual({ issue: 'differentCases' })
  })

  it('checks every count, status, binding, identity and problem marker before showing any results', async () => {
    const text = await report()
    const bad = 'COMPILED PREFLIGHT_FAILED INTERPRETED NOT_RUN'
    for (const invalid of [
      text.replace('binding" value="1', 'binding" value="2'),
      text.replace('compileflow.cases', 'compileflow.definition'),
      text.replace('tests="2"', 'tests="1"'),
      text.replace('failures="1"', 'failures="0"'),
      text.replace('skipped="0"', 'skipped="1"'),
      text.replace('case-2', 'case-1'),
      text.replace('case-1', 'case-0'),
      text.replace(mismatch, pass),
      text.replace('<system-out>' + pass, '<system-out>' + mismatch),
      text.replace('classname="CompileFlow"', 'classname="Other"'),
      text.replace('</testcase>', '<skipped/>\n</testcase>'),
      text.replace('</properties>', '<property name="unexpected" value="1"/>\n</properties>'),
      text.replace('<testsuite', '<!DOCTYPE testsuite>\n<testsuite'),
      text + text,
      text.slice(0, -1),
      await report([pass]),
      await report([bad, pass], pair, 'error'),
      await report([pass, 'COMPILED PASS INTERPRETED NOT_RUN'], pair, 'error'),
      await report(['COMPILED PASS INTERPRETED UNKNOWN', pass], pair, 'error'),
      await report([mismatch, pass], pair, 'error'),
    ]) {
      expect(invalid).not.toBe(text)
      expect(await readJavaReport(file(invalid), source, pair)).toEqual({ issue: 'invalidReport' })
    }
  })

  it('bounds reads, rejects malformed bytes and refuses unchecked data without Web Crypto', async () => {
    const large = file(' '.repeat(256 * 1024 + 1))
    const read = vi.spyOn(large, 'arrayBuffer')
    expect(await readJavaReport(large, source, pair)).toEqual({ issue: 'invalidReport' })
    expect(read).not.toHaveBeenCalled()
    expect(
      await readJavaReport(new File([new Uint8Array([0xff])], 'bad.xml'), source, pair)
    ).toEqual({ issue: 'invalidReport' })
    vi.stubGlobal('crypto', {})
    expect(await readJavaReport(file(await report()), source, pair)).toEqual({
      issue: 'digestUnavailable',
    })
  })

  it('accepts a full 256-case report', async () => {
    const all = suite(...Array.from({ length: 256 }, (_, i) => 'case ' + i))
    const status = 'COMPILED PREFLIGHT_FAILED INTERPRETED PREFLIGHT_FAILED'
    const result = await readJavaReport(
      file(await report(Array(256).fill(status), all, 'error')),
      source,
      all
    )
    expect(result).toHaveProperty('results.length', 256)
  })
})
