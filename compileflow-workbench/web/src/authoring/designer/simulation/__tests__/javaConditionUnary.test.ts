import { describe, expect, it } from 'vitest'

import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'

import { createSimulationEngine, ExecutionState } from '../ProcessSimulationEngine'
import {
  evaluateSafeExpression,
  evaluateSafeJavaCondition,
  SafeExpressionError,
} from '../safeExpressionEvaluator'

describe('Java condition unary minus', () => {
  it.each([
    ['-left > 0', { left: -2147483648 }],
    ['-(left) > 0', { left: -2147483648 }],
    ['-left < 0', { left: 1 }],
    ['-values.size() < 0', { values: ['value'] }],
    ['-(-2147483648) > 0', {}],
    ['- -2147483648 > 0', {}],
    ['-2147483649 < 0', {}],
    ['true || -nullableInteger > 0', { nullableInteger: null }],
  ])('rejects unary arithmetic without a safe direct literal: %s', (expression, variables) => {
    expect(() => evaluateSafeJavaCondition(expression, variables)).toThrow(SafeExpressionError)
  })

  it.each([
    ['-1 < 0', {}],
    ['left == -1000', { left: -1000 }],
    ['-2147483648 < 0', {}],
    ['-0.5 < 0', {}],
  ])('retains safe negative numeric literals: %s', (expression, variables) => {
    expect(evaluateSafeJavaCondition(expression, variables, [{ name: 'left', type: 'int' }])).toBe(
      true
    )
  })

  it('keeps numeric unary operations in script preview', () => {
    expect(evaluateSafeExpression('-left', { left: -2147483648 })).toBe(2147483648)
  })

  it('does not choose a gateway branch using JavaScript unary overflow behavior', async () => {
    const parsed = parseTbbpmXml(`<bpm code="unary.preview">
      <var name="left" dataType="int" inOutType="param"/>
      <start id="start"><transition to="choice"/></start>
      <exclusive id="choice">
        <transition to="positive" condition="-left &gt; 0"/>
        <transition to="nonpositive"/>
      </exclusive>
      <autoTask id="positive"><transition to="end"/></autoTask>
      <autoTask id="nonpositive"><transition to="end"/></autoTask>
      <end id="end"/>
    </bpm>`)
    expect(parsed.success, parsed.error?.message).toBe(true)
    const result = await createSimulationEngine(parsed.data!).start({ left: -2147483648 })
    expect(result.state).toBe(ExecutionState.ERROR)
    expect(result.error).toMatch(/^SIM_ERROR_EXPRESSION_EVALUATION_FAILED:/)
    expect(result.context.path).toEqual(['start', 'choice'])
  })
})
