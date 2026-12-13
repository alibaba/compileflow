import { describe, expect, test } from 'vitest'

import { validateDesignerProcess } from '@/authoring/designer/validation/designerProcessValidation'

import type { UnifiedProcessDefinition } from '../../types/flowDefinition'
import { WAIT_OUTCOME_TYPE } from '../../types/waitTargets'
import { generateBpmnXml, parseBpmnXml } from '../bpmnXmlCodec'
import { generateTbbpmXml, parseTbbpmXml } from '../tbbpmXmlCodec'

const variable = `name="waitOutcome" dataType="${WAIT_OUTCOME_TYPE}" inOutType="inner"`

function tbbpm(target: string, declaration: string = variable, deadline: string = ''): string {
  return `<bpm code="wait.outcome">${declaration ? `<var ${declaration}/>` : ''}
    <start id="start"><transition to="approval"/></start>
    <waitTask id="approval" event="decided" outcomeVariable="${target}" ${deadline}>
    <transition to="end"/></waitTask><end id="end"/></bpm>`
}

function tbbpmWaitTask(
  target: string,
  declaration: string = variable,
  deadline: string = ''
): string {
  return tbbpm(target, declaration, deadline).replace(' event="decided"', '')
}

function bpmn(target: string, declaration: string = variable, deadline: string = ''): string {
  return `<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
    xmlns:cf="http://www.compileflow.org" targetNamespace="urn:test">
    <message id="decision" name="decided"/><process id="wait.outcome" isExecutable="true">
    ${declaration ? `<extensionElements><cf:var ${declaration}/></extensionElements>` : ''}
    <startEvent id="start"/><receiveTask id="approval" messageRef="decision"
      cf:outcomeVariable="${target}" ${deadline}/><endEvent id="end"/>
    <sequenceFlow id="a" sourceRef="start" targetRef="approval"/>
    <sequenceFlow id="b" sourceRef="approval" targetRef="end"/></process></definitions>`
}

function write(definition: UnifiedProcessDefinition): string {
  return definition.type === 'TBBPM' ? generateTbbpmXml(definition) : generateBpmnXml(definition)
}

