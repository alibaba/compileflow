import { describe, expect, test } from 'vitest'

import {
  checkJavaConditionExpression,
  findDirectJavaMutation,
  normalizeJavaConditionExpression,
} from '../javaConditionExpression'

describe('findDirectJavaMutation', () => {
  test('accepts raw Java bodies and rejects removed wrapper syntax', () => {
    expect(() => normalizeJavaConditionExpression(' ${amount > 1000} ')).toThrow(
      'raw expression body'
    )
    expect(() => normalizeJavaConditionExpression(' #{ready} ')).toThrow('raw expression body')
    expect(normalizeJavaConditionExpression('amount > 1000')).toBe('amount > 1000')
  })

  test('accepts comparisons and ignores operators inside literals and comments', () => {
    expect(
      findDirectJavaMutation(
        'amount >= 1 && status != null && value == expected && "count++" != text' +
          ' /* total = 1 */ // remaining--\n && active'
      )
    ).toBeUndefined()
  })

  test.each([
    ['enabled = true', '='],
    ['count++ > 0', '++'],
    ['--remaining > 0', '--'],
    ['(flags |= mask) != 0', '|='],
    ['(bits >>>= 1) > 0', '>>>='],
    ['enabled \\u003d true', '='],
    ['count\\uu002b\\u002b > 0', '++'],
    ['// comment\\u000a count++', '++'],
    ['enabled \\u00xx true', 'unicode escape'],
  ])('rejects direct mutation in %s', (expression, operator) => {
    expect(findDirectJavaMutation(expression)).toBe(operator)
  })
})

describe('checkJavaConditionExpression', () => {
  test.each([
    '"{".equals(value)',
    '"([)]".equals(value) && characters[0] == \'}\'',
    'value != null /* ) } ] = */ && value.contains("中文,?{}")',
    'java.util.Objects.equals(left, right) ? true : values[0] > 0',
    '"escaped\\"(".equals(value)',
    '"""\n} (\n""".equals(value)',
    'ready // )\n && enabled',
    '\\u0022value++{\\u0022.equals(text)',
    '"\\\\u003d".equals(text)',
    '"\\u005c\\u006e".equals(text)',
  ])('does not reject valid Java lexical content: %s', (expression) => {
    expect(checkJavaConditionExpression(expression)).toBeUndefined()
  })
  test.each(['(ready))', '([)]', 'values[0 > 1', 'ready && (enabled'])(
    'rejects unbalanced code delimiters: %s',
    (expression) => {
      expect(checkJavaConditionExpression(expression)).toEqual({ kind: 'delimiters' })
    }
  )
  test('uses the same direct mutation and raw Java boundary', () => {
    expect(checkJavaConditionExpression('count++ > 0')).toEqual({
      kind: 'mutation',
      operator: '++',
    })
    expect(checkJavaConditionExpression('${ready}')).toEqual({ kind: 'wrapper' })
  })
})
