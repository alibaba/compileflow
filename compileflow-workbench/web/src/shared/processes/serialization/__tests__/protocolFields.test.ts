import { describe, expect, test } from 'vitest'

import { validateDesignerProcess } from '@/authoring/designer/validation/designerProcessValidation'

import { validateBpmnLoopCharacteristics } from '../../types/bpmnLoop'
import {
  BPMN_ACTION_XML,
  generateActionElementXml,
  parseActionElement,
  parseMappedVariableElement,
} from '../actionXml'
import { parseBpmnXml } from '../bpmnXmlCodec'
import { generateProcessXml } from '../flowXml'
import { parseTbbpmXml } from '../tbbpmXmlCodec'

const CF_NS = 'http://www.compileflow.org'
function element(xml: string) {
  return new DOMParser().parseFromString(xml, 'text/xml').documentElement
}
function bpmn(body: string, metadata = '') {
  return `<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
    xmlns:cf="${CF_NS}" targetNamespace="urn:test" ${metadata}>
    <process id="protocol.fields" name="Process label" isExecutable="true">${body}</process>
  </definitions>`
}

describe.each([
  { name: 'TBBPM', dialect: { namespaceUri: null, prefix: '' } },
  { name: 'BPMN', dialect: BPMN_ACTION_XML },
])('$name input literals', ({ dialect }) => {
  const p = dialect.prefix
  const ns = dialect.namespaceUri ? ` xmlns:cf="${dialect.namespaceUri}"` : ''

  test('preserves declaration order, empty strings and literal spelling', () => {
    const action = parseActionElement(
      element(`<${p}action${ns} type="class" class="example.Action">
      <${p}input target="zeta" dataType="java.lang.String" value=""/>
      <${p}input target="alpha" dataType="java.lang.Integer" value="007"/>
    </${p}action>`),
      dialect
    )
    expect(action.mappings).toMatchObject([
      { target: 'zeta', value: '' },
      { target: 'alpha', value: '007' },
    ])
    const xml = generateActionElementXml(action, '', '  ', dialect)
    expect(xml.indexOf('target="zeta"')).toBeLessThan(xml.indexOf('target="alpha"'))
    expect(xml).toContain('value=""')
    expect(xml).not.toContain('defaultValue=')
  })

  test.each([false, true])('rejects the old input attribute (processCall=%s)', (processCall) => {
    expect(() =>
      parseMappedVariableElement(
        element(`<${p}input${ns} target="input" defaultValue="constant"/>`),
        dialect,
        processCall
      )
    ).toThrow('unsupported attribute "defaultValue"')
  })

  test('allows call literals without manufacturing a dataType', () => {
    expect(
      parseMappedVariableElement(
        element(`<${p}input${ns} target="input" value="constant"/>`),
        dialect,
        true
      )
    ).toMatchObject({ direction: 'input', target: 'input', value: 'constant' })
  })

  test('does not allow a literal on a reconcile input', () => {
    expect(() =>
      parseActionElement(
        element(`<${p}action${ns} type="bean"
      bean="orders" class="example.Orders" execution="effect">
      <${p}effectPolicy recovery="reconcile">
        <${p}reconcileAction type="bean" bean="orders" class="example.Orders">
          <${p}input source="request" target="request" dataType="java.lang.String" value="no"/>
        </${p}reconcileAction>
      </${p}effectPolicy>
    </${p}action>`),
        dialect
      )
    ).toThrow('unsupported attribute "value"')
  })
})

describe('explicit script execution', () => {
  test.each([undefined, 'replayable', 'effect'])(
    'preserves %s through the real save serializer',
    (execution) => {
      const attr = execution === undefined ? '' : `execution="${execution}"`
      const native = parseTbbpmXml(`<bpm code="script">
      <scriptTask id="script"><action type="script" language="qlexpress" ${attr}>
        <code>1</code>
      </action></scriptTask>
    </bpm>`).data!
      const standard = parseBpmnXml(
        bpmn(`<scriptTask id="script" scriptFormat="qlexpress"
      ${attr ? 'cf:' + attr : ''}><script>1</script></scriptTask>`)
      ).data!
      expect(native.nodes[0].properties.action?.execution).toBe(execution)
      expect(standard.nodes[0].properties.execution).toBe(execution)
      for (const definition of [native, standard]) {
        const xml = generateProcessXml(definition)
        if (execution === undefined) expect(xml).not.toContain('execution=')
        else expect(xml).toContain(attr)
      }
    }
  )
})

test('preserves definitions.name separately from process name on save', () => {
  const parsed = parseBpmnXml(bpmn('<startEvent id="start"/>', 'name="Document &amp; label"'))
  expect(parsed.success, parsed.error?.message).toBe(true)
  expect(parsed.data?.name).toBe('Process label')
  const restored = parseBpmnXml(generateProcessXml(parsed.data!)).data!
  expect(restored.properties?.definitionAttributes).toMatchObject({ name: 'Document & label' })
  expect(restored.name).toBe('Process label')
})

describe('explicit iteration item type', () => {
  test.each([undefined, '', ' ', 'not a class'])('rejects invalid cf:itemType %s', (itemType) => {
    expect(() =>
      validateBpmnLoopCharacteristics({
        type: 'multiInstance',
        isSequential: false,
        collection: 'items',
        item: 'item',
        itemType,
      })
    ).toThrow('cf:itemType')
  })

  test('accepts an explicit Object without changing standard loop defaults', () => {
    const parsed = parseBpmnXml(
      bpmn(`<serviceTask id="task">
      <multiInstanceLoopCharacteristics cf:collection="items" cf:item="item"
        cf:itemType="java.lang.Object"/>
    </serviceTask>`)
    ).data!
    const loop = parsed.nodes[0].properties.loopCharacteristics!
    expect(loop).toMatchObject({ itemType: 'java.lang.Object', isSequential: false })
    expect(() => validateBpmnLoopCharacteristics(loop)).not.toThrow()
  })
})

describe('Timer wakeAt', () => {
  test.each(['2026-12-01T09:00:00Z', '2026-12-01T09:00:00.123456789+05:45'])(
    'preserves the absolute instant %s including submillisecond precision',
    (wakeAt) => {
      const parsed = parseTbbpmXml(`<bpm code="timer">
        <start id="start"><transition to="timer"/></start>
        <timerTask id="timer" wakeAt="${wakeAt}"><transition to="end"/></timerTask>
        <end id="end"/>
      </bpm>`).data!
      expect(validateDesignerProcess(parsed).issues).toEqual([])
      const restored = parseTbbpmXml(generateProcessXml(parsed)).data!
      expect(restored.nodes.find((node) => node.id === 'timer')?.properties.wakeAt).toBe(wakeAt)
    }
  )

  test.each([
    'wakeAt="not-an-instant"',
    'wakeAt="2026-12-01T24:00:00.000000001Z"',
    'wakeAt="2026-02-30T00:00:00Z"',
    'wakeAt="2026-12-01T09:00:00Z" duration="PT1S"',
  ])('preserves an invalid draft and reports %s', (attributes) => {
    const parsed = parseTbbpmXml(
      `<bpm code="timer"><timerTask id="timer" ${attributes}/></bpm>`
    ).data!
    const restored = parseTbbpmXml(generateProcessXml(parsed)).data!
    expect(
      validateDesignerProcess(restored).issues.some(
        (issue) => issue.code === 'timerTask.wakeAt' || issue.code === 'timerTask.schedule'
      )
    ).toBe(true)
  })
})
