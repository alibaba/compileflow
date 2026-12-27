import { describe, expect, it } from 'vitest'

import type { InputMapping, OutputMapping, VariableMapping } from '@/shared/processes/types/action'
import type { ProcessVariable } from '@/shared/processes/types/flowDefinition'

import { evaluateSafeJavaCondition } from '../safeExpressionEvaluator'
import {
  applySimulationDefaults,
  prepareSimulationVariables,
  previewScript,
} from '../scriptPreview'

const price: ProcessVariable = {
  name: 'price',
  type: 'Integer',
  inOutType: 'param',
  defaultValue: '7',
}
const total: ProcessVariable = { name: 'total', type: 'Integer', inOutType: 'return' }
const input: InputMapping = {
  direction: 'input',
  target: 'unit',
  source: '(price) * 2',
  dataType: 'int',
}
const output: OutputMapping = { direction: 'output', target: 'total', dataType: 'int' }

function preview(
  source: string,
  mappings: VariableMapping[] = [output],
  targetType = 'Integer',
  language = 'java'
) {
  return previewScript(
    'compute',
    { actionType: 'script', language, source, mappings },
    [price, { ...total, type: targetType }],
    new Map([
      ['price', 7],
      ['total', 40],
      ['local', 10],
    ])
  )
}

describe('mapped scalar script preview', () => {
  it.each([
    ['return 5 / 2;', 2],
    ['return -5 / 2;', -2],
    ['return -5 % 2;', -1],
    ['return (2 + 3) * 4 - 2;', 18],
    ['return unit + 1;', 15],
  ] as const)('previews %s with Java integer semantics', (source, value) => {
    expect(preview(source, [input, output])).toEqual({ target: 'total', value })
  })

  it('does not infer QLExpress concatenation from the declared type of a null value', () => {
    const run = (language: string, source: string) =>
      previewScript(
        'compute',
        {
          actionType: 'script',
          language,
          source,
          mappings: [
            { ...input, dataType: 'String', source: 'price' },
            { ...output, dataType: 'String' },
          ],
        },
        [
          { ...price, type: 'String' },
          { ...total, type: 'String' },
        ],
        new Map([['price', null]])
      )
    expect(run('java', 'return unit + 1;')?.value).toBe('null1')
    expect(() => run('qlexpress', 'unit + 1')).toThrow('SIM_ERROR_SCRIPT_EXPRESSION:compute')
  })

  it('keeps Java floating point separate from provider arithmetic', () => {
    expect(preview('return 7 * 0.1;', [{ ...output, dataType: 'double' }], 'Double')?.value).toBe(
      0.7000000000000001
    )
    expect(() =>
      preview('7 * 0.1', [{ ...output, dataType: 'double' }], 'Double', 'qlexpress')
    ).toThrow('SIM_ERROR_SCRIPT_EXPRESSION:compute')
  })

  it.each(['', '  ', '  text  ', '1 + 1', 'price', 'A\r\nB'])(
    'preserves literal input %j without evaluating it',
    (value) => {
      expect(
        preview(
          'return unit;',
          [
            { direction: 'input', target: 'unit', dataType: 'String', value },
            { ...output, dataType: 'String' },
          ],
          'String'
        )?.value
      ).toBe(value)
    }
  )

  it('converts a typed result only after checking the declared action return type', () => {
    expect(preview('return 42;', [output], 'String')?.value).toBe('42')
    expect(() => preview('return 42;', [{ ...output, dataType: 'String' }], 'String')).toThrow(
      'SIM_ERROR_SCRIPT_OUTPUT:compute'
    )
    expect(() => preview('return null;')).toThrow('SIM_ERROR_SCRIPT_OUTPUT:compute')
    expect(preview('return null;', [{ ...output, dataType: 'Integer' }])?.value).toBeNull()
  })

  it.each([
    'return 2',
    '42;',
    'return null + 1;',
    'return 2147483647 + 1;',
    'return 1 / 0;',
    'return 012;',
    'return 1--2;',
    'return 1; return 2;',
    'return total;',
    'return local;',
    'return unit++;',
    'return unit.intValue();',
    'return unit.get("1");',
    'return -unit;',
    'return\u00a0unit;',
    'return unit.constructor;',
    'return window.location;',
    'return ${unit};',
  ])('stops before writing for %s', (source) => {
    expect(() => preview(source, [input, output])).toThrow('SIM_ERROR_SCRIPT_EXPRESSION:compute')
  })

  it.each(['1+-2', '5 / 2', '5 % 2', 'return 42;', '42; 24;', 'total = 42;'])(
    'does not guess QLExpress semantics for %s',
    (source) => {
      expect(() => preview(source, [output], 'Integer', 'qlexpress')).toThrow(
        'SIM_ERROR_SCRIPT_EXPRESSION:compute'
      )
    }
  )

  it.each([
    { source: 'local' },
    { source: undefined },
    { source: 'price', value: '2' },
    { target: 'class' },
    { metadata: 'effectId' },
    { dataType: 'String' },
    { dataType: undefined },
    { source: 'unit' },
  ])('rejects a malformed input %j before evaluating the body', (change) => {
    expect(() => preview('return 1;', [{ ...input, ...change }, output])).toThrow(
      'SIM_ERROR_SCRIPT_INPUT:compute'
    )
  })

  it('does not accept duplicate local names or dependent local inputs', () => {
    expect(() => preview('return unit;', [input, input, output])).toThrow(
      'SIM_ERROR_SCRIPT_INPUT:compute'
    )
    expect(() =>
      preview('return unit;', [input, { ...input, target: 'other', source: 'unit' }, output])
    ).toThrow('SIM_ERROR_SCRIPT_INPUT:compute')
  })

  it.each(
    [
      [output, output],
      [{ ...output, source: 'unit' }],
      [{ ...output, target: 'local' }],
      [{ ...output, dataType: undefined }],
    ].map((mappings) => ({ mappings }))
  )('rejects invalid output $mappings', ({ mappings }) => {
    expect(() => preview('return 1;', mappings)).toThrow('SIM_ERROR_SCRIPT_OUTPUT:compute')
  })
})

