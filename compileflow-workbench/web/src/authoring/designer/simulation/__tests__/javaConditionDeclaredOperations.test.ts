import { describe, expect, it } from 'vitest'

import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'

import { createSimulationEngine, ExecutionState } from '../ProcessSimulationEngine'
import { evaluateSafeJavaCondition, SafeExpressionError } from '../safeExpressionEvaluator'

const declared = (type: string) => [{ name: 'value', type }]

describe('Declared Java operations in browser conditions', () => {
  it.each([
    'value',
    '!value',
    'value && true',
    'false || value',
    'value == true',
    'true || value',
    'false && value',
    'true || value == true',
  ])('requires Boolean evidence even when JSON contains a boolean: %s', (expression) => {
    for (const type of ['Object', 'int', 'com.example.Flag', '']) {
      expect(() => evaluateSafeJavaCondition(expression, { value: true }, declared(type))).toThrow(
        SafeExpressionError
      )
    }
  })

  it.each(['boolean', 'Boolean', 'java.lang.Boolean'])('retains declared %s conditions', (type) => {
    expect(evaluateSafeJavaCondition('value', { value: true }, declared(type))).toBe(true)
    expect(evaluateSafeJavaCondition('!value', { value: false }, declared(type))).toBe(true)
    expect(evaluateSafeJavaCondition('value == true', { value: true }, declared(type))).toBe(true)
    expect(evaluateSafeJavaCondition('value && true', { value: true }, declared(type))).toBe(true)
  })

  it.each(['true || value', 'false && value', 'true || value == true'])(
    'retains nullable Boolean short-circuiting: %s',
    (expression) => {
      expect(evaluateSafeJavaCondition(expression, { value: null }, declared('Boolean'))).toBe(
        expression.startsWith('true')
      )
      expect(() => evaluateSafeJavaCondition(expression, { value: null })).toThrow(
        SafeExpressionError
      )
    }
  )

  it.each([
    ['java.util.BitSet', { empty: false }, 'value.size() == 64'],
    ['java.util.BitSet', { empty: true }, 'value.isEmpty()'],
    ['java.util.Set<String>', ['same', 'same'], 'value.size() == 2'],
    ['java.util.SortedSet<String>', [], 'value.isEmpty()'],
    ['com.example.Values', [], 'value.size() == 0'],
    ['com.example.Values', {}, 'value.isEmpty()'],
    ['Object', [], 'value.length == 0'],
    ['java.util.List<String>', [], 'value.length == 0'],
    ['String[]', [], 'value.size() == 0'],
    ['Object', 'text', 'value.isEmpty()'],
  ] as const)('rejects unsupported receiver %s', (type, value, expression) => {
    expect(() => evaluateSafeJavaCondition(expression, { value }, declared(type))).toThrow(
      SafeExpressionError
    )
  })

  it.each(['value.get("1") == null', 'true || value.get("1") == null', 'value.size() == 1'])(
    'rejects Map operations that need key identity: %s',
    (expression) => {
      expect(() =>
        evaluateSafeJavaCondition(
          expression,
          { value: { '1': 'string' } },
          declared('java.util.Map<Object,String>')
        )
      ).toThrow(SafeExpressionError)
    }
  )

  it.each([
    'java.util.List',
    'java.util.List<String>',
    'java.util.ArrayList<String>',
    'java.util.LinkedList<String>',
  ])('retains list operations for %s', (type) => {
    expect(
      evaluateSafeJavaCondition('value.size() == 2', { value: ['a', 'b'] }, declared(type))
    ).toBe(true)
    expect(evaluateSafeJavaCondition('value.isEmpty()', { value: [] }, declared(type))).toBe(true)
    expect(
      evaluateSafeJavaCondition(
        'value != null && value.size() > 0',
        { value: null },
        declared(type)
      )
    ).toBe(false)
  })

  it.each([
    'java.util.Map<Object,String>',
    'java.util.Map<Integer,String>',
    'java.util.HashMap<String,String>',
  ])('retains Map emptiness without counting or comparing keys for %s', (type) => {
    expect(evaluateSafeJavaCondition('value.isEmpty()', { value: {} }, declared(type))).toBe(true)
    expect(
      evaluateSafeJavaCondition('!value.isEmpty()', { value: { '1': 'value' } }, declared(type))
    ).toBe(true)
    expect(
      evaluateSafeJavaCondition('value != null && value.isEmpty()', { value: null }, declared(type))
    ).toBe(false)
  })

  it.each([
    ['String[]', ['a', 'b']],
    ['int[]', [1, 2]],
    ['java.lang.Integer[][]', [[1], [2]]],
  ] as const)('retains array length for %s', (type, value) => {
    expect(evaluateSafeJavaCondition('value.length == 2', { value }, declared(type))).toBe(true)
    expect(
      evaluateSafeJavaCondition('true || value.length > 0', { value: null }, declared(type))
    ).toBe(true)
  })

  it.each([
    ['java.util.List<String>', {}, 'value.size() == 0'],
    ['java.util.Map<String,String>', [], 'value.isEmpty()'],
    ['String[]', {}, 'value.length == 0'],
  ] as const)('rejects JSON shape inconsistent with %s', (type, value, expression) => {
    expect(() => evaluateSafeJavaCondition(expression, { value }, declared(type))).toThrow(
      SafeExpressionError
    )
  })

  it.each(['true || value.size() > 0', 'true || value.isEmpty()', 'true || value.length > 0'])(
    'rejects skipped operations without receiver evidence: %s',
    (expression) => {
      expect(() => evaluateSafeJavaCondition(expression, { value: null })).toThrow(
        SafeExpressionError
      )
    }
  )

  it('keeps Java String operations', () => {
    expect(evaluateSafeJavaCondition('value.isEmpty()', { value: '' }, declared('String'))).toBe(
      true
    )
    expect(
      evaluateSafeJavaCondition('value.length() == 4', { value: 'text' }, declared('String'))
    ).toBe(true)
  })

  it.each([
    ['java.util.BitSet', 'value.size() == 64', { empty: false }],
    ['java.util.Map&lt;Object,String&gt;', 'value.get("1") == null', { '1': 'string' }],
    ['Object', 'value', true],
  ])('stops the parsed %s gateway before selecting an edge', async (type, expression, value) => {
    const parsed = parseTbbpmXml(`<bpm code="types.preview">
      <var name="value" dataType="${type}" inOutType="param"/>
      <start id="start"><transition to="choice"/></start>
      <exclusive id="choice">
        <transition to="selected" condition='${expression}'/>
        <transition to="fallback"/>
      </exclusive>
      <autoTask id="selected"><transition to="end"/></autoTask>
      <autoTask id="fallback"><transition to="end"/></autoTask>
      <end id="end"/>
    </bpm>`)
    expect(parsed.success, parsed.error?.message).toBe(true)
    const result = await createSimulationEngine(parsed.data!).start({ value })
    expect(result.state).toBe(ExecutionState.ERROR)
    if (type === 'java.util.BitSet') {
      expect(result.error).toBe('SIM_ERROR_VARIABLE_TYPE:value')
      expect(result.context.path).toEqual([])
    } else {
      expect(result.error).toMatch(/^SIM_ERROR_EXPRESSION_EVALUATION_FAILED:/)
      expect(result.context.path).toEqual(['start', 'choice'])
    }
  })
})
