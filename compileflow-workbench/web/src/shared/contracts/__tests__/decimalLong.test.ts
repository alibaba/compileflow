import { describe, expect, it } from 'vitest'

import { decimalLongSchema } from '../decimalLong'

describe('exact decimal identity contract', () => {
  it.each(['9007199254740993', '9223372036854775807'])(
    'preserves %s through JSON read and mutation write',
    (revision) => {
      const response = JSON.parse(`{"revision":"${revision}"}`) as { revision: unknown }
      const expectedRevision = decimalLongSchema(1n).parse(response.revision)
      expect(JSON.stringify({ expectedRevision })).toBe(`{"expectedRevision":"${revision}"}`)
    }
  )

  it('keeps each field lower bound and signed sentinel explicit', () => {
    expect(decimalLongSchema(0n).parse('0')).toBe('0')
    expect(decimalLongSchema(1n).safeParse('0').success).toBe(false)
    expect(decimalLongSchema(-1n).parse('-1')).toBe('-1')
    expect(decimalLongSchema(-(1n << 63n)).parse('-9223372036854775808')).toBe(
      '-9223372036854775808'
    )
  })

  it.each([
    1,
    9007199254740992,
    '',
    ' 1',
    '1 ',
    '1\n',
    '+1',
    '01',
    '-0',
    '1.0',
    '1e1',
    '0x1',
    '9223372036854775808',
    '-9223372036854775809',
  ])('rejects noncanonical, numeric, or out-of-range value %j', (value) => {
    expect(decimalLongSchema(0n).safeParse(value).success).toBe(false)
  })
})
