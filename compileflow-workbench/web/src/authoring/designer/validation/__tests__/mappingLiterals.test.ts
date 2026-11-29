import { describe, expect, it } from 'vitest'

import { mappingFindings } from '../mappingValidation'

describe.each(['bpmn', 'tbbpm'] as const)('%s input literals', (dialect) => {
  const forLiteral = (value: string, dataType?: string, processCall = false) =>
    mappingFindings({
      dialect,
      processCall,
      singleOutput: true,
      outputDataTypeRequired: true,
      processVariableNames: new Set(),
      mappings: [{ direction: 'input', target: 'quantity', dataType, value }],
    })
  it.each([
    'byte',
    'Integer',
    'java.lang.Long',
    'boolean',
    'Boolean',
    'java.lang.Boolean',
    'java.math.BigDecimal',
  ])('rejects both empty and whitespace-only %s with the affected argument', (type) => {
    for (const value of ['', '  ']) {
      expect(forLiteral(value, type)).toEqual([
        { code: 'mapping.blankTypedLiteral', params: { target: 'quantity', type } },
      ])
    }
  })
  it('keeps String literals, single-character spaces, valid numbers and booleans, and defers untyped call mappings', () => {
    expect(forLiteral('', 'java.lang.String')).toEqual([])
    expect(forLiteral(' ', 'char')).toEqual([])
    expect(forLiteral('0', 'int')).toEqual([])
    expect(forLiteral('false', 'boolean')).toEqual([])
    expect(forLiteral('', undefined, true)).toEqual([])
  })
})
