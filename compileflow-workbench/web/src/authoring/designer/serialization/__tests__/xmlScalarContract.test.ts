import { describe, expect, it } from 'vitest'

import { validateEffectPolicy } from '../../types/effectPolicy'
import { validateInvocationPolicy } from '../../types/invocationPolicy'
import {
  BPMN_ACTION_XML,
  parseActionElement,
  parseEffectPolicyElement,
  parseInvocationPolicyElement,
} from '../actionXml'
import { parseBpmnXml } from '../bpmnXmlCodec'
import { parseTbbpmXml } from '../tbbpmXmlCodec'

function element(source: string): Element {
  const document = new DOMParser().parseFromString(source, 'application/xml')
  expect(document.querySelector('parsererror')).toBeNull()
  return document.documentElement
}

function bpmn(content: string): string {
  return `<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
    targetNamespace="urn:compileflow:test">
    <bpmn:process id="flow" isExecutable="true">${content}</bpmn:process>
  </bpmn:definitions>`
}

describe('XML namespace and scalar contracts', () => {
  it('accepts CompileFlow namespace declarations on the elements that use them', () => {
    const action = `<cf:action xmlns:cf="http://www.compileflow.org" type="script" language="qlexpress">
      <cf:input xmlns:cf="http://www.compileflow.org" target="value" dataType="java.lang.String" value=""/>
      <cf:code xmlns:cf="http://www.compileflow.org"><![CDATA[value]]></cf:code>
    </cf:action>`
    expect(parseActionElement(element(action), BPMN_ACTION_XML)).toMatchObject({
      actionType: 'script',
      source: 'value',
      mappings: [{ target: 'value', value: '' }],
    })
    const parsed = parseBpmnXml(
      bpmn(`<bpmn:serviceTask id="task">
      <bpmn:extensionElements>${action}</bpmn:extensionElements>
    </bpmn:serviceTask>`)
    )
    expect(parsed.success, parsed.error?.message).toBe(true)
  })

  it('accepts namespace declarations that do not put TBBPM elements in a namespace', () => {
    const parsed = parseTbbpmXml(`<bpm xmlns:metadata="urn:metadata" code="flow">
      <start xmlns:unused="urn:unused" id="start"><transition to="end"/></start>
      <end id="end"/>
    </bpm>`)
    expect(parsed.success, parsed.error?.message).toBe(true)
  })

  it.each([
    '<foreign:var xmlns:foreign="urn:foreign" name="value" dataType="java.lang.String" inOutType="param"/>',
    '<start id="start"><foreign:transition xmlns:foreign="urn:foreign" to="end"/></start><end id="end"/>',
    '<start xmlns="urn:foreign" id="start"/>',
  ])('rejects a foreign TBBPM element instead of dropping it: %s', (content) => {
    const parsed = parseTbbpmXml(`<bpm code="flow">${content}</bpm>`)
    expect(parsed.success).toBe(false)
    expect(parsed.error?.message).toContain('namespace')
  })

  it.each([
    ['TBBPM', '<action type="script" language="qlexpress"><code><value>1</value></code></action>'],
    [
      'BPMN',
      '<cf:action xmlns:cf="http://www.compileflow.org" type="script" language="qlexpress"><cf:code><value>1</value></cf:code></cf:action>',
    ],
  ])('rejects nested markup in %s action source', (dialect, source) => {
    expect(() =>
      parseActionElement(element(source), dialect === 'BPMN' ? BPMN_ACTION_XML : undefined)
    ).toThrow(/must contain text only/)
  })

  it('rejects nested markup in native BPMN script source', () => {
    const parsed = parseBpmnXml(
      bpmn(`<bpmn:scriptTask id="task" scriptFormat="qlexpress">
      <bpmn:script><value>1</value></bpmn:script>
    </bpmn:scriptTask>`)
    )
    expect(parsed.success).toBe(false)
    expect(parsed.error?.message).toContain('must contain text only')
  })

  it('preserves markup characters that are text in CDATA or escaped source', () => {
    const source = '\n  "<value>1</value>"  \n'
    const action = parseActionElement(
      element(`<action type="script" language="qlexpress">
      <code><![CDATA[${source}]]></code>
    </action>`)
    )
    expect(action.source).toBe(source)
    const parsed = parseBpmnXml(
      bpmn(`<bpmn:scriptTask id="task" scriptFormat="qlexpress">
      <bpmn:script>\n  "&lt;value&gt;1&lt;/value&gt;"  \n</bpmn:script>
    </bpmn:scriptTask>`)
    )
    expect(parsed.success, parsed.error?.message).toBe(true)
    expect(parsed.data?.nodes[0].properties.script).toBe(source)
  })
})

