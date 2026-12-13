import { describe, expect, it } from 'vitest'

import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'
import type { ProcessVariable } from '@/shared/processes/types/flowDefinition'

import { createSimulationEngine, ExecutionState } from '../ProcessSimulationEngine'
import { evaluateSafeJavaCondition, SafeExpressionError } from '../safeExpressionEvaluator'

const declarations = (type: string): ProcessVariable[] => [
  { name: 'value', type, inOutType: 'param' },
  { name: 'other', type, inOutType: 'param' },
]

describe('Java reference type evidence in browser conditions', () => {
  it.each(['char', 'Character', 'java.lang.Character'])(
    'distinguishes %s from String in either equals direction',
    (type) => {
      for (const expression of ['value.equals("a")', '"a".equals(value)']) {
        expect(evaluateSafeJavaCondition(expression, { value: 'a' }, declarations(type))).toBe(
          false
        )
      }
      expect(
        evaluateSafeJavaCondition(
          'value.equals(other)',
          { value: 'a', other: 'a' },
          declarations(type)
        )
      ).toBe(true)
      expect(
        evaluateSafeJavaCondition(
          'value.equals(other)',
          { value: 'a', other: 'b' },
          declarations(type)
        )
      ).toBe(false)
    }
  )

  it.each(['String', 'java.lang.String'])(
    'retains declared %s and string literal values',
    (type) => {
      const variables = { value: 'alpha', other: 'alpha' }
      for (const expression of [
        'value.equals(other)',
        '"alpha".equals(value)',
        'value.equals("alpha")',
        'value.startsWith("al") && value.endsWith("ha") && value.contains("ph")',
        'value.length() == 5',
      ]) {
        expect(evaluateSafeJavaCondition(expression, variables, declarations(type))).toBe(true)
      }
      expect(evaluateSafeJavaCondition('"alpha".equals("alpha")')).toBe(true)
    }
  )

  it.each([
    'value.equals("a")',
    '"a".equals(value)',
    'true || value.equals("a")',
    'false && "a".equals(value)',
    'map.get("value").equals("a")',
    '"a".equals(map.get("value"))',
    'true || map.get("value").equals("a")',
    'false && "a".equals(map.get("value"))',
  ])('rejects a reference whose Java type cannot be established: %s', (expression) => {
    expect(() =>
      evaluateSafeJavaCondition(expression, { value: 'a', map: { value: 'a' } })
    ).toThrow(SafeExpressionError)
  })

  it('does not infer a reference type from a method result', () => {
    expect(() => evaluateSafeJavaCondition('"alpha".toUpperCase().equals("ALPHA")')).toThrow(
      SafeExpressionError
    )
  })

  it('does not treat a custom type serialized as JSON text as String', () => {
    expect(() =>
      evaluateSafeJavaCondition('value.equals("a")', { value: 'a' }, declarations('example.Token'))
    ).toThrow(SafeExpressionError)
  })

  it.each(['contains', 'containsValue', 'containsKey'])(
    'rejects collection %s without authoritative element or key types',
    (method) => {
      const value = method === 'contains' ? ['a'] : { a: 'a' }
      const type = method === 'contains' ? 'java.util.List<String>' : 'java.util.Map<String,String>'
      expect(() =>
        evaluateSafeJavaCondition(`value.${method}("a")`, { value }, declarations(type))
      ).toThrow(SafeExpressionError)
    }
  )

  it.each([
    'value.length() == 1',
    'value.startsWith("a")',
    '"a".contains(value)',
    'true || "a".startsWith(value)',
  ])('does not apply String operations to Character: %s', (expression) => {
    expect(() =>
      evaluateSafeJavaCondition(expression, { value: 'a' }, declarations('char'))
    ).toThrow(SafeExpressionError)
  })

  it.each([
    ['value != null && value.startsWith("a")', false],
    ['true || value.equals("a")', true],
    ['false && "a".equals(value)', false],
  ] as const)('preserves declared String null short-circuiting: %s', (expression, expected) => {
    expect(
      evaluateSafeJavaCondition(expression, { value: null }, declarations('java.lang.String'))
    ).toBe(expected)
  })

  it.each(['char', 'java.lang.String'])(
    'uses the canonical parsed %s declaration when selecting a gateway branch',
    async (type) => {
      for (const expression of ['value.equals("a")', '"a".equals(value)']) {
        const parsed = parseTbbpmXml(`<bpm code="reference.preview">
          <var name="value" dataType="${type}" inOutType="param"/>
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
        const result = await createSimulationEngine(parsed.data!).start({ value: 'a' })
        expect(result.state).toBe(ExecutionState.COMPLETED)
        expect(result.context.path).toEqual([
          'start',
          'choice',
          type === 'char' ? 'different' : 'equal',
          'end',
        ])
      }
    }
  )
})