describe('input conversion and defaults', () => {
  it.each([
    ['Integer', ' 42 ', 42],
    ['java.lang.Short', ' 32767 ', 32767],
    ['Byte', -128, -128],
    ['Boolean', 'TRue', true],
    ['String', true, 'true'],
    ['Double', '-1.125', -1.125],
  ] as const)('converts %s using its declared type', (type, value, expected) => {
    expect(
      prepareSimulationVariables([{ ...price, type, defaultValue: undefined }], {
        price: value,
      }).get('price')
    ).toBe(expected)
  })
  it.each([
    ['Boolean', '1'],
    ['Integer', '\u00a02'],
    ['Short', 32768],
    ['Byte', -129],
    ['Double', Number.MAX_SAFE_INTEGER + 1],
    ['Long', '9007199254740993'],
    ['java.math.BigDecimal', '1.00'],
  ] as const)('rejects unsupported %s values', (type, value) => {
    expect(() =>
      prepareSimulationVariables([{ ...price, type, defaultValue: undefined }], { price: value })
    ).toThrow('SIM_ERROR_VARIABLE_TYPE:price')
  })
  it('uses Java blank and trim rules for XML defaults and literal inputs', () => {
    const values = new Map<string, unknown>()
    applySimulationDefaults([{ ...price, defaultValue: '\u2003' }], values)
    expect(values.get('price')).toBeNull()
    for (const space of ['\u00a0', '\ufeff', '\u2007']) {
      expect(() => applySimulationDefaults([{ ...price, defaultValue: space }], values)).toThrow(
        'SIM_ERROR_VARIABLE_DEFAULT:price'
      )
      expect(() =>
        preview('return unit;', [{ ...input, source: undefined, value: space + '7' }, output])
      ).toThrow('SIM_ERROR_SCRIPT_INPUT:compute')
    }
  })
  it('applies defaults only to absent keys and initializes omitted values to null', () => {
    const values = new Map<string, unknown>()
    applySimulationDefaults(
      [price, total, { ...price, name: 'flag', type: 'Boolean', defaultValue: 'false' }],
      values
    )
    expect(Object.fromEntries(values)).toEqual({ price: 7, total: null, flag: false })
    values.set('price', null)
    applySimulationDefaults([price], values)
    expect(values.get('price')).toBeNull()
  })

  it('rejects invalid defaults without publishing partial variables', () => {
    const values = new Map<string, unknown>([['total', 10]])
    expect(() =>
      applySimulationDefaults([price, { ...total, defaultValue: '3.14' }], values)
    ).toThrow('SIM_ERROR_VARIABLE_DEFAULT:total')
    expect(Object.fromEntries(values)).toEqual({ total: 10 })
  })

  it('matches only Boolean.TRUE and does not silently unbox null', () => {
    const declarations = [{ name: 'flag', type: 'Boolean' }]
    expect(evaluateSafeJavaCondition('flag', { flag: null }, declarations)).toBe(false)
    expect(() => evaluateSafeJavaCondition('!flag', { flag: null }, declarations)).toThrow()
  })
})
