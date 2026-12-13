import { describe, expect, test } from 'vitest'

import { validateWaitDeadline } from '../../types/waitDeadline'
import { generateBpmnXml, parseBpmnXml } from '../bpmnXmlCodec'
import { generateTbbpmXml, parseTbbpmXml } from '../tbbpmXmlCodec'

function tbbpm(attrs: string): string {
  return `<bpm code="absolute.wait"><start id="start"><transition to="approval"/></start>
    <waitTask id="approval" event="approved" ${attrs}><transition to="end"/></waitTask><end id="end"/></bpm>`
}
function bpmn(attrs: string): string {
  return `<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:cf="http://www.compileflow.org" targetNamespace="urn:test">
    <message id="message" name="approved"/><process id="absolute.wait" isExecutable="true">
    <startEvent id="start"/><receiveTask id="approval" messageRef="message" ${attrs}/><endEvent id="end"/>
    <sequenceFlow id="s1" sourceRef="start" targetRef="approval"/><sequenceFlow id="s2" sourceRef="approval" targetRef="end"/>
    </process></definitions>`
}

describe('absolute Wait authoring contract', () => {
  test.each([
    ['', undefined, undefined],
    ['timeout="PT0S"', 'timeout', 'PT0S'],
    ['timeoutExpression="waitDuration"', 'timeoutExpression', 'waitDuration'],
    ['deadlineAt="2026-10-18T00:00:00.123Z"', 'deadlineAt', '2026-10-18T00:00:00.123Z'],
    [
      'deadlineAt="2024-02-29T23:59:59.123000000+14:00"',
      'deadlineAt',
      '2024-02-29T23:59:59.123000000+14:00',
    ],
    ['deadlineAt="2000-02-29T00:00:00.1-14:00"', 'deadlineAt', '2000-02-29T00:00:00.1-14:00'],
    ['deadlineAt="-0004-02-29T00:00:00Z"', 'deadlineAt', '-0004-02-29T00:00:00Z'],
    ['deadlineAt="2026-10-18T00:00:00.120+05:45"', 'deadlineAt', '2026-10-18T00:00:00.120+05:45'],
    ['deadlineAt="2026-01-31T24:00:00.000Z"', 'deadlineAt', '2026-01-31T24:00:00.000Z'],
    ['deadlineAt="-0001-01-01T00:00:00Z"', 'deadlineAt', '-0001-01-01T00:00:00Z'],
    ['deadlineAt="-0400-02-29T24:00:00Z"', 'deadlineAt', '-0400-02-29T24:00:00Z'],
    [
      'deadlineAt="-0004-02-29T23:59:59.123000000+14:00"',
      'deadlineAt',
      '-0004-02-29T23:59:59.123000000+14:00',
    ],
    ['deadlineAt="-10000-01-01T00:00:00Z"', 'deadlineAt', '-10000-01-01T00:00:00Z'],
    ['deadlineAt="-999999999-01-01T00:00:00Z"', 'deadlineAt', '-999999999-01-01T00:00:00Z'],
    ['deadlineAt="-1000000000-01-01T00:00:00Z"', 'deadlineAt', '-1000000000-01-01T00:00:00Z'],
    [
      'deadlineAt="-1000000000-01-01T00:00:00-01:00"',
      'deadlineAt',
      '-1000000000-01-01T00:00:00-01:00',
    ],
    ['deadlineAt="-1000000001-12-31T24:00:00Z"', 'deadlineAt', '-1000000001-12-31T24:00:00Z'],
    [
      'deadlineAt="-1000000001-12-31T23:59:59-01:00"',
      'deadlineAt',
      '-1000000001-12-31T23:59:59-01:00',
    ],
    [
      'deadlineAt="-1000000000-01-01T14:00:00+14:00"',
      'deadlineAt',
      '-1000000000-01-01T14:00:00+14:00',
    ],
    ['deadlineAt="-0001-12-31T24:00:00Z"', 'deadlineAt', '-0001-12-31T24:00:00Z'],
    ['deadlineAtExpression="dueAt"', 'deadlineAtExpression', 'dueAt'],
  ])('both XML formats preserve %s', (attrs, key, value) => {
    const first = parseTbbpmXml(tbbpm(attrs!))
    expect(first.success, first.error?.message).toBe(true)
    const second = parseTbbpmXml(generateTbbpmXml(first.data!))
    expect(second.success, second.error?.message).toBe(true)
    const qualified = attrs!.replace(
      /(timeoutExpression|timeout|deadlineAtExpression|deadlineAt)=/g,
      'cf:$1='
    )
    const third = parseBpmnXml(bpmn(qualified))
    expect(third.success, third.error?.message).toBe(true)
    const fourth = parseBpmnXml(generateBpmnXml(third.data!))
    expect(fourth.success, fourth.error?.message).toBe(true)
    if (key) {
      expect(second.data!.nodes.find((node) => node.id === 'approval')!.properties).toHaveProperty(
        key,
        value
      )
      expect(fourth.data!.nodes.find((node) => node.id === 'approval')!.properties).toHaveProperty(
        key,
        value
      )
    }
  })

  test.each([
    'timeout="PT1S" deadlineAtExpression="dueAt"',
    'timeoutExpression="waitDuration" timeout="PT1S"',
    'timeoutExpression=" "',
    'deadlineAt="2026-10-18T00:00:00.000001Z"',
    'deadlineAt="2026-02-30T12:00:00Z"',
    'deadlineAt="2026-02-29T00:00:00+01:00"',
    'deadlineAt="1900-02-29T00:00:00Z"',
    'deadlineAt="2026-04-31T00:00:00Z"',
    'deadlineAt="2026-10-18T00:00:00+18:01"',
    'deadlineAt="2026-10-18T00:00:00-18:01"',
    'deadlineAt="2026-10-18T00:00:00+19:00"',
    'deadlineAt="2026-10-18T00:00:00-19:00"',
    'deadlineAt="2026-10-18T00:00:00.123000001+05:45"',
    'deadlineAt="0000-02-29T00:00:00Z"',
    'deadlineAt="-0000-01-01T00:00:00Z"',
    'deadlineAt="-00001-01-01T00:00:00Z"',
    'deadlineAt="-1000000001-01-01T00:00:00Z"',
    'deadlineAt="-1000000000-01-01T00:00:00+01:00"',
    'deadlineAt="-0001-02-29T00:00:00Z"',
    'deadlineAt="-0100-02-29T00:00:00Z"',
    'deadlineAt="-0001-04-31T00:00:00Z"',
    'deadlineAt="-0001-01-01T24:00:00.001Z"',
    'deadlineAt="-0001-01-01T23:60:00Z"',
    'deadlineAt="-0001-01-01T23:59:60Z"',
    'deadlineAt="-0001-01-01T00:00:00.000001Z"',
    'deadlineAt="-0001-01-01T00:00:00+14:01"',
    'deadlineAt="-0001-01-01t00:00:00z"',
    'deadlineAt="+10000-01-01T00:00:00Z"',
    'deadlineAt="2026-10-18T00:00:00+14:01"',
    'deadlineAt="2026-10-18T00:00:00-14:01"',
    'deadlineAt="2026-10-18T00:00:00+18:00"',
    'deadlineAt="-1000000001-12-31T00:00:00-01:00"',
    'deadlineAt="-1000000002-12-31T24:00:00Z"',
    'deadlineAtExpression=" "',
    'timeout=""',
    'deadlineAt="not-an-instant"',
  ])('retains invalid %s in drafts and reports its execution error', (attrs) => {
    const expected = Object.fromEntries(
      Array.from(
        new DOMParser().parseFromString(`<wait ${attrs}/>`, 'text/xml').documentElement.attributes
      ).map((attribute) => [attribute.name, attribute.value])
    )
    const first = parseTbbpmXml(tbbpm(attrs))
    expect(first.success, first.error?.message).toBe(true)
    const second = parseTbbpmXml(generateTbbpmXml(first.data!))
    expect(second.success, second.error?.message).toBe(true)
    const third = parseBpmnXml(
      bpmn(attrs.replace(/(timeoutExpression|timeout|deadlineAtExpression|deadlineAt)=/g, 'cf:$1='))
    )
    expect(third.success, third.error?.message).toBe(true)
    const fourth = parseBpmnXml(generateBpmnXml(third.data!))
    expect(fourth.success, fourth.error?.message).toBe(true)
    for (const definition of [second.data!, fourth.data!]) {
      const properties = definition.nodes.find((node) => node.id === 'approval')!.properties
      expect(properties).toMatchObject(expected)
      expect(() => validateWaitDeadline(properties)).toThrow()
    }
  })

  test('retains conflicting deadline edits until the author resolves validation', () => {
    const first = parseTbbpmXml(tbbpm('deadlineAtExpression="dueAt"')).data!
    first.nodes.find((node) => node.id === 'approval')!.properties.timeout = 'PT1S'
    const restoredTbbpm = parseTbbpmXml(generateTbbpmXml(first))
    expect(restoredTbbpm.success, restoredTbbpm.error?.message).toBe(true)
    const second = parseBpmnXml(bpmn('cf:deadlineAtExpression="dueAt"')).data!
    second.nodes.find((node) => node.id === 'approval')!.properties.timeout = 'PT1S'
    const restoredBpmn = parseBpmnXml(generateBpmnXml(second))
    expect(restoredBpmn.success, restoredBpmn.error?.message).toBe(true)
    for (const definition of [restoredTbbpm.data!, restoredBpmn.data!]) {
      const properties = definition.nodes.find((node) => node.id === 'approval')!.properties
      expect(properties).toMatchObject({ timeout: 'PT1S', deadlineAtExpression: 'dueAt' })
      expect(() => validateWaitDeadline(properties)).toThrow('at most one')
    }
    expect(() =>
      validateWaitDeadline({ deadlineAt: '2026-10-18T00:00:00.123000000Z' })
    ).not.toThrow()
  })
})