describe.each([
  { name: 'TBBPM waitTask', xml: tbbpmWaitTask, parse: parseTbbpmXml, prefix: '' },
  { name: 'TBBPM named Wait', xml: tbbpm, parse: parseTbbpmXml, prefix: '' },
  { name: 'BPMN receiveTask', xml: bpmn, parse: parseBpmnXml, prefix: 'cf:' },
])('$name Wait outcome authoring', ({ xml, parse, prefix }) => {
  test.each(['', 'deadlineAt="2026-10-18T00:00:00.123Z"'])('round trips with %s', (deadline) => {
    const parsed = parse(xml('waitOutcome', variable, deadline && prefix + deadline))
    expect(parsed.success, parsed.error?.message).toBe(true)
    const generated = write(parsed.data!)
    expect(generated).toContain(`${prefix}outcomeVariable="waitOutcome"`)
    const restored = parse(generated)
    expect(restored.success, restored.error?.message).toBe(true)
    expect(
      restored.data!.nodes.find((node) => node.id === 'approval')!.properties.outcomeVariable
    ).toBe('waitOutcome')
    expect(restored.data!.variables).toEqual(parsed.data!.variables)
  })

  test.each(['inner', 'param', 'return'])(
    'allows an ordinary %s variable as the outcome target',
    (inOutType) => {
      const parsed = parse(xml('waitOutcome', variable.replace('inner', inOutType)))
      expect(parsed.success, parsed.error?.message).toBe(true)
      const restored = parse(write(parsed.data!))
      expect(restored.success, restored.error?.message).toBe(true)
      expect(
        restored.data!.nodes.find((node) => node.id === 'approval')!.properties.outcomeVariable
      ).toBe('waitOutcome')
      expect(restored.data!.variables![0]!.inOutType).toBe(inOutType)
      expect(
        validateDesignerProcess(restored.data!).issues.map((issue) => issue.code)
      ).not.toContain('wait.outcome.invalid')
    }
  )

  test.each(['', 'null', `${WAIT_OUTCOME_TYPE}.COMPLETED`, `${WAIT_OUTCOME_TYPE}.TIMED_OUT`])(
    'preserves the draft default %s without a Wait-specific restriction',
    (defaultValue) => {
      const parsed = parse(xml('waitOutcome', variable + ` defaultValue="${defaultValue}"`))
      expect(parsed.success, parsed.error?.message).toBe(true)
      const restored = parse(write(parsed.data!))
      expect(restored.success, restored.error?.message).toBe(true)
      expect(restored.data!.variables![0]!.defaultValue).toBe(defaultValue)
      expect(
        validateDesignerProcess(restored.data!).issues.map((issue) => issue.code)
      ).not.toContain('wait.outcome.invalid')
    }
  )

  test('keeps an omitted outcomeVariable optional without selecting a variable', () => {
    const source = xml('waitOutcome').replace(`${prefix}outcomeVariable="waitOutcome"`, '')
    const parsed = parse(source)
    expect(parsed.success, parsed.error?.message).toBe(true)
    const generated = write(parsed.data!)
    expect(generated).not.toContain('outcomeVariable=')
    const restored = parse(generated)
    expect(restored.success, restored.error?.message).toBe(true)
    expect(
      restored.data!.nodes.find((node) => node.id === 'approval')!.properties.outcomeVariable
    ).toBeUndefined()
    expect(validateDesignerProcess(restored.data!).issues.map((issue) => issue.code)).not.toContain(
      'wait.outcome.invalid'
    )
  })

  test('clears the target through a save and reopen', () => {
    const parsed = parse(xml('waitOutcome'))
    expect(parsed.success, parsed.error?.message).toBe(true)
    parsed.data!.nodes.find((node) => node.id === 'approval')!.properties.outcomeVariable =
      undefined
    const generated = write(parsed.data!)
    expect(generated).not.toContain('outcomeVariable=')
    const restored = parse(generated)
    expect(restored.success, restored.error?.message).toBe(true)
    expect(
      restored.data!.nodes.find((node) => node.id === 'approval')!.properties.outcomeVariable
    ).toBeUndefined()
    expect(restored.data!.variables).toEqual(parsed.data!.variables)
  })

  test('reports the name of an unsupported Wait attribute', () => {
    const attribute = 'unknownWaitAttribute'
    const parsed = parse(xml('waitOutcome', variable, `${prefix}${attribute}="unexpected"`))
    expect(parsed.success).toBe(false)
    expect(parsed.error?.message).toContain(attribute)
  })

  test.each([
    ['missing variable', 'waitOutcome', ''],
    ['wrong type', 'waitOutcome', variable.replace(WAIT_OUTCOME_TYPE, 'java.lang.String')],
    ['short type name', 'waitOutcome', variable.replace(WAIT_OUTCOME_TYPE, 'WaitOutcome')],
    [
      'unrelated enum type',
      'waitOutcome',
      variable.replace(WAIT_OUTCOME_TYPE, 'java.time.DayOfWeek'),
    ],
    ['blank target', '', variable],
    ['expression target', 'waitOutcome.value', variable],
  ])(
    'retains %s as a draft and reports the invalid outcome mapping',
    (_label, target, declaration) => {
      const parsed = parse(xml(target!, declaration))
      expect(parsed.success, parsed.error?.message).toBe(true)
      const restored = parse(write(parsed.data!))
      expect(restored.success, restored.error?.message).toBe(true)
      expect(
        restored.data!.nodes.find((node) => node.id === 'approval')!.properties.outcomeVariable
      ).toBe(target)
      expect(restored.data!.variables).toEqual(parsed.data!.variables)
      expect(validateDesignerProcess(restored.data!).issues.map((issue) => issue.code)).toContain(
        'wait.outcome.invalid'
      )
    }
  )

  test('exports invalid edits without erasing their outcome and keeps validation strict', () => {
    const parsed = parse(xml('waitOutcome'))
    expect(parsed.success, parsed.error?.message).toBe(true)
    const definition = parsed.data!
    definition.variables![0]!.type = 'java.lang.String'
    const restored = parse(write(definition))
    expect(restored.success, restored.error?.message).toBe(true)
    expect(restored.data!.variables![0]!.type).toBe('java.lang.String')
    expect(validateDesignerProcess(restored.data!).issues.map((issue) => issue.code)).toContain(
      'wait.outcome.invalid'
    )
  })
})
