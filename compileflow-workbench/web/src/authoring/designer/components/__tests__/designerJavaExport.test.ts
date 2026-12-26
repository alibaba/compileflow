import { afterEach, describe, expect, it, vi } from 'vitest'

import { findBuiltInExample } from '@/shared/api/builtInExamples'
import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'

import {
  diagnosticNode,
  downloadJavaCases,
  downloadJavaSource,
  importJavaCases,
  prepareJavaCases,
  prepareJavaSource,
  runWithInput,
} from '../designerJavaExport'

const greeting = () => parseTbbpmXml(findBuiltInExample('learn.tbbpm.greeting')!.code).data!

afterEach(() => {
  vi.useRealTimers()
  vi.restoreAllMocks()
  vi.unstubAllGlobals()
})

describe('Designer local Java export', () => {
  it.each(['', 'bad path', 'a/../b', 'bad\n', 'echo$x', "a'b", 'a"b', '--help', 'a'.repeat(129)])(
    'rejects a non-portable or invalid process code %j without rewriting it',
    (code) => {
      expect(prepareJavaSource({ ...greeting(), code })).toEqual({ issue: 'invalidCode' })
    }
  )

  it('requires a valid design and serializable XML', () => {
    expect(prepareJavaSource({ ...greeting(), connections: [] })).toEqual({
      issue: 'invalidProcess',
    })
    expect(prepareJavaSource({ ...greeting(), name: 'bad\u0000name' })).toEqual({
      issue: 'invalidXml',
    })
  })

  it('isolates every download and revokes object URLs even when a click fails', () => {
    vi.useFakeTimers()
    const createObjectUrl = vi.fn(() => 'blob:test')
    const revokeObjectUrl = vi.fn()
    vi.stubGlobal('URL', { createObjectURL: createObjectUrl, revokeObjectURL: revokeObjectUrl })
    const clicked = vi
      .spyOn(HTMLAnchorElement.prototype, 'click')
      .mockImplementation(() => undefined)
    const source = prepareJavaSource({
      ...greeting(),
      code: 'edited.flow',
      name: 'bad/path/$(echo).txt',
    })
    if ('issue' in source) throw new Error(source.issue)
    const first = downloadJavaSource(source)
    const second = downloadJavaSource(source)
    expect(first.filename).not.toBe(second.filename)
    expect(first.filename).toMatch(/^flow-edited\.flow-[a-f0-9]{16}\.bpm$/)
    expect(first.check).toBe(
      './cf check TBBPM edited.flow "$HOME/Downloads/' + first.filename + '"'
    )
    expect(second.run).toBe('./cf run TBBPM edited.flow "$HOME/Downloads/' + second.filename + '"')
    expect(source.params).toEqual(['name'])
    expect(source.returns).toEqual(['message'])
    expect(createObjectUrl).toHaveBeenCalledWith(source.file)
    clicked.mockImplementationOnce(() => {
      throw new Error('unavailable')
    })
    expect(() => downloadJavaSource(source)).toThrow('unavailable')
    expect(document.querySelector('a[download]')).toBeNull()
    vi.runAllTimers()
    expect(revokeObjectUrl).toHaveBeenCalledTimes(3)
    expect(revokeObjectUrl).toHaveBeenCalledWith('blob:test')
  })

  it('preserves defaults and numeric precision while keeping the JSON inside one Bash argument', () => {
    expect(runWithInput('run', '', [])).toBe('run')
    const input = '{\n\t"amount":9007199254740993.00,"name":"O\'Connor $HOME ! 欢迎 🌍"\n}'
    const command = runWithInput('run', input, ['name', 'amount'])!
    expect(command).toMatch(/^run --input '[^'\r\n\t]+'$/)
    expect(command).toContain('9007199254740993.00')
    expect(command).toContain('O\\u0027Connor')
    expect(JSON.parse(command.split("'")[1])).toEqual(JSON.parse(input))
  })

  it.each([
    '{',
    'null',
    '[]',
    '{"out":1}',
    '{"name":0,"\\u006eame":1}',
    '{"name":[{"k":1,"k":2}]}',
  ])('never falls back to a default run for invalid input %s', (input) => {
    expect(runWithInput('run', input, ['name'])).toBeNull()
  })

  it('only matches an exact node in this flow', () => {
    const flow = greeting()
    expect(diagnosticNode('node=buildGreeting', flow)).toBe('buildGreeting')
    expect(
      diagnosticNode('LINT FAIL CF_RESOURCE_001 node=buildGreeting Missing resource', flow)
    ).toBe('buildGreeting')
    expect(diagnosticNode('node=buildGreetingOrNot', flow)).toBeNull()
    expect(diagnosticNode('any other output node=buildGreeting', flow)).toBeNull()
    expect(diagnosticNode('RUNTIME_CHECK PASS node=buildGreeting', flow)).toBeNull()
  })
})

