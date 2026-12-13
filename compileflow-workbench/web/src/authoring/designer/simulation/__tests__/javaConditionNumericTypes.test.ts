import { describe, expect, it } from 'vitest'

import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'

import { createSimulationEngine, ExecutionState } from '../ProcessSimulationEngine'
import { evaluateSafeJavaCondition, SafeExpressionError } from '../safeExpressionEvaluator'

const declared = (type: string) => [{ name: 'value', type }]

describe('Java numeric type evidence in browser conditions', () => {
  it.each(
    ['float', 'Float', 'java.lang.Float'].flatMap((type) =>
      ['==', '!=', '<', '<=', '>', '>='].map((operator) => [type, operator])
    )
  )('rejects %s %s instead of applying double precision', (type, operator) => {
    expect(() =>
      evaluateSafeJavaCondition(`value ${operator} 0.1`, { value: 0.1 }, declared(type))
    ).toThrow(SafeExpressionError)
  })

  it('rejects Float and Long promotion rather than comparing the JSON numbers', () => {
    expect(() =>
      evaluateSafeJavaCondition('value < other', { value: 16777216, other: 16777217 }, [
        { name: 'value', type: 'Float' },
        { name: 'other', type: 'Long' },
      ])
    ).toThrow(SafeExpressionError)
  })

  it.each([
    'value == 1',
    'value != 1',
    'value > 0',
    'value <= 1',
    'map.get("count") == 1',
    'map.get("count") >= 0',
    'true || value > 0',
    'false && map.get("count") == 1',
  ])('rejects numbers without declared Java types: %s', (expression) => {
    expect(() => evaluateSafeJavaCondition(expression, { value: 1, map: { count: 1 } })).toThrow(
      SafeExpressionError
    )
  })

  it.each([
    ['byte', -129],
    ['Byte', 128],
    ['java.lang.Byte', 1.5],
    ['short', -32769],
    ['Short', 32768],
    ['java.lang.Short', 1.5],
    ['int', -2147483649],
    ['Integer', 2147483648],
    ['java.lang.Integer', 1.5],
    ['long', 9007199254740992],
    ['Long', -9007199254740992],
    ['java.lang.Long', 1.5],
  ] as const)('rejects a JSON value outside %s: %s', (type, value) => {
    for (const expression of ['value > 0', 'value == 1']) {
      expect(() => evaluateSafeJavaCondition(expression, { value }, declared(type))).toThrow(
        SafeExpressionError
      )
    }
  })

  it.each([
    ['byte', -128],
    ['Byte', 127],
    ['java.lang.Byte', 0],
    ['short', -32768],
    ['Short', 32767],
    ['java.lang.Short', 0],
    ['int', -2147483648],
    ['Integer', 2147483647],
    ['java.lang.Integer', 1],
    ['long', -9007199254740991],
    ['Long', 9007199254740991],
    ['java.lang.Long', 0],
    ['double', 0.1],
    ['Double', -0.1],
    ['java.lang.Double', 1.5],
  ] as const)('retains representable %s values: %s', (type, value) => {
    expect(evaluateSafeJavaCondition('value > 0', { value }, declared(type))).toBe(value > 0)
    expect(evaluateSafeJavaCondition('value == 1', { value }, declared(type))).toBe(value === 1)
  })

  it('retains declared Double equality and mixed integral comparisons', () => {
    expect(evaluateSafeJavaCondition('value == 0.1', { value: 0.1 }, declared('Double'))).toBe(true)
    expect(
      evaluateSafeJavaCondition('left < right', { left: 16777216, right: 16777217 }, [
        { name: 'left', type: 'int' },
        { name: 'right', type: 'long' },
      ])
    ).toBe(true)
  })

  it.each(['value != null && value > 0', 'true || value == 1', 'false && value >= 1'])(
    'retains nullable Integer short-circuiting: %s',
    (expression) => {
      expect(evaluateSafeJavaCondition(expression, { value: null }, declared('Integer'))).toBe(
        expression.startsWith('true')
      )
    }
  )

  it.each(['Float', 'Object', ''])(
    'rejects skipped numeric comparisons without supported evidence: %s',
    (type) => {
      expect(() =>
        evaluateSafeJavaCondition('true || value > 0', { value: null }, declared(type))
      ).toThrow(SafeExpressionError)
      expect(() =>
        evaluateSafeJavaCondition('false && value == 1', { value: null }, declared(type))
      ).toThrow(SafeExpressionError)
    }
  )

  it('retains null checks without making any numeric precision claim', () => {
    expect(evaluateSafeJavaCondition('value == null', { value: null }, declared('Float'))).toBe(
      true
    )
    expect(evaluateSafeJavaCondition('value != null', { value: 0.1 }, declared('Float'))).toBe(true)
  })

  it.each(['2147483648 > 0', '2147483649 == 2147483649', '-2147483649 < 0'])(
    'rejects an unsupported Java integer literal: %s',
    (expression) => {
      expect(() => evaluateSafeJavaCondition(expression)).toThrow(SafeExpressionError)
    }
  )

  it.each(['2147483647 > 0', '-2147483648 < 0', '-0 == 0', '0.1 == 0.1', '"value".length() == 5'])(
    'retains proven primitive expressions: %s',
    (expression) => {
      expect(evaluateSafeJavaCondition(expression)).toBe(true)
    }
  )

  it.each(['value == 0.1', 'value > 0.1'])(
    'stops at a parsed Float gateway with a clear unsupported error: %s',
    async (expression) => {
      const parsed = parseTbbpmXml(`<bpm code="float.preview">
        <var name="value" dataType="float" inOutType="param"/>
        <start id="start"><transition to="choice"/></start>
        <exclusive id="choice">
          <transition to="equal" condition='${expression}'/>
          <transition to="different"/>
        </exclusive>
        <autoTask id="equal"><transition to="end"/></autoTask>
        <autoTask id="different"><transition to="end"/></autoTask>
        <end id="end"/>
      </bpm>`)
      expect(parsed.success, parsed.error?.message).toBe(true)
      const result = await createSimulationEngine(parsed.data!).start({ value: 0.1 })
      expect(result.state).toBe(ExecutionState.ERROR)
      expect(result.error).toMatch(/^SIM_ERROR_EXPRESSION_EVALUATION_FAILED:/)
      expect(result.context.path).toEqual(['start', 'choice'])
    }
  )
})
