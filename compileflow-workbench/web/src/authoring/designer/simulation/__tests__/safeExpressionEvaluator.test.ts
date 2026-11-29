import { describe, expect, it } from 'vitest'

import {
  evaluateSafeExpression,
  evaluateSafeJavaCondition,
  SafeExpressionError,
} from '../safeExpressionEvaluator'

describe('safeExpressionEvaluator', () => {
  it.each([
    'value != null && value.startsWith(1)',
    'value != null && value.endsWith(false)',
    'true || values.length > "wrong"',
    'true || values.length == "wrong"',
  ])('rejects known invalid types behind null guards and array lengths: %s', (expression) => {
    expect(() =>
      evaluateSafeJavaCondition(expression, { value: null, values: [] }, [
        { name: 'value', type: 'String' },
        { name: 'values', type: 'String[]' },
      ])
    ).toThrow(SafeExpressionError)
  })

  it.each([
    'true || count',
    'false && !count',
    'true || count.startsWith("x")',
    'true || count.length == 1',
    'true || count == "1"',
    'true || count.isEmpty()',
    'true || -true > 0',
    'false && -"1" > 0',
    'true || -1 > "x"',
  ])('rejects known invalid skipped operand types: %s', (expression) => {
    expect(() =>
      evaluateSafeJavaCondition(expression, { count: 1 }, [{ name: 'count', type: 'int' }])
    ).toThrow(SafeExpressionError)
  })

  it('keeps valid short-circuit null guards without invoking skipped getters', () => {
    let reads = 0
    const variables = {
      value: null,
      get skipped() {
        reads++
        throw new Error('getter executed')
      },
    }
    expect(
      evaluateSafeJavaCondition('value != null && value.startsWith("x")', variables, [
        { name: 'value', type: 'java.lang.String' },
      ])
    ).toBe(false)
    expect(() => evaluateSafeJavaCondition('true || skipped', variables)).toThrow(
      SafeExpressionError
    )
    expect(reads).toBe(0)
  })

  it('rejects nonfinite computed preview results', () => {
    expect(() => evaluateSafeExpression('huge * 2', { huge: Number.MAX_VALUE })).toThrow(
      SafeExpressionError
    )
    expect(() => evaluateSafeExpression('huge * 2 > 0', { huge: Number.MAX_VALUE })).toThrow(
      SafeExpressionError
    )
  })

  it('rejects ambiguous skipped boolean values rather than guessing their type', () => {
    expect(() =>
      evaluateSafeJavaCondition('true || map.get("enabled")', { map: { enabled: 1 } })
    ).toThrow(SafeExpressionError)
  })

  it.each(['1 && true', '"false" || true', '!1', 'true && null'])(
    'rejects nonboolean logical operands: %s',
    (expression) => {
      expect(() => evaluateSafeJavaCondition(expression)).toThrow(SafeExpressionError)
      expect(() => evaluateSafeExpression(expression)).toThrow(SafeExpressionError)
    }
  )

  it.each([
    'true || (1 === 1)',
    'false && (1 + 2 > 0)',
    'true || object.field == null',
    'false && undefined == null',
  ])('validates unsupported Java syntax even in skipped branches: %s', (expression) => {
    expect(() => evaluateSafeJavaCondition(expression, { object: {} })).toThrow(SafeExpressionError)
  })

  it.each(['true || 1', 'false && "bad"', 'true || !1'])(
    'validates skipped nonboolean literals: %s',
    (expression) => {
      expect(() => evaluateSafeJavaCondition(expression)).toThrow(SafeExpressionError)
    }
  )

  it.each([
    '"\\q" == "q"',
    '"\\u0041".equals("u0041")',
    '\'word\'.equals("word")',
    '01 == 1',
    '--1 == 1',
    '"line\nbreak".equals("line\nbreak")',
  ])('does not silently reinterpret unsupported Java literals: %s', (expression) => {
    expect(() => evaluateSafeJavaCondition(expression)).toThrow(SafeExpressionError)
  })

  it('evaluates comparison, logic, and wrapped flow expressions', () => {
    const variables = new Map<string, unknown>([
      ['amount', 1200],
      ['status', 'approved'],
      ['approved', true],
    ])

    expect(evaluateSafeExpression('${amount > 1000 && status == "approved"}', variables)).toBe(true)
    expect(evaluateSafeExpression('amount <= 1000 || approved', variables)).toBe(true)
    expect(evaluateSafeExpression('amount < 1000 && approved', variables)).toBe(false)
  })

  it('returns arithmetic and string values for script simulation', () => {
    const variables = { amount: 250, status: 'approved' }

    expect(evaluateSafeExpression('amount * 0.1', variables)).toBe(25)
    expect(evaluateSafeExpression('"order-" + status', variables)).toBe('order-approved')
  })

  it('supports the expression builder string helpers', () => {
    const variables = { status: 'APPROVED', tags: ['vip', 'paid'] }

    expect(evaluateSafeExpression('status.toLowerCase() == "approved"', variables)).toBe(true)
    expect(evaluateSafeExpression('status.startsWith("APP")', variables)).toBe(true)
    expect(evaluateSafeExpression('contains(tags, "vip")', variables)).toBe(true)
    expect(evaluateSafeExpression('isNotEmpty(status) && length(status) > 3', variables)).toBe(true)
  })

  it('uses Java-compatible short-circuit semantics without skipping validation', () => {
    expect(evaluateSafeExpression('false && 1 / 0 > 1')).toBe(false)
    expect(evaluateSafeExpression('true || parseInt("not-a-number") > 1')).toBe(true)
    expect(() => evaluateSafeExpression('true || unsupported()')).toThrow(
      'Unsupported function: unsupported'
    )
    expect(() => evaluateSafeExpression('false && contains("value")')).toThrow(
      'contains expects 2 argument(s)'
    )
  })

  it('rejects code execution and prototype access without reading host globals', () => {
    expect(() => evaluateSafeExpression('Function("return 1")()', {})).toThrow(SafeExpressionError)
    expect(evaluateSafeExpression('window.location == null', {})).toBe(true)
    expect(
      evaluateSafeExpression('window.location == "/safe"', {
        window: { location: '/safe' },
      })
    ).toBe(true)
    expect(() => evaluateSafeExpression('user.constructor.name == "Object"', { user: {} })).toThrow(
      SafeExpressionError
    )
  })

  it('keeps script map access on own properties and rejects Java access without key identity', () => {
    const variables = { map: { present: 'value', prototype: 'owned' } }

    expect(evaluateSafeExpression('map.get("present")', variables)).toBe('value')
    expect(evaluateSafeExpression('map.get("prototype")', variables)).toBe('owned')
    expect(evaluateSafeExpression('map.get("missing")', variables)).toBeUndefined()
    expect(evaluateSafeExpression('map.get("__proto__")', variables)).toBeUndefined()
    expect(evaluateSafeExpression('map.get("constructor")', variables)).toBeUndefined()
    for (const key of ['missing', '__proto__', 'constructor']) {
      expect(() => evaluateSafeJavaCondition(`map.get("${key}") == null`, variables)).toThrow(
        SafeExpressionError
      )
    }
    expect(() =>
      evaluateSafeJavaCondition('map.get("prototype").equals("owned")', variables)
    ).toThrow(SafeExpressionError)
  })

  it('uses the parser allow-list instead of rejecting harmless string content', () => {
    expect(evaluateSafeExpression('"window.location" == "window.location"')).toBe(true)
    expect(() => evaluateSafeExpression('eval("1")')).toThrow('Unsupported function: eval')
    expect(() => evaluateSafeExpression('a'.repeat(10_001))).toThrow(
      'Expression must contain at most 10000 characters'
    )
  })

  it.each([
    ['left.equals(right)', { left: [1], right: [1] }],
    ['left.equals(right)', { left: 1, right: 1 }],
    ['values.contains(value)', { values: [1], value: 1 }],
    ['values.containsValue(value)', { values: { first: 1 }, value: 1 }],
  ])('rejects Java equality whose declared types are unavailable: %s', (expression, variables) => {
    expect(() => evaluateSafeJavaCondition(expression, variables)).toThrow(SafeExpressionError)
  })

  const processVariableAliases = [
    ['boolean', true, 'java.lang.Boolean'],
    ['byte', 1, 'java.lang.Byte'],
    ['char', 'x', 'java.lang.Character'],
    ['short', 1, 'java.lang.Short'],
    ['int', 1, 'java.lang.Integer'],
    ['long', 1, 'java.lang.Long'],
    ['float', 0.5, 'java.lang.Float'],
    ['double', 0.5, 'java.lang.Double'],
  ] as const

  it.each(processVariableAliases)(
    'uses nullable reference semantics for Process %s declarations',
    (type, value) => {
      const declarations = [{ name: 'value', type }]
      expect(evaluateSafeJavaCondition('value == null', { value }, declarations)).toBe(false)
      expect(evaluateSafeJavaCondition('value != null', { value }, declarations)).toBe(true)
      expect(evaluateSafeJavaCondition('value == null', { value: null }, declarations)).toBe(true)
      expect(evaluateSafeJavaCondition('true || value == null', { value }, declarations)).toBe(true)
    }
  )

  it.each([
    '1 == null',
    'true != null',
    'true || 1 == null',
    '"x".length() == null',
    'false && true == null',
  ])('rejects null comparisons for actual primitive expressions: %s', (expression) => {
    expect(() => evaluateSafeJavaCondition(expression)).toThrow(SafeExpressionError)
  })

  it.each([
    '(1).equals(null)',
    'true.equals(null)',
    '"x".length().equals(null)',
    'false && (1).equals(null)',
  ])('rejects actual primitive method receivers: %s', (expression) => {
    expect(() => evaluateSafeJavaCondition(expression)).toThrow(SafeExpressionError)
  })

  it.each(processVariableAliases)(
    'retains nullable reference comparisons for the boxed form of %s',
    (_type, value, boxedType) => {
      const declarations = [{ name: 'value', type: boxedType }]
      expect(evaluateSafeJavaCondition('value == null', { value }, declarations)).toBe(false)
      expect(evaluateSafeJavaCondition('value == null', { value: null }, declarations)).toBe(true)
    }
  )

  it.each(['byte', 'short', 'int', 'long', 'double'])(
    'keeps Process %s variables as references while allowing literal unboxing',
    (type) => {
      const declarations = [
        { name: 'left', type },
        { name: 'right', type },
      ]
      for (const expression of ['left == right', 'left != right', 'true || left == right']) {
        expect(() =>
          evaluateSafeJavaCondition(expression, { left: 1, right: 1 }, declarations)
        ).toThrow('Java reference equality')
      }
      expect(evaluateSafeJavaCondition('left == 1', { left: 1, right: 2 }, declarations)).toBe(true)
      expect(evaluateSafeJavaCondition('1 != right', { left: 1, right: 2 }, declarations)).toBe(
        true
      )
    }
  )

  it('treats Process boolean declarations as Boolean references', () => {
    const declarations = [
      { name: 'left', type: 'boolean' },
      { name: 'right', type: 'boolean' },
    ]
    for (const right of [true, false]) {
      expect(() =>
        evaluateSafeJavaCondition('left == right', { left: true, right }, declarations)
      ).toThrow('Java reference equality')
    }
    expect(
      evaluateSafeJavaCondition('left == true', { left: true, right: false }, declarations)
    ).toBe(true)
    expect(
      evaluateSafeJavaCondition('right == false', { left: true, right: false }, declarations)
    ).toBe(true)
  })

  it.each([
    ['int', 'java.lang.Integer', 1],
    ['boolean', 'java.lang.Boolean', true],
  ] as const)('keeps reference identity ambiguous between %s and %s', (type, boxedType, value) => {
    expect(() =>
      evaluateSafeJavaCondition('left == right', { left: value, right: value }, [
        { name: 'left', type },
        { name: 'right', type: boxedType },
      ])
    ).toThrow('Java reference equality')
  })

  it('keeps equality between two boxed variables ambiguous', () => {
    expect(() =>
      evaluateSafeJavaCondition('left == right', { left: 1, right: 1 }, [
        { name: 'left', type: 'java.lang.Integer' },
        { name: 'right', type: 'java.lang.Integer' },
      ])
    ).toThrow('Java reference equality')
  })

  it.each(['float', 'java.lang.Float'])(
    'keeps unsupported %s precision fail-closed for Process variables',
    (type) => {
      expect(() =>
        evaluateSafeJavaCondition('value > 0', { value: 0.5 }, [{ name: 'value', type }])
      ).toThrow('Float precision')
    }
  )

  it.each([
    ['int', true, 'value && true'],
    ['boolean', 1, 'value > 0'],
    ['char', 1, 'value > 0'],
    ['char', true, 'value && true'],
  ] as const)('rejects incompatible browser values for declared %s', (type, value, expression) => {
    expect(() =>
      evaluateSafeJavaCondition(expression, { value }, [{ name: 'value', type }])
    ).toThrow(SafeExpressionError)
  })

  it.each([
    ['char', 'char', 'x', 'x', true],
    ['java.lang.Character', 'char', 'x', 'y', false],
    ['java.lang.String', 'char', 'x', 'x', false],
    ['java.lang.Character', 'java.lang.String', 'x', 'x', false],
    ['boolean', 'boolean', true, true, true],
    ['java.lang.Boolean', 'boolean', true, false, false],
    ['java.lang.Boolean', 'char', true, 'x', false],
    ['java.lang.Character', 'boolean', 'x', true, false],
  ] as const)(
    'compares %s.equals(%s) using CF normalized reference declarations',
    (receiverType, argumentType, receiver, argument, expected) => {
      expect(
        evaluateSafeJavaCondition('receiver.equals(argument)', { receiver, argument }, [
          { name: 'receiver', type: receiverType },
          { name: 'argument', type: argumentType },
        ])
      ).toBe(expected)
    }
  )

  it.each(['byte', 'short', 'int', 'long', 'double'])(
    'keeps non-null numeric Process %s equals arguments unsupported',
    (type) => {
      expect(() =>
        evaluateSafeJavaCondition('receiver.equals(argument)', { receiver: true, argument: 1 }, [
          { name: 'receiver', type: 'java.lang.Boolean' },
          { name: 'argument', type },
        ])
      ).toThrow('Java equals requires known String, Character, or Boolean types')
    }
  )

  it.each(['1', '-1', '0.5', '1.0', '"x".length()'])(
    'boxes actual primitive numeric expression %s as unequal to a Boolean receiver',
    (argument) => {
      expect(
        evaluateSafeJavaCondition(`receiver.equals(${argument})`, { receiver: true }, [
          { name: 'receiver', type: 'java.lang.Boolean' },
        ])
      ).toBe(false)
    }
  )

  it('retains null reference arguments and rejects null equals receivers', () => {
    const declarations = [
      { name: 'receiver', type: 'java.lang.Character' },
      { name: 'argument', type: 'java.lang.Character' },
    ]
    expect(
      evaluateSafeJavaCondition(
        'receiver.equals(argument)',
        { receiver: 'x', argument: null },
        declarations
      )
    ).toBe(false)
    expect(() =>
      evaluateSafeJavaCondition(
        'receiver.equals(argument)',
        { receiver: null, argument: 'x' },
        declarations
      )
    ).toThrow(SafeExpressionError)
  })

  it.each(['char', 'boolean', 'int'])(
    'treats a null Process %s equals argument as a null reference',
    (type) => {
      expect(
        evaluateSafeJavaCondition('receiver.equals(argument)', { receiver: true, argument: null }, [
          { name: 'receiver', type: 'java.lang.Boolean' },
          { name: 'argument', type },
        ])
      ).toBe(false)
    }
  )

  it.each([
    ['char', 'xx'],
    ['char', true],
    ['boolean', 1],
  ] as const)('rejects malformed %s reference values in equals', (type, argument) => {
    expect(() =>
      evaluateSafeJavaCondition('receiver.equals(argument)', { receiver: true, argument }, [
        { name: 'receiver', type: 'java.lang.Boolean' },
        { name: 'argument', type },
      ])
    ).toThrow(SafeExpressionError)
  })

  it.each([
    ['int', true],
    ['byte', 128],
    ['long', Number.MAX_SAFE_INTEGER + 1],
    ['float', 0.5],
  ] as const)('retains declared %s shape and range checks in numeric operations', (type, value) => {
    expect(() =>
      evaluateSafeJavaCondition('value > 0', { value }, [{ name: 'value', type }])
    ).toThrow(SafeExpressionError)
  })

  it('retains equality with unambiguous value types and ordinary numeric comparisons', () => {
    const values = ['same']
    const variables = { left: 1, right: 1, enabled: true, values }
    expect(evaluateSafeJavaCondition('left == 1', variables, [{ name: 'left', type: 'int' }])).toBe(
      true
    )
    expect(
      evaluateSafeJavaCondition('enabled.equals(true)', variables, [
        { name: 'enabled', type: 'java.lang.Boolean' },
      ])
    ).toBe(true)
    expect(() => evaluateSafeJavaCondition('values.equals(values)', variables)).toThrow(
      SafeExpressionError
    )
    expect(() => evaluateSafeJavaCondition('values.contains("same")', variables)).toThrow(
      SafeExpressionError
    )
    expect(evaluateSafeExpression('left.equals(right)', variables)).toBe(true)
  })

  it('evaluates the fail-closed Java condition subset without JavaScript coercion', () => {
    const variables = {
      amount: 1200,
      status: 'APPROVED',
      tags: ['vip', 'paid'],
    }

    expect(
      evaluateSafeJavaCondition('amount > 1000', variables, [{ name: 'amount', type: 'int' }])
    ).toBe(true)
    expect(
      evaluateSafeJavaCondition('"APPROVED".equals(status)', variables, [
        { name: 'status', type: 'java.lang.String' },
      ])
    ).toBe(true)
    expect(
      evaluateSafeJavaCondition('tags != null && tags.size() == 2', variables, [
        { name: 'tags', type: 'java.util.List<String>' },
      ])
    ).toBe(true)
  })

  it.each([
    ['amount === 1200', { amount: 1200 }, 'not valid Java'],
    ['contains(tags, "vip")', { tags: ['vip'] }, 'Unqualified function calls'],
    ['status == "APPROVED"', { status: 'APPROVED' }, 'use .equals'],
    ['amount == "1200"', { amount: 1200 }, 'use .equals'],
    ['missing == null', {}, 'Unknown Java condition variable'],
    ['status == undefined', { status: 'APPROVED' }, 'undefined is not a Java literal'],
    ['amount + 1', { amount: 1 }, 'type-dependent'],
    ['amount / 2 > 1', { amount: 5 }, 'type-dependent'],
    ['${amount > 1}', { amount: 5 }, 'raw expression body'],
    ['#{amount > 1}', { amount: 5 }, 'raw expression body'],
  ])('rejects browser-only or type-ambiguous condition %s', (expression, variables, error) => {
    expect(() => evaluateSafeJavaCondition(expression, variables)).toThrow(error)
  })
})