describe('Local Java regression suites', () => {
  const row = { name: '例一', input: '', expected: '{}' }
  const suite = (rows: (typeof row)[]) => {
    const result = prepareJavaCases(rows, ['name'])
    if ('issue' in result) throw new Error(result.issue)
    return result
  }

  it('preserves JSON number spelling, array order, escaped names and explicit empty output', async () => {
    const input = '{\n "name": 9007199254740993.000\n}'
    const expected = '{"price":0.1234567890123456789,"edges":[1e-308,null,{"k":1},{"k":2}]}'
    const { file } = suite([row, { name: '  "second"  ', input, expected }])
    expect(file.type).toBe('application/json;charset=utf-8')
    const text = await file.text()
    expect(text).toContain(input)
    expect(text).toContain(expected)
    expect(JSON.parse(text)).toEqual([
      { name: row.name, input: {}, expected: {} },
      { name: '"second"', input: JSON.parse(input), expected: JSON.parse(expected) },
    ])
  })

  it.each(['', ' \t', '\u001c', '例一', '  例一  ', '\u001c例一'])(
    'rejects an empty or duplicate case name %j',
    (name) =>
      expect(prepareJavaCases([row, { ...row, name }], [])).toEqual({ issue: 'invalidName' })
  )

  it.each([
    '{',
    'null',
    'true',
    '[]',
    '{} {}',
    '{"k":1,"\\u006b":2}',
    '{"x":[{"a":1,"a":2}]}',
    '{"name":1e2147483648}',
    '{"name":' + '1'.repeat(1001) + '}',
    '{"name":' + '['.repeat(498) + ']'.repeat(498) + '}',
  ])('rejects invalid or ambiguous case JSON at either field (%#)', (json) => {
    expect(prepareJavaCases([{ ...row, input: json }], ['name', 'x', 'k'])).toEqual({
      issue: 'invalidInput',
    })
    expect(prepareJavaCases([{ ...row, expected: json }], [])).toEqual({ issue: 'invalidExpected' })
  })

  it('requires explicit expectations and respects the declared input boundary', () => {
    expect(prepareJavaCases([{ ...row, input: '{"out":1}' }], [])).toEqual({
      issue: 'invalidInput',
    })
    expect(prepareJavaCases([{ ...row, expected: '' }], [])).toEqual({ issue: 'invalidExpected' })
    expect(suite([row]).cases).toEqual([{ ...row, input: '{}' }])
  })

  it('enforces count and UTF-8 byte limits including JSON framing', () => {
    const entries = Array.from({ length: 256 }, (_, index) => ({ ...row, name: String(index) }))
    expect(suite(entries).cases).toHaveLength(256)
    expect(prepareJavaCases([], [])).toEqual({ issue: 'caseCount' })
    expect(prepareJavaCases([...entries, row], [])).toEqual({ issue: 'caseCount' })
    const fill = (value: string) => ({ ...row, expected: JSON.stringify({ v: value }) })
    const compact = JSON.stringify([{ name: row.name, input: {}, expected: { v: '' } }])
    const left = 1024 * 1024 - new Blob([compact]).size
    const value = '文'.repeat(Math.floor(left / 3)) + 'x'.repeat(left % 3)
    expect(suite([fill(value)]).file.size).toBe(1024 * 1024)
    expect(prepareJavaCases([fill(value + 'y')], [])).toEqual({ issue: 'casesTooLarge' })
  })

  it('keeps an exact-limit imported file readable even when pretty printing would overflow', async () => {
    const rows = Array.from({ length: 32 }, (_, index) => ({
      name: String(index),
      input: {},
      expected: { id: '' },
    }))
    rows[0].expected.id = 'x'.repeat(1024 * 1024 - JSON.stringify(rows).length)
    const bytes = JSON.stringify(rows)
    const imported = await importJavaCases(new File([bytes], 'full.cases.json'), [], [])
    if ('issue' in imported) throw new Error(imported.issue)
    expect(await imported.file.text()).toBe(bytes)
    const removed = suite(imported.cases.slice(0, -1))
    expect(removed.file.size).toBeLessThan(1024 * 1024)
    expect(JSON.parse(await removed.file.text())).toEqual(rows.slice(0, -1))
  })

  it('pairs every export with the XML download and never embeds values in its test command', () => {
    vi.useFakeTimers()
    vi.stubGlobal('URL', { createObjectURL: () => 'blob:test', revokeObjectURL: vi.fn() })
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined)
    const source = prepareJavaSource(greeting())
    if ('issue' in source) throw new Error(source.issue)
    const xml = downloadJavaSource(source)
    const { file } = suite([{ name: 'private', input: '{"name":"Alice"}', expected: '{}' }])
    const first = downloadJavaCases(xml, file)
    const next = downloadJavaCases(xml, file)
    expect(next.filename).not.toBe(first.filename)
    expect(next.filename.startsWith(xml.filename + '.')).toBe(true)
    expect(next.command).toBe(
      './cf test TBBPM ' +
        source.code +
        ' "$HOME/Downloads/' +
        xml.filename +
        '" --cases "$HOME/Downloads/' +
        next.filename +
        '"'
    )
    expect(next.command).not.toMatch(/private|Alice/)
    vi.runAllTimers()
  })

  const fromFile = (text: string) =>
    importJavaCases(new File([text], 'test.cases.json'), [row], ['name'])

  it('appends a whole file, preserving field order independence and numeric source text', async () => {
    const input = '{"name":{"value":9007199254740993.00,"nested":[{}]}}'
    const expected = '{"items":[{"k":"} [{\\""},{"n":0.123456789012345678901e+2}]}'
    const result = await fromFile(
      '[{"expected":' + expected + ',"name":"new","\\u0069nput":' + input + '}]'
    )
    if ('issue' in result) throw new Error(result.issue)
    expect(result.cases).toEqual([
      { ...row, input: '{}' },
      { name: 'new', input, expected },
    ])
    const restored = await importJavaCases(
      new File([result.file], 'again.cases.json'),
      [],
      ['name']
    )
    if ('issue' in restored) throw new Error(restored.issue)
    expect(await restored.file.text()).toBe(await result.file.text())
  })

  it.each([
    'null',
    '{}',
    '[]',
    '[null]',
    '[{"name":"x","input":{}}]',
    '[{"name":"x","input":null,"expected":{}}]',
    '[{"name":"x","input":{},"expected":[]}]',
    '[{"name":"x","input":{},"expected":{},"expectedAfter":{}}]',
    '[{"name":"x","\\u006eame":"y","input":{},"expected":{}}]',
    '[{"name":"x","input":{},"expected":{"v":[{"k":1,"\\u006b":2}]}}]',
    '[{"name":"x","input":{},"expected":{}}] {}',
    '[{"name":"x","input":{"stale":123},"expected":{}}]',
    '[{"name":"x","input":{},"expected":{}},{"name":" 例一 ","input":{},"expected":{}}]',
    '[{"name":"x","input":{},"expected":{}},{"name":" x ","input":{},"expected":{}}]',
  ])('rejects a bad file atomically (%#)', async (text) => {
    expect(await fromFile(text)).toHaveProperty('issue')
    expect(row).toEqual({ name: '例一', input: '', expected: '{}' })
  })

  it('enforces both file and merged suite limits and rejects malformed bytes', async () => {
    const large = new File([' '.repeat(1024 * 1024 + 1)], 'large.cases.json')
    const read = vi.spyOn(large, 'arrayBuffer')
    expect(await importJavaCases(large, [], [])).toEqual({ issue: 'casesTooLarge' })
    expect(read).not.toHaveBeenCalled()
    const invalidUtf8 = new File(
      ['[{"name":"', new Uint8Array([0xff]), '","input":{},"expected":{}}]'],
      'a.cases.json'
    )
    expect(await importJavaCases(invalidUtf8, [], [])).toEqual({ issue: 'invalidCases' })
    expect(await importJavaCases(new File([suite([row]).file], 'other.json'), [], [])).toEqual({
      issue: 'invalidCases',
    })
    const entries = Array.from({ length: 256 }, (_, i) => ({
      name: String(i),
      input: {},
      expected: {},
    }))
    expect(await fromFile(JSON.stringify(entries))).toEqual({ issue: 'caseCount' })
    const text = JSON.stringify([
      { name: 'large', input: {}, expected: { value: 'x'.repeat(1024 * 1024 - 75) } },
    ])
    expect(text.length).toBeLessThan(1024 * 1024)
    expect(await fromFile(text)).toEqual({ issue: 'casesTooLarge' })
  })
})
