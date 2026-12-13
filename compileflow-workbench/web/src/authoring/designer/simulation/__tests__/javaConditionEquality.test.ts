import { describe, expect, it } from 'vitest'

import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'

import { createSimulationEngine, ExecutionState } from '../ProcessSimulationEngine'
import { evaluateSafeJavaCondition, SafeExpressionError } from '../safeExpressionEvaluator'

describe('Java condition equality', () => {
  it.each([
    ['left == right', { left: 1000, right: 1000 }],
    ['left != right', { left: 1000, right: 1000 }],
    ['(left) == (right)', { left: 1000, right: 1000 }],
    ['true || left == right', { left: 1000, right: 1000 }],
    ['false && left != right', { left: 1000, right: 1000 }],
    ['left == right', { left: true, right: true }],
    ['left != right', { left: false, right: false }],
    ['map.get("left") == map.get("right")', { map: { left: 1000, right: 1000 } }],
    ['"value" == value', { value: 'value' }],
  ])('rejects reference equality whose identity is unavailable: %s', (expression, variables) => {
    expect(() => evaluateSafeJavaCondition(expression, variables)).toThrow(SafeExpressionError)
  })

  it.each([
    ['left == 1000', { left: 1000 }, true],
    ['1000 != right', { right: 1000 }, false],
    ['left == -1000', { left: -1000 }, true],
    ['enabled == true', { enabled: true }, true],
    ['(left > 0) == enabled', { left: 1000, enabled: true }, true],
    ['values.size() == count', { values: ['value'], count: 1 }, true],
    ['array.length == count', { array: ['value'], count: 1 }, true],
    ['value.length() == 5', { value: 'value' }, true],
    ['left != null', { left: 1000 }, true],
    ['left == null', { left: null }, true],
    ['value != null && value.length() == 5', { value: null }, false],
    ['true || nullableInteger == 1', { nullableInteger: null }, true],
    ['false && nullableInteger != 1', { nullableInteger: null }, false],
    ['true || nullableInteger != 1', { nullableInteger: null }, true],
  ])(
    'retains equality when primitive operands or null make it unambiguous: %s',
    (expression, variables, expected) => {
      expect(
        evaluateSafeJavaCondition(expression, variables, [
          { name: 'value', type: 'java.lang.String' },
          { name: 'left', type: 'int' },
          { name: 'right', type: 'int' },
          { name: 'enabled', type: 'Boolean' },
          { name: 'count', type: 'int' },
          { name: 'nullableInteger', type: 'Integer' },
          { name: 'values', type: 'java.util.List<String>' },
          { name: 'array', type: 'String[]' },
        ])
      ).toBe(expected)
    }
  )

  it.each(['1 == null', 'false != null', 'true || 1 == null'])(
    'rejects primitive comparison with null: %s',
    (expression) => {
      expect(() => evaluateSafeJavaCondition(expression)).toThrow(SafeExpressionError)
    }
  )

  it.each(['==', '!='])(
    'does not choose a gateway branch from boxed numeric %s',
    async (operator) => {
      // These declared int variables normalize to Integer in the real engine. Separate
      // Integer(1000) inputs compare by identity; JSON preserves only their numeric values.
      const parsed = parseTbbpmXml(`<bpm code="equality.preview">
      <var name="left" dataType="int" inOutType="param"/>
      <var name="right" dataType="int" inOutType="param"/>
      <start id="start"><transition to="choice"/></start>
      <exclusive id="choice">
        <transition to="equal" condition="left ${operator} right"/>
        <transition to="different"/>
      </exclusive>
      <autoTask id="equal"><transition to="end"/></autoTask>
      <autoTask id="different"><transition to="end"/></autoTask>
      <end id="end"/>
    </bpm>`)
      expect(parsed.success, parsed.error?.message).toBe(true)
      const result = await createSimulationEngine(parsed.data!).start({ left: 1000, right: 1000 })
      expect(result.state).toBe(ExecutionState.ERROR)
      expect(result.error).toMatch(/^SIM_ERROR_EXPRESSION_EVALUATION_FAILED:/)
      expect(result.context.path).toEqual(['start', 'choice'])
    }
  )
})
