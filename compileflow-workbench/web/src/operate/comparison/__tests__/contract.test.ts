import { describe, expect, it } from 'vitest'

import { parseComparisonReport } from '../report'

import { threshold } from './threshold'

const parse = (input: unknown) => parseComparisonReport(JSON.stringify(input))

describe('independent acceptance checks', () => {
  it.each([true, false])(
    'separates rule violations from regression and coverage (visible %s)',
    (visible) => {
      const data = threshold(visible)
      expect(parse(data)).toEqual(data)
      expect(() => parse({ ...data, verdict: 'PASS' })).toThrow('invalid')
      data.contract.status = 'PASS'
      expect(() => parse(data)).toThrow('invalid')
    }
  )

  it('requires a complete, explicitly identified report even when no contract was provided', () => {
    const bare = { ...threshold(), verdict: 'PASS', contract: null }
    expect(parse(bare)).toEqual(bare)
    for (const key of ['schemaVersion', 'casesSha256', 'contract', 'verdict']) {
      expect(() => parse({ ...bare, [key]: undefined })).toThrow('invalid')
    }
    expect(() => parse({ ...bare, schemaVersion: 2 })).toThrow('invalid')
    expect(() => parse({ ...bare, casesSha256: 'X'.repeat(64) })).toThrow('invalid')
  })

  it('accepts conflicts in input order regardless of the individual regression results', () => {
    const data = threshold(false)
    data.cases.push({
      ...data.cases[0],
      number: 2,
      beforeStatus: 'EXECUTION_FAILED',
      beforeCalls: null,
      status: 'INCOMPLETE',
      fields: [],
    })
    data.failed = 1
    data.incomplete = 1
    const [step, bound] = data.contract.probes[0].rules
    step.firstViolation!.conflictingCases = [2, 1]
    bound.firstViolation!.conflictingCases = [2]
    expect(parse(data)).toEqual(data)
    bound.firstViolation!.conflictingCases = []
    expect(parse(data)).toEqual(data)
  })

  it('requires a conflict list with existing, distinct case numbers and the right arity', () => {
    const data = threshold(false)
    data.cases.push({ ...data.cases[0], number: 2 })
    data.passed = data.changed = 2
    const [step, bound] = data.contract.probes[0].rules
    for (const conflictingCases of [
      undefined,
      null,
      [0, 1],
      [1, 3],
      [2, 2],
      [1],
      [1, 2, 3],
      [1, 1.5],
      [1, '2'],
    ]) {
      Object.assign(step.firstViolation!, { conflictingCases })
      expect(() => parse(data)).toThrow('invalid')
    }
    step.firstViolation!.conflictingCases = []
    for (const conflictingCases of [undefined, null, [0], [-1], [3], [1, 2]]) {
      Object.assign(bound.firstViolation!, { conflictingCases })
      expect(() => parse(data)).toThrow('invalid')
    }
  })

  it('gives a violation priority over missing evidence, then distinguishes incomplete from passed', () => {
    const data = threshold()
    const [step, change] = data.contract.probes[0].rules
    change.violations = 1
    step.incomplete = 1
    step.firstIncomplete = { sample: 3, reason: 'NOT_NUMERIC' }
    expect(parse(data)).toEqual(data)
    for (const rule of [step, change]) {
      rule.violations = 0
      rule.firstViolation = null
    }
    data.contract.status = 'INCOMPLETE'
    data.verdict = 'INCOMPLETE'
    expect(parse(data)).toEqual(data)
    expect(() => parse({ ...data, verdict: 'PASS' })).toThrow('invalid')
    step.incomplete = 0
    step.firstIncomplete = null
    data.contract.status = 'PASS'
    data.verdict = 'PASS'
    expect(parse(data)).toEqual(data)
  })

  it('supports fixed inputs, exact JSON null and literal objects for unchanged-field rules', () => {
    const data = threshold()
    const probe = data.contract.probes[0]
    const rule = probe.rules[1]
    probe.vary = null
    probe.samples = 1
    probe.rules = [rule]
    rule.kind = 'UNCHANGED'
    rule.limit = null
    rule.violations = 1
    rule.firstViolation = {
      sample: 1,
      conflictingCases: [],
      at: null,
      previousAt: null,
      previous: null,
      before: 'null',
      after: '{"a":"<iframe>"}',
    }
    expect(parse(data)).toEqual(data)
    rule.firstViolation.after = '{"a":3,"a":4}'
    expect(() => parse(data)).toThrow('invalid')
  })

  it('compares unordered objects, ordered arrays and unrounded decimals as the Java runner does', () => {
    const data = threshold()
    const probe = data.contract.probes[0]
    const rule = probe.rules[1]
    probe.rules = [rule]
    rule.kind = 'UNCHANGED'
    rule.limit = null
    const example = rule.firstViolation!
    const equivalent = [
      ['1', '1.0'],
      ['-0.0', '0'],
      ['1e-2147483646', '10e-2147483647'],
      [
        '{"a":1.00,"b":[9007199254740993,{"x":-1E2}]}',
        '{"b":[9007199254740993.0,{"x":-100}],"a":1}',
      ],
    ]
    for (const [before, after] of equivalent) {
      Object.assign(example, { before, after })
      expect(() => parse(data)).toThrow('invalid')
    }
    for (const [before, after] of [
      ['1', '"1"'],
      ['0', '"n0"'],
      ['[1,2]', '[2,1]'],
      ['{"id":9007199254740992}', '{"id":9007199254740993}'],
    ]) {
      Object.assign(example, { before, after })
      expect(parse(data)).toEqual(data)
    }
  })

  it('checks exact decimal limits and adjacent outputs with no JS rounding', () => {
    const data = threshold()
    const [step, increase] = data.contract.probes[0].rules
    const example = step.firstViolation!
    example.previousAt = '9007199254740992'
    example.at = '9007199254740993'
    example.previous = '9007199254740992.02'
    example.after = '9007199254740992.01'
    increase.kind = 'MAX_INCREASE'
    increase.limit = '0.009'
    increase.firstViolation!.before = '9007199254740992'
    increase.firstViolation!.after = '900719925474099201E-2'
    expect(parse(data)).toEqual(data)
    increase.limit = '0.010'
    expect(() => parse(data)).toThrow('invalid')
    increase.limit = '0'
    example.previous = example.after
    expect(() => parse(data)).toThrow('invalid')
    example.previous = '1E+2147483647'
    expect(() => parse(data)).toThrow('invalid')
  })

  it.each([
    { field: 'at', value: '1500' },
    { field: 'previousAt', value: '1499' },
    { field: 'before', value: '1350' },
    { field: 'after', value: '1200' },
    { field: 'previous', value: '1350' },
  ])('rejects a hidden first violation containing $field', ({ field, value }) => {
    const data = threshold(false)
    Object.assign(data.contract.probes[0].rules[0].firstViolation!, { [field]: value })
    expect(() => parse(data)).toThrow(/^invalid$/)
  })

  it('refuses hidden limits and unrecognized fields at each nesting level', () => {
    const data = threshold(false)
    const probe = data.contract.probes[0]
    const rule = probe.rules[1]
    for (const entry of [data.contract, probe, rule, rule.firstViolation!]) {
      Object.assign(entry, { secret: 'private' })
      expect(() => parse(data)).toThrow(/^invalid$/)
      Reflect.deleteProperty(entry, 'secret')
    }
    rule.limit = '200'
    expect(() => parse(data)).toThrow(/^invalid$/)
  })

  it('restricts IDs, unique rules, sample counts and total work', () => {
    const data = threshold()
    const contract = data.contract
    const probe = contract.probes[0]
    const rule = probe.rules[0]
    const invalid = [
      [],
      [probe, probe],
      [{ ...probe, id: '_x' }],
      [{ ...probe, vary: ' ' }],
      [{ ...probe, vary: null }],
      [{ ...probe, samples: 1 }],
      [{ ...probe, rules: [rule, rule] }],
      [{ ...probe, rules: [] }],
      [{ ...probe, rules: Array.from({ length: 17 }, (_, i) => ({ ...rule, field: 'x' + i })) }],
      Array.from({ length: 33 }, (_, i) => ({ ...probe, id: 'p' + i })),
      [
        { ...probe, samples: 254 },
        { ...probe, id: 'other' },
      ],
    ]
    for (const probes of invalid) {
      expect(() => parse({ ...data, contract: { ...contract, probes } })).toThrow('invalid')
    }
  })

  it('requires valid, possible first observations and consistent counts', () => {
    const data = threshold()
    const probe = data.contract.probes[0]
    const [rule] = probe.rules
    const violation = rule.firstViolation!
    for (const entry of [
      { violations: 3 },
      { violations: -1 },
      { violations: 0 },
      { firstViolation: null },
      { limit: '4' },
      { incomplete: 1 },
      { firstIncomplete: { sample: 3, reason: 'NO_OUTPUT' } },
      { incomplete: 1, firstIncomplete: { sample: 2, reason: 'NO_OUTPUT' } },
      { incomplete: 1, firstIncomplete: { sample: 3, reason: 'UNKNOWN' } },
      ...[
        { sample: 1 },
        { sample: 4 },
        { at: null },
        { at: '9223372036854775808' },
        { previousAt: '1500' },
        { before: '"44"' },
        { previous: null },
        { after: undefined },
      ].map((attrs) => ({ firstViolation: { ...violation, ...attrs } })),
    ]) {
      probe.rules = [{ ...rule, ...entry } as typeof rule]
      expect(() => parse(data)).toThrow('invalid')
    }
  })
})
