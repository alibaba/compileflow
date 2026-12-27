import { describe, expect, it, vi } from 'vitest'

import { parseComparisonReport, readComparisonReport, type ComparisonReport } from '../report'

function sample(): ComparisonReport {
  return {
    schemaVersion: 1,
    casesSha256: 'd'.repeat(64),
    verdict: 'PASS',
    contract: null,
    requireCallCoverage: true,
    coverageGaps: 0,
    model: 'TBBPM',
    code: 'quote',
    beforeDigest: 'a'.repeat(64),
    afterDigest: 'a'.repeat(64),
    calls: [
      {
        caller: 'quote',
        nodeId: 'priceOrder',
        before: 'pricing',
        after: 'pricing',
        beforeDigest: 'b'.repeat(64),
        afterDigest: 'c'.repeat(64),
        status: 'CHANGED',
      },
    ],
    cases: [
      {
        number: 1,
        name: null,
        status: 'CHANGED',
        beforeStatus: 'PASS',
        afterStatus: 'PASS',
        fields: ['price'],
        before: null,
        after: null,
        beforeCalls: [0],
        afterCalls: [0],
      },
    ],
    passed: 1,
    failed: 0,
    changed: 1,
    incomplete: 0,
    showValues: false,
  }
}

const parse = (input: unknown) => parseComparisonReport(JSON.stringify(input))

describe('local comparison report', () => {
  it('keeps coverage, approval and output changes independent', () => {
    const data = sample()
    data.cases[0].beforeStatus = 'OUTPUT_MISMATCH'
    data.passed = 0
    data.failed = 1
    data.verdict = 'FAIL'
    expect(parse(data)).toEqual(data)
    data.cases[0].afterCalls = []
    data.coverageGaps = 1
    expect(parse(data)).toEqual(data)
  })
  it('distinguishes unknown observations from verified skips and counts a changed site once', () => {
    const data = sample()
    data.verdict = 'INCOMPLETE'
    data.cases[0].beforeCalls = null
    data.cases[0].afterCalls = []
    data.coverageGaps = 1
    expect(parse(data)).toEqual(data)
    expect(() => parse({ ...data, verdict: 'PASS' })).toThrow('invalid')
    data.requireCallCoverage = false
    data.verdict = 'PASS'
    expect(parse(data)).toEqual(data)
  })
  it('accounts for added and removed references only on their existing side', () => {
    const data = sample()
    const call = data.calls[0]
    data.calls = [
      { ...call, before: null, beforeDigest: null, status: 'ADDED' },
      { ...call, nodeId: 'previous', after: null, afterDigest: null, status: 'REMOVED' },
    ]
    data.cases[0].beforeCalls = [1]
    expect(parse(data)).toEqual(data)
    data.cases[0].beforeCalls = [0]
    expect(() => parse(data)).toThrow('invalid')
  })
  it('retains large numbers as text, missing keys, explicit null, and literal markup', () => {
    const data = sample()
    data.showValues = true
    Object.assign(data.cases[0], {
      name: '</script>',
      fields: ['price', 'extra', 'toString'],
      before: { price: '9007199254740992', extra: 'null' },
      after: { price: '9007199254740993', toString: '"ok"' },
    })
    expect(parse(data)).toEqual(data)
  })
  it('permits partial output only on completed sides', () => {
    const data = sample()
    Object.assign(data, {
      incomplete: 1,
      verdict: 'INCOMPLETE',
      changed: 0,
      passed: 0,
      failed: 1,
      showValues: true,
      coverageGaps: 1,
    })
    Object.assign(data.cases[0], {
      name: 'interrupted',
      fields: [],
      before: {},
      afterStatus: 'TRIGGER',
      afterCalls: null,
      status: 'INCOMPLETE',
    })
    expect(parse(data)).toEqual(data)
    data.cases[0].afterCalls = []
    expect(() => parse(data)).toThrow('invalid')
  })
  it.each<[string, (data: ComparisonReport) => void]>([
    [
      'tampered totals',
      (d) => {
        d.passed = 0
      },
    ],
    [
      'wrong coverage summary',
      (d) => {
        d.coverageGaps = 1
      },
    ],
    [
      'masked payload with values',
      (d) => {
        d.cases[0].before = { price: '9001' }
      },
    ],
    [
      'masked payload with name',
      (d) => {
        d.cases[0].name = 'private'
      },
    ],
    [
      'non-canonical references',
      (d) => {
        d.cases[0].afterCalls = [0, 0]
      },
    ],
    [
      'unknown call',
      (d) => {
        d.cases[0].beforeCalls = [1]
      },
    ],
    [
      'missing side digest',
      (d) => {
        d.calls[0].beforeDigest = null
      },
    ],
    [
      'duplicate call',
      (d) => {
        d.calls.push({ ...d.calls[0] })
      },
    ],
    [
      'duplicate field',
      (d) => {
        d.cases[0].fields.push('price')
      },
    ],
    [
      'non consecutive numbering',
      (d) => {
        d.cases[0].number = 2
      },
    ],
    [
      'unchanged case with changed fields',
      (d) => {
        d.cases[0].status = 'UNCHANGED'
        d.changed = 0
      },
    ],
    [
      'oversized call list',
      (d) => {
        d.calls = Array.from({ length: 2049 }, (_, i) => ({ ...d.calls[0], nodeId: String(i) }))
      },
    ],
    [
      'oversized suite',
      (d) => {
        d.cases = Array(257).fill(d.cases[0])
      },
    ],
    [
      'unsupported version',
      (d) => {
        Object.assign(d, { schemaVersion: 3 })
      },
    ],
    [
      'unknown payload',
      (d) => {
        Object.assign(d, { privateInput: {} })
      },
    ],
    [
      'inconsistent status',
      (d) => {
        d.calls[0].status = 'UNCHANGED'
        d.coverageGaps = 0
      },
    ],
  ])('rejects %s', (_, change) => {
    const data = sample()
    change(data)
    expect(() => parse(data)).toThrow(/^invalid$/)
  })
  it('rejects duplicate properties even with equivalent Unicode escapes', () => {
    const text = JSON.stringify(sample())
    expect(() =>
      parseComparisonReport(text.replace('"passed":1', '"p\\u0061ssed":0,"passed":1'))
    ).toThrow('invalid')
  })
  it('refuses oversized files before reading and rejects non UTF-8 or unrelated files without echoing them', async () => {
    const arrayBuffer = vi.fn()
    await expect(
      readComparisonReport({ size: 5 * 1024 * 1024 + 1, arrayBuffer } as unknown as File)
    ).rejects.toThrow('size')
    expect(arrayBuffer).not.toHaveBeenCalled()
    await expect(
      readComparisonReport({
        size: 1,
        arrayBuffer: async () => new Uint8Array([255]).buffer,
      } as File)
    ).rejects.toThrow(/^invalid$/)
    expect(() => parseComparisonReport('private data')).toThrow(/^invalid$/)
  })
})
