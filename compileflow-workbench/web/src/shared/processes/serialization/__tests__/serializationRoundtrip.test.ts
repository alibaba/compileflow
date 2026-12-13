import { describe, expect, it } from 'vitest'

import type { BpmnNode } from '../../types/flowDefinition'
import { generateBpmnXml, parseBpmnXml } from '../bpmnXmlCodec'
import { generateProcessXml } from '../flowXml'
import { parseTbbpmXml } from '../tbbpmXmlCodec'

const mixedTextModels = {
  TBBPM: `<bpm code="text.boundary">
    <start id="s"><transition to="a"/></start>
    <autoTask id="a"><action type="class" class="example.TextService" method="append">
      <input target="arg" dataType="java.lang.String" value="value"/>
      <invocationPolicy timeout="PT1S"/>
    </action><transition to="e"/></autoTask>
    <end id="e"/>
  </bpm>`,
  BPMN: `<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
      xmlns:cf="http://www.compileflow.org" targetNamespace="text.boundary">
    <process id="text.boundary" isExecutable="true">
      <startEvent id="s"/>
      <serviceTask id="a"><extensionElements>
        <cf:action type="class" class="example.TextService" method="append">
          <cf:input target="arg" dataType="java.lang.String" value="value"/>
          <cf:invocationPolicy timeout="PT1S"/>
        </cf:action>
      </extensionElements></serviceTask>
      <endEvent id="e"/>
      <sequenceFlow id="f1" sourceRef="s" targetRef="a"/>
      <sequenceFlow id="f2" sourceRef="a" targetRef="e"/>
    </process>
  </definitions>`,
}

const mixedTextLocations = [
  ['TBBPM', 'bpm'],
  ['TBBPM', 'autoTask'],
  ['TBBPM', 'action'],
  ['TBBPM', 'input'],
  ['TBBPM', 'invocationPolicy'],
  ['TBBPM', 'transition'],
  ['BPMN', 'definitions'],
  ['BPMN', 'process'],
  ['BPMN', 'serviceTask'],
  ['BPMN', 'extensionElements'],
  ['BPMN', 'cf:action'],
  ['BPMN', 'cf:input'],
  ['BPMN', 'cf:invocationPolicy'],
  ['BPMN', 'sequenceFlow'],
] as const

const action =
  '<action type="class" class="example.TextService" method="join"><output target="result" dataType="java.lang.String"/></action>'

