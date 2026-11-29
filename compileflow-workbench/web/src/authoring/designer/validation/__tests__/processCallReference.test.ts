import { describe, expect, test } from 'vitest'

import { processCallReferenceIssue } from '../processCallReference'

describe('processCallReferenceIssue', () => {
  test.each(['child.bpm', 'flows/child.bpm', 'flows/child process.bpm'])(
    'accepts canonical Process classpath location %s',
    (classpath) => {
      expect(processCallReferenceIssue({ code: 'child', classpath })).toBeUndefined()
    }
  )

  test.each([
    './child.bpm',
    '../shared/child.bpm',
    '/flows/child.bpm',
    'classpath:/flows/child.bpm',
    'file:/workspace/flows/child.bpm',
    'flows//child.bpm',
    'flows/./child.bpm',
    'flows/*/child.bpm',
    'child\\child.bpm',
    ' child.bpm',
  ])('rejects a non-canonical Process classpath location: %s', (classpath) => {
    expect(processCallReferenceIssue({ code: 'child', classpath })).toBe('invalidReference')
  })

  test.each([
    { name: 'a trailing non-breaking space', classpath: 'child.bpm\u00A0' },
    { name: 'a leading ideographic space', classpath: '\u3000child.bpm' },
    { name: 'an embedded tab', classpath: 'flows/child\tprocess.bpm' },
    { name: 'an embedded next-line control', classpath: 'flows/child\u0085process.bpm' },
    { name: 'an embedded format character', classpath: 'flows/ch\u200Dild.bpm' },
    { name: 'an embedded byte order mark', classpath: 'flows/ch\uFEFFild.bpm' },
    { name: 'an unpaired high surrogate', classpath: 'flows/\uD800.bpm' },
    { name: 'an unpaired low surrogate', classpath: 'flows/\uDC00.bpm' },
  ])('rejects $name in a classpath identity', ({ classpath }) => {
    expect(processCallReferenceIssue({ code: 'child', classpath })).toBe('invalidReference')
  })

  test.each(['flows/订单😀.bpm', 'flows/child\u00A0process.bpm', 'flows/cafe\u0301.bpm'])(
    'accepts exact Unicode classpath text: %s',
    (classpath) => {
      expect(processCallReferenceIssue({ code: 'child', classpath })).toBeUndefined()
    }
  )

  test('does not apply the event length limit to a classpath', () => {
    const classpath = 'flows/' + '😀'.repeat(513) + '.bpm'
    expect(processCallReferenceIssue({ code: 'child', classpath })).toBeUndefined()
  })

  test.each([1, 64])('accepts an exact Version identifier of length %i', (length) => {
    expect(
      processCallReferenceIssue({ code: 'child', version: 'v'.repeat(length) })
    ).toBeUndefined()
  })

  test.each([65, 128])('rejects an oversized Version identifier of length %i', (length) => {
    expect(processCallReferenceIssue({ code: 'child', version: 'v'.repeat(length) })).toBe(
      'invalidReference'
    )
  })

  test('retains the separate 128-character Process code limit', () => {
    expect(processCallReferenceIssue({ code: 'c'.repeat(128), version: 'v1' })).toBeUndefined()
    expect(processCallReferenceIssue({ code: 'c'.repeat(129), version: 'v1' })).toBe(
      'invalidReference'
    )
  })

  test.each([
    { classpath: '', version: 'v1' },
    { classpath: '   ', version: 'v1' },
    { classpath: 'child.bpm', version: '' },
    { classpath: 'child.bpm', version: '   ' },
    { classpath: '', version: '' },
  ])('rejects two declared targets even when one is blank: %j', (targets) => {
    expect(processCallReferenceIssue({ code: 'child', ...targets })).toBe('targetConflict')
  })

  test.each([
    { classpath: '' },
    { classpath: '   ' },
    { version: '' },
    { version: '   ' },
    { classpath: null },
    { version: 1 },
  ])('rejects an invalid declared target: %j', (target) => {
    expect(processCallReferenceIssue({ code: 'child', ...target })).toBe('invalidReference')
  })

  test('requires exactly one classpath or version target', () => {
    expect(processCallReferenceIssue({ code: 'child' })).toBe('targetRequired')
    expect(
      processCallReferenceIssue({ code: 'child', classpath: 'flows/child.bpm', version: 'v1' })
    ).toBe('targetConflict')
    expect(processCallReferenceIssue({ code: 'child', version: 'v1' })).toBeUndefined()
  })
})
