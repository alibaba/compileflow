import { describe, expect, it } from 'vitest'

import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'

import { createSimulationEngine, ExecutionState } from '../ProcessSimulationEngine'
import {
  evaluateSafeExpression,
  evaluateSafeJavaCondition,
  SafeExpressionError,
} from '../safeExpressionEvaluator'

describe('Java condition lexical whitespace', () => {
  it.each([
    ['vertical tab', '\u000b'],
    ['nonbreaking space', '\u00a0'],
    ['ogham space mark', '\u1680'],
    ['em space', '\u2003'],
    ['line separator', '\u2028'],
    ['paragraph separator', '\u2029'],
    ['byte order mark', '\ufeff'],
  ])('rejects %s outside Java string literals', (_label, whitespace) => {
    for (const expression of [
      `${whitespace}true`,
      `true${whitespace}&& true`,
      `true${whitespace}`,
    ]) {
      expect(() => evaluateSafeJavaCondition(expression)).toThrow(SafeExpressionError)
    }
  })

  it.each([' ', '\t', '\f', '\r', '\n'])('retains Java lexical whitespace %j', (whitespace) => {
    expect(evaluateSafeJavaCondition(`${whitespace}true${whitespace}&& true${whitespace}`)).toBe(
      true
    )
  })

  it('retains Unicode whitespace as string content and in script preview', () => {
    expect(
      evaluateSafeJavaCondition('"\u00a0".equals(value)', { value: '\u00a0' }, [
        { name: 'value', type: 'String' },
      ])
    ).toBe(true)
    expect(evaluateSafeExpression('\u00a0true\u2028&& true\ufeff')).toBe(true)
  })

  it('stops a parsed gateway before selecting an edge with invalid Java whitespace', async () => {
    const parsed = parseTbbpmXml(`<bpm code="whitespace.preview">
      <start id="start"><transition to="choice"/></start>
      <exclusive id="choice">
        <transition to="selected" condition="true\u00a0&amp;&amp;true"/>
        <transition to="fallback"/>
      </exclusive>
      <autoTask id="selected"><transition to="end"/></autoTask>
      <autoTask id="fallback"><transition to="end"/></autoTask>
      <end id="end"/>
    </bpm>`)
    expect(parsed.success, parsed.error?.message).toBe(true)
    const result = await createSimulationEngine(parsed.data!).start()
    expect(result.state).toBe(ExecutionState.ERROR)
    expect(result.error).toMatch(/^SIM_ERROR_EXPRESSION_EVALUATION_FAILED:/)
    expect(result.context.path).toEqual(['start', 'choice'])
  })
})
