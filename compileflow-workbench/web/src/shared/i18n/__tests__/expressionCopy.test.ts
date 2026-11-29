import { describe, expect, it } from 'vitest'

import { evaluateSafeJavaCondition } from '@/authoring/designer/simulation/safeExpressionEvaluator'
import type { ProcessVariable } from '@/authoring/designer/types/flowDefinition'

import en from '../en/authoring'
import zh from '../zh/authoring'

describe.each([
  ['en', en],
  ['zh', zh],
] as const)('expression examples (%s)', (_language, catalog) => {
  it('offers a runnable guard in the expression placeholder', () => {
    const text = catalog['designer.expr.placeholder']
    const expression = text.slice(text.indexOf('variable >'))
    const declarations: ProcessVariable[] = [
      { name: 'variable', type: 'int', inOutType: 'param' },
      { name: 'status', type: 'String', inOutType: 'param' },
    ]
    expect(
      evaluateSafeJavaCondition(expression, { variable: 101, status: 'active' }, declarations)
    ).toBe(true)
    expect(
      evaluateSafeJavaCondition(expression, { variable: 101, status: null }, declarations)
    ).toBe(false)
  })
})