describe('designer XML roundtrip invariants', () => {
  it.each(['TBBPM', 'BPMN'] as const)(
    'uses class for method actions and reconciliation in %s',
    (type) => {
      const parse = type === 'TBBPM' ? parseTbbpmXml : parseBpmnXml
      const prefix = type === 'TBBPM' ? '' : 'cf:'
      const xml = mixedTextModels[type]
        .replace('type="class"', 'type="class" execution="effect"')
        .replace(
          `</${prefix}action>`,
          `<${prefix}effectPolicy recovery="reconcile" maxAttempts="1" maxReconcileAttempts="1" recoveryDelay="PT1S">
        <${prefix}reconcileAction type="class" class="example.Lookup" method="lookup"/>
      </${prefix}effectPolicy></${prefix}action>`
        )
      for (const tag of ['action', 'reconcileAction']) {
        const parsed = parse(
          xml.replace(`<${prefix}${tag} type="class"`, `<${prefix}${tag} type="java"`)
        )
        expect(parsed.success).toBe(false)
        expect(parsed.error?.message).toContain('Unsupported action type "java"')
      }

      const parsed = parse(xml)
      expect(parsed.success, parsed.error?.message).toBe(true)
      const generated = generateProcessXml(parsed.data!)
      expect(generated).toContain(`<${prefix}action type="class"`)
      expect(generated).toContain(`<${prefix}reconcileAction type="class"`)
      const reopened = parse(generated)
      expect(reopened.success, reopened.error?.message).toBe(true)
      expect(reopened.data!.nodes.find((node) => node.id === 'a')!.properties.action).toMatchObject(
        {
          actionType: 'class',
          className: 'example.TextService',
          method: 'append',
          effectPolicy: {
            reconcileAction: { actionType: 'class', className: 'example.Lookup', method: 'lookup' },
          },
        }
      )
    }
  )

  describe.each(mixedTextLocations)('%s %s character content', (type, tagName) => {
    it.each(['text', 'CDATA', 'non-XML whitespace'] as const)(
      'rejects unsupported %s before it can disappear on export',
      (content) => {
        const document = new DOMParser().parseFromString(mixedTextModels[type], 'text/xml')
        const element = document.getElementsByTagName(tagName)[0]
        element.appendChild(
          content === 'CDATA'
            ? document.createCDATASection('unsupported text')
            : document.createTextNode(content === 'text' ? 'unsupported text' : '\u00a0')
        )

        const xml = new XMLSerializer().serializeToString(document)
        const parsed = type === 'TBBPM' ? parseTbbpmXml(xml) : parseBpmnXml(xml)

        expect(parsed.success).toBe(false)
        expect(parsed.error?.message).toContain('must not contain text')
      }
    )
  })

  it.each(['TBBPM', 'BPMN'] as const)(
    'accepts %s XML layout whitespace, comments and processing instructions',
    (type) => {
      const document = new DOMParser().parseFromString(mixedTextModels[type], 'text/xml')
      for (const [format, tagName] of mixedTextLocations) {
        if (format !== type) continue
        const element = document.getElementsByTagName(tagName)[0]
        element.appendChild(document.createTextNode('\t\r\n '))
        element.appendChild(document.createCDATASection('\t\r\n '))
        element.appendChild(document.createComment('editor comment'))
        element.appendChild(document.createProcessingInstruction('review', 'layout'))
      }
      const xml = new XMLSerializer().serializeToString(document)
      const parsed = type === 'TBBPM' ? parseTbbpmXml(xml) : parseBpmnXml(xml)
      expect(parsed.success, parsed.error?.message).toBe(true)

      const generated = generateProcessXml(parsed.data!)
      const reopened = type === 'TBBPM' ? parseTbbpmXml(generated) : parseBpmnXml(generated)
      expect(reopened.success, reopened.error?.message).toBe(true)
      expect(reopened.data!.nodes).toHaveLength(3)
      expect(reopened.data!.connections).toHaveLength(2)
    }
  )

  it('preserves supported BPMN text fields and CDATA', () => {
    const xml = `<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
        xmlns:cf="http://www.compileflow.org" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" targetNamespace="text.fields">
      <process id="text.fields" isExecutable="true">
        <documentation><![CDATA[Process\u00a0notes & details]]></documentation>
        <extensionElements>
          <cf:var name="value" dataType="java.lang.Integer" inOutType="inner" defaultValue="1"/>
        </extensionElements>
        <startEvent id="s"><outgoing>fs</outgoing></startEvent>
        <exclusiveGateway id="g" default="fe">
          <incoming>fs</incoming><outgoing>fg</outgoing><outgoing>fe</outgoing>
        </exclusiveGateway>
        <scriptTask id="task" scriptFormat="java">
          <documentation><![CDATA[Task\u00a0notes <details>]]></documentation>
          <incoming>fg</incoming><outgoing>ft</outgoing>
          <standardLoopCharacteristics testBefore="true" loopMaximum="3">
            <loopCondition xsi:type="tFormalExpression" language="java"><![CDATA[value < 3]]></loopCondition>
          </standardLoopCharacteristics>
          <script><![CDATA[value = value + 1;]]></script>
        </scriptTask>
        <endEvent id="e"><incoming>fe</incoming><incoming>ft</incoming></endEvent>
        <sequenceFlow id="fs" sourceRef="s" targetRef="g"/>
        <sequenceFlow id="fg" sourceRef="g" targetRef="task">
          <conditionExpression xsi:type="tFormalExpression" language="java"><![CDATA[value > 0]]></conditionExpression>
        </sequenceFlow>
        <sequenceFlow id="fe" sourceRef="g" targetRef="e"/>
        <sequenceFlow id="ft" sourceRef="task" targetRef="e"/>
      </process>
    </definitions>`
    const parsed = parseBpmnXml(xml)
    expect(parsed.success, parsed.error?.message).toBe(true)

    const generated = generateBpmnXml(parsed.data!)
    const reopened = parseBpmnXml(generated)
    expect(reopened.success, reopened.error?.message).toBe(true)
    expect(reopened.data!.description).toBe('Process\u00a0notes & details')
    const task = reopened.data!.nodes.find((node) => node.id === 'task')!
    expect(task.documentation).toBe('Task\u00a0notes <details>')
    expect(task.properties.script).toBe('value = value + 1;')
    expect(task.properties.loopCharacteristics).toMatchObject({ loopCondition: 'value < 3' })
    expect(reopened.data!.connections.find((connection) => connection.id === 'fg')!.condition).toBe(
      'value > 0'
    )
    expect(reopened.data!.connections).toEqual(
      expect.arrayContaining([
        expect.objectContaining({ id: 'fs', sourceId: 's', targetId: 'g' }),
        expect.objectContaining({ id: 'fg', sourceId: 'g', targetId: 'task' }),
        expect.objectContaining({ id: 'fe', sourceId: 'g', targetId: 'e' }),
        expect.objectContaining({ id: 'ft', sourceId: 'task', targetId: 'e' }),
      ])
    )
  })

  describe.each(['TBBPM', 'BPMN action', 'BPMN script'] as const)('%s script source', (type) => {
    it.each(['\r', '\r\n', '\r\r', '\n\r'])(
      'preserves carriage returns in script and reconcile source (%j)',
      (lineEnding) => {
        const policy =
          '<effectPolicy recovery="reconcile" maxAttempts="1" maxReconcileAttempts="1" recoveryDelay="PT1S">' +
          '<reconcileAction type="script" language="java"><code>return 1;</code></reconcileAction></effectPolicy>'
        const scriptAction =
          '<action type="script" language="java" execution="effect"><code>return 1;</code>' +
          policy +
          '</action>'
        const qualified = (value: string) =>
          value.replace(/<(\/?)(action|code|effectPolicy|reconcileAction)(?=[\s>])/g, '<$1cf:$2')
        const sourceXml =
          type === 'TBBPM'
            ? `<bpm code="demo"><scriptTask id="script">${scriptAction}</scriptTask></bpm>`
            : `<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:cf="http://www.compileflow.org" targetNamespace="demo"><process id="demo" isExecutable="true">${
                type === 'BPMN action'
                  ? `<serviceTask id="script"><extensionElements>${qualified(scriptAction)}</extensionElements></serviceTask>`
                  : `<scriptTask id="script" scriptFormat="java" cf:execution="effect"><extensionElements>${qualified(policy)}</extensionElements><script>return 1;</script></scriptTask>`
              }</process></definitions>`
        const parsed = type === 'TBBPM' ? parseTbbpmXml(sourceXml) : parseBpmnXml(sourceXml)
        expect(parsed.success, parsed.error?.message).toBe(true)
        const properties = parsed.data!.nodes[0].properties
        const source = `${lineEnding}\t// source${lineEnding}return "a]]>b &amp; &#13; 😀";${lineEnding}`
        const reconcileSource = `// reconcile${lineEnding}${source}`
        if (type === 'BPMN script') {
          const scriptProperties = (parsed.data!.nodes[0] as BpmnNode).properties
          scriptProperties.script = source
          scriptProperties.effectPolicy!.reconcileAction!.source = reconcileSource
        } else {
          properties.action!.source = source
          properties.action!.effectPolicy!.reconcileAction!.source = reconcileSource
        }

        const generated = generateProcessXml(parsed.data!)
        const reopened = type === 'TBBPM' ? parseTbbpmXml(generated) : parseBpmnXml(generated)

        expect(reopened.success, reopened.error?.message).toBe(true)
        const restored = reopened.data!.nodes[0].properties
        if (type === 'BPMN script') {
          const scriptProperties = (reopened.data!.nodes[0] as BpmnNode).properties
          expect(scriptProperties.script).toBe(source)
          expect(scriptProperties.effectPolicy!.reconcileAction!.source).toBe(reconcileSource)
        } else {
          expect(restored.action!.source).toBe(source)
          expect(restored.action!.effectPolicy!.reconcileAction!.source).toBe(reconcileSource)
        }
      }
    )
  })

  it.each(['TBBPM', 'BPMN'] as const)(
    'reopens %s after adding inputs after existing output mappings',
    (type) => {
      const source =
        type === 'TBBPM'
          ? `<bpm code="demo" name="demo"><var name="result" dataType="java.lang.String" inOutType="return"/><autoTask id="a">${action}</autoTask></bpm>`
          : `<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:cf="http://www.compileflow.org" targetNamespace="demo"><process id="demo" isExecutable="true"><serviceTask id="a"><extensionElements>${action.replace(/<(\/?)(action|output)/g, '<$1cf:$2')}</extensionElements></serviceTask></process></definitions>`
      const parsed = type === 'TBBPM' ? parseTbbpmXml(source) : parseBpmnXml(source)
      expect(parsed.success, parsed.error?.message).toBe(true)
      const mapping = parsed.data!.nodes[0].properties.action!.mappings!
      mapping.push({
        direction: 'input',
        target: 'first',
        dataType: 'java.lang.String',
        value: 'one',
      })
      mapping.push({
        direction: 'input',
        target: 'second',
        dataType: 'java.lang.String',
        value: 'two',
      })
      const xml = generateProcessXml(parsed.data!)
      const reopened = type === 'TBBPM' ? parseTbbpmXml(xml) : parseBpmnXml(xml)
      expect(reopened.success, reopened.error?.message).toBe(true)
      expect(
        reopened.data!.nodes[0].properties.action!.mappings!.map((item) => item.target)
      ).toEqual(['first', 'second', 'result'])
      expect(mapping.map((item) => item.target)).toEqual(['result', 'first', 'second'])
    }
  )

  it('imports standard BPMN DI endpoints as ports, retains only bends, and follows moved nodes across repeated reloads', () => {
    const original = parseBpmnXml(
      '<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:di="http://www.omg.org/spec/DD/20100524/DI" xmlns:dc="http://www.omg.org/spec/DD/20100524/DC" targetNamespace="demo"><process id="demo" isExecutable="true"><startEvent id="s"/><endEvent id="e"/><sequenceFlow id="f" sourceRef="s" targetRef="e"/></process><bpmndi:BPMNDiagram id="d"><bpmndi:BPMNPlane id="p" bpmnElement="demo"><bpmndi:BPMNShape id="sdi" bpmnElement="s"><dc:Bounds x="0" y="0" width="36" height="36"/></bpmndi:BPMNShape><bpmndi:BPMNShape id="edi" bpmnElement="e"><dc:Bounds x="200" y="0" width="36" height="36"/></bpmndi:BPMNShape><bpmndi:BPMNEdge id="fdi" bpmnElement="f"><di:waypoint x="36" y="18"/><di:waypoint x="100" y="50"/><di:waypoint x="200" y="18"/></bpmndi:BPMNEdge></bpmndi:BPMNPlane></bpmndi:BPMNDiagram></definitions>'
    )
    expect(original.success, original.error?.message).toBe(true)
    let flow = original.data!
    expect(flow.connections[0]).toMatchObject({
      sourcePort: 'right',
      targetPort: 'left',
      waypoints: [{ x: 100, y: 50 }],
    })
    flow.nodes.find((node) => node.id === 's')!.position.y = 100
    for (let iteration = 0; iteration < 3; iteration++) {
      const xml = generateBpmnXml(flow)
      const dom = new DOMParser().parseFromString(xml, 'application/xml')
      const points = Array.from(
        dom.getElementsByTagNameNS('http://www.omg.org/spec/DD/20100524/DI', 'waypoint')
      ).map((point) => ({ x: Number(point.getAttribute('x')), y: Number(point.getAttribute('y')) }))
      expect(points).toEqual([
        { x: 30, y: 118 },
        { x: 100, y: 50 },
        { x: 206, y: 18 },
      ])
      flow = parseBpmnXml(xml).data!
      expect(flow.connections[0].waypoints).toEqual([{ x: 100, y: 50 }])
    }
  })
})