describe('XML integer attributes', () => {
  const cases = [
    { tag: 'invocationPolicy', attribute: 'maxAttempts', parse: parseInvocationPolicyElement },
    { tag: 'effectPolicy', attribute: 'maxAttempts', parse: parseEffectPolicyElement },
    { tag: 'effectPolicy', attribute: 'maxReconcileAttempts', parse: parseEffectPolicyElement },
  ] as const

  for (const { tag, attribute, parse } of cases) {
    describe(`${tag} ${attribute}`, () => {
      it.each([
        '0x2',
        '2e0',
        '2.0',
        ' 2 ',
        '',
        '+',
        '9007199254740992',
        '-9007199254740992',
        '9007199254740993',
        '-9007199254740993',
      ])('rejects an unrepresentable integer source %j', (value) => {
        expect(() => parse(element(`<${tag} ${attribute}="${value}"/>`))).toThrow(
          new RegExp(attribute)
        )
      })

      it.each(['2', '+2', '002'])('accepts decimal integer spelling %s', (value) => {
        expect(parse(element(`<${tag} ${attribute}="${value}"/>`))).toMatchObject({
          [attribute]: 2,
        })
      })
    })
  }

  it.each([
    '0',
    '-1',
    '101',
    '2147483647',
    '-2147483648',
    '2147483648',
    '-2147483649',
    '9007199254740991',
    '-9007199254740991',
  ])('preserves an unfinished invocation attempt count for semantic validation: %s', (value) => {
    const policy = parseInvocationPolicyElement(
      element(`<invocationPolicy maxAttempts="${value}"/>`)
    )
    expect(policy.maxAttempts).toBe(Number(value))
    expect(() => validateInvocationPolicy(policy)).toThrow(/maxAttempts/)
  })

  it.each([
    ['retry', 'maxAttempts', '1'],
    ['retry', 'maxAttempts', '101'],
    ['retry', 'maxAttempts', '2147483648'],
    ['retry', 'maxAttempts', '-2147483649'],
    ['reconcile', 'maxReconcileAttempts', '0'],
    ['reconcile', 'maxReconcileAttempts', '1001'],
    ['reconcile', 'maxReconcileAttempts', '9007199254740991'],
    ['reconcile', 'maxReconcileAttempts', '-9007199254740991'],
  ])('preserves unfinished %s %s for semantic validation: %s', (recovery, attribute, value) => {
    const attributes =
      recovery === 'retry'
        ? `maxAttempts="${value}"`
        : `maxAttempts="1" maxReconcileAttempts="${value}"`
    const reconcile =
      recovery === 'reconcile'
        ? '<reconcileAction type="class" class="example.Query" method="execute"/>'
        : ''
    const action = parseActionElement(
      element(`<action type="class" class="example.Task"
      method="execute" execution="effect">
      <effectPolicy recovery="${recovery}" recoveryDelay="PT1S" ${attributes}>${reconcile}</effectPolicy>
    </action>`)
    )
    expect(action.effectPolicy).toMatchObject({ recovery, [attribute]: Number(value) })
    expect(() => validateEffectPolicy(action.effectPolicy!, action.execution)).toThrow(
      new RegExp(attribute)
    )
  })
})

describe('BPMN boolean attributes', () => {
  it.each([
    ['isInterrupting', '<bpmn:startEvent id="start" isInterrupting=""/>'],
    ['triggeredByEvent', '<bpmn:subProcess id="scope" triggeredByEvent=""/>'],
    [
      'isSequential',
      '<bpmn:serviceTask id="task"><bpmn:multiInstanceLoopCharacteristics isSequential=""/></bpmn:serviceTask>',
    ],
    [
      'testBefore',
      '<bpmn:serviceTask id="task"><bpmn:standardLoopCharacteristics testBefore=""/></bpmn:serviceTask>',
    ],
    [
      'isImmediate',
      '<bpmn:startEvent id="start"/><bpmn:endEvent id="end"/><bpmn:sequenceFlow id="edge" sourceRef="start" targetRef="end" isImmediate=""/>',
    ],
  ])('rejects an explicit empty %s instead of replacing it with a default', (attribute, source) => {
    const parsed = parseBpmnXml(bpmn(source))
    expect(parsed.success).toBe(false)
    expect(parsed.error?.message).toContain(attribute)
  })

  it.each([
    ['true', true],
    ['false', false],
    ['1', true],
    ['0', false],
  ] as const)('accepts XML boolean spelling %s', (value, expected) => {
    const parsed = parseBpmnXml(
      bpmn(`<bpmn:serviceTask id="task">
        <bpmn:multiInstanceLoopCharacteristics isSequential="${value}"/>
      </bpmn:serviceTask>`)
    )
    expect(parsed.success, parsed.error?.message).toBe(true)
    expect(parsed.data?.nodes[0].properties.loopCharacteristics).toMatchObject({
      isSequential: expected,
    })
  })

  it('uses the default only when a boolean attribute is absent', () => {
    const parsed = parseBpmnXml(
      bpmn(
        '<bpmn:serviceTask id="task"><bpmn:multiInstanceLoopCharacteristics/></bpmn:serviceTask>'
      )
    )
    expect(parsed.success, parsed.error?.message).toBe(true)
    expect(parsed.data?.nodes[0].properties.loopCharacteristics).toMatchObject({
      isSequential: false,
    })
  })
})

function bpmnWithBounds(x: string): string {
  return bpmn('<bpmn:startEvent id="start"/>').replace(
    '</bpmn:definitions>',
    `<bpmndi:BPMNDiagram xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
      xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" id="diagram">
      <bpmndi:BPMNPlane id="plane" bpmnElement="flow">
        <bpmndi:BPMNShape id="shape" bpmnElement="start">
          <dc:Bounds x="${x}" y="0" width="36" height="36"/>
        </bpmndi:BPMNShape>
      </bpmndi:BPMNPlane>
    </bpmndi:BPMNDiagram></bpmn:definitions>`
  )
}

describe('BPMN diagram number attributes', () => {
  it.each(['0x10', '0b10', '0o10'])('rejects a non-XML number spelling %s', (value) => {
    const parsed = parseBpmnXml(bpmnWithBounds(value))
    expect(parsed.success).toBe(false)
    expect(parsed.error?.message).toContain('x')
  })

  it.each(['0', '+1', '-2.5', '.5', '1e2'])('accepts decimal number spelling %s', (value) => {
    const parsed = parseBpmnXml(bpmnWithBounds(value))
    expect(parsed.success, parsed.error?.message).toBe(true)
    expect(parsed.data?.nodes[0].position.x).toBe(Number(value))
  })
})
