import { describe, expect, test } from 'vitest'

import { validateDesignerProcess } from '@/authoring/designer/validation/designerProcessValidation'

import type { UnifiedProcessDefinition } from '../../types/flowDefinition'
import { WAIT_OUTCOME_TYPE, WAIT_RESOLVED_AT_TYPE } from '../../types/waitTargets'
import { generateBpmnXml, parseBpmnXml } from '../bpmnXmlCodec'
import { generateTbbpmXml, parseTbbpmXml } from '../tbbpmXmlCodec'

const variables = [
  ['reply', 'java.lang.String'],
  ['otherReply', 'java.lang.String'],
  ['resolvedAt', WAIT_RESOLVED_AT_TYPE],
  ['outcome', WAIT_OUTCOME_TYPE],
]

function tbbpm(outputs: string, attributes = '', named = false): string {
  return `<bpm code="wait.bindings">
    ${variables.map(([name, dataType]) => `<var name="${name}" dataType="${dataType}" inOutType="inner"/>`).join('')}
    <start id="start"><transition to="wait"/></start>
    <waitTask id="wait" ${named ? 'event="reply.received"' : ''} ${attributes}>
      ${outputs}<transition to="end"/>
    </waitTask><end id="end"/>
  </bpm>`
}

function bpmn(outputs: string, attributes = ''): string {
  return `<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
    xmlns:cf="http://www.compileflow.org" targetNamespace="urn:test">
    <message id="replyMessage" name="reply.received"/>
    <process id="wait.bindings" isExecutable="true"><extensionElements>
      ${variables.map(([name, dataType]) => `<cf:var name="${name}" dataType="${dataType}" inOutType="inner"/>`).join('')}
    </extensionElements><startEvent id="start"/>
    <receiveTask id="wait" messageRef="replyMessage" ${attributes.replace(/(outcomeVariable|resolvedAtVariable)=/g, 'cf:$1=')}>
      <extensionElements>${outputs.replace(/<(\/?)(output|input)\b/g, '<$1cf:$2')}</extensionElements>
    </receiveTask><endEvent id="end"/>
    <sequenceFlow id="a" sourceRef="start" targetRef="wait"/>
    <sequenceFlow id="b" sourceRef="wait" targetRef="end"/>
    </process></definitions>`
}

function write(definition: UnifiedProcessDefinition): string {
  return definition.type === 'TBBPM' ? generateTbbpmXml(definition) : generateBpmnXml(definition)
}

function wait(definition: UnifiedProcessDefinition) {
  return definition.nodes.find((node) => node.id === 'wait')!
}

describe.each([
  { name: 'TBBPM waitTask', xml: tbbpm, parse: parseTbbpmXml },
  {
    name: 'TBBPM named Wait',
    xml: (outputs: string, attributes?: string) => tbbpm(outputs, attributes, true),
    parse: parseTbbpmXml,
  },
  { name: 'BPMN receiveTask', xml: bpmn, parse: parseBpmnXml },
])('$name business outputs and native projections', ({ xml, parse }) => {
  test('round trips output bindings and native projections without extra mapping properties', () => {
    const parsed = parse(
      xml(
        '<output source="receipt" target="reply"/>',
        'outcomeVariable="outcome" resolvedAtVariable="resolvedAt"'
      ),
      { schemaValidate: true }
    )
    expect(parsed.success, parsed.error?.message).toBe(true)
    expect(
      parsed.warnings?.filter((warning) => warning.code === 'SCHEMA_VALIDATION_WARNING') ?? []
    ).toEqual([])
    const outputs = [{ direction: 'output', source: 'receipt', target: 'reply' }]
    expect(wait(parsed.data!).properties.waitOutputs).toEqual(outputs)
    expect(wait(parsed.data!).properties.waitOutputs![0]).not.toHaveProperty('dataType')
    const generated = write(parsed.data!)
    expect(generated).toMatch(/<(?:cf:)?output source="receipt" target="reply"\s*\/>/)
    const restored = parse(generated, { schemaValidate: true })
    expect(restored.success, restored.error?.message).toBe(true)
    expect(wait(restored.data!).properties).toMatchObject({
      waitOutputs: outputs,
      outcomeVariable: 'outcome',
      resolvedAtVariable: 'resolvedAt',
    })
    expect(
      validateDesignerProcess(restored.data!).issues.filter((issue) =>
        issue.code?.startsWith('wait.')
      )
    ).toEqual([])
  })

  test('retains an ACK without outputs or native projections through save and reopen', () => {
    const parsed = parse(xml(''))
    expect(parsed.success, parsed.error?.message).toBe(true)
    const restored = parse(write(parsed.data!))
    expect(restored.success, restored.error?.message).toBe(true)
    expect(wait(restored.data!).properties.waitOutputs ?? []).toEqual([])
    expect(wait(restored.data!).properties.resolvedAtVariable).toBeUndefined()
    expect(wait(restored.data!).properties.outcomeVariable).toBeUndefined()
  })

  test.each([
    ['undeclared target', '<output source="receipt" target="missing"/>'],
    ['non-identifier source', '<output source="receipt-id" target="reply"/>'],
    ['missing source', '<output target="reply"/>'],
    [
      'duplicate source',
      '<output source="receipt" target="reply"/><output source="receipt" target="otherReply"/>',
    ],
    [
      'duplicate target',
      '<output source="receipt" target="reply"/><output source="otherReceipt" target="reply"/>',
    ],
    ['native outcome target', '<output source="receipt" target="outcome"/>'],
    ['native time target', '<output source="receipt" target="resolvedAt"/>'],
  ])('preserves %s for draft correction and reports the invalid binding', (_label, outputs) => {
    const parsed = parse(xml(outputs, 'outcomeVariable="outcome" resolvedAtVariable="resolvedAt"'))
    expect(parsed.success, parsed.error?.message).toBe(true)
    const restored = parse(write(parsed.data!))
    expect(restored.success, restored.error?.message).toBe(true)
    expect(wait(restored.data!).properties.waitOutputs).toEqual(
      wait(parsed.data!).properties.waitOutputs
    )
    expect(validateDesignerProcess(restored.data!).issues.map((issue) => issue.code)).toContain(
      'wait.outputs.invalid'
    )
  })

  test.each([
    '<output source="receipt" target="reply" dataType="java.lang.String"/>',
    '<output source="receipt" target="reply" value="constant"/>',
    '<input source="receipt" target="reply"/>',
  ])('rejects unsupported Wait mapping syntax instead of silently losing it: %s', (output) => {
    const parsed = parse(xml(output))
    expect(parsed.success).toBe(false)
    expect(parsed.data).toBeUndefined()
  })

  test.each(['reply', 'missing', ''])(
    'preserves invalid native time target %s for correction',
    (target) => {
      const parsed = parse(xml('', `resolvedAtVariable="${target}"`))
      expect(parsed.success, parsed.error?.message).toBe(true)
      const restored = parse(write(parsed.data!))
      expect(restored.success, restored.error?.message).toBe(true)
      expect(wait(restored.data!).properties.resolvedAtVariable).toBe(target)
      expect(validateDesignerProcess(restored.data!).issues.map((issue) => issue.code)).toContain(
        'wait.resolvedAt.invalid'
      )
    }
  )
})

test.each([false, true])('rejects outputs after transitions (named=%s)', (named) => {
  const xml = tbbpm('<output source="receipt" target="reply"/>', '', named).replace(
    '<output source="receipt" target="reply"/><transition to="end"/>',
    '<transition to="end"/><output source="receipt" target="reply"/>'
  )
  const parsed = parseTbbpmXml(xml)
  expect(parsed.success).toBe(false)
  expect(parsed.error?.message).toContain('Wait output must precede transitions')
})
