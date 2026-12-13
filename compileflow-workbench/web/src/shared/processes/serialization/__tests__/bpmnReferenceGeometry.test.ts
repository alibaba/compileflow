import { describe, expect, test } from 'vitest'

import { BpmnValidator } from '@/authoring/designer/validation/BpmnValidator'

import type { BpmnProcessDefinition } from '../../types/flowDefinition'
import { generateBpmnXml, parseBpmnXml } from '../bpmnXmlCodec'

const namespaces = `xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
  xmlns:tns="urn:test" xmlns:alias="urn:test" xmlns:other="urn:other"
  xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
  xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
  xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"
  xmlns:di="http://www.omg.org/spec/DD/20100524/DI"`

function document(body: string, metadata = ''): string {
  return `<definitions ${namespaces} targetNamespace="urn:test">
    <message id="approval" name="approved"/>
    <process id="process" isExecutable="true">${body}</process>${metadata}</definitions>`
}

function parsed(xml: string): BpmnProcessDefinition {
  const result = parseBpmnXml(xml)
  expect(result.success, result.error?.message).toBe(true)
  return result.data!
}

const graph = `<startEvent id="start"/><endEvent id="end"/>
  <sequenceFlow id="edge" sourceRef="start" targetRef="end"/>`

describe('BPMN reference agreement', () => {
  test.each(['orders.child', 'tns:orders.child', 'alias:orders.child'])(
    'exports the canonical child code for calledElement %s',
    (calledElement) => {
      const flow = parsed(document(`<callActivity id="call" calledElement="${calledElement}"/>`))
      expect(flow.nodes[0].properties.calledElement).toBe('orders.child')
      expect(generateBpmnXml(flow)).toContain('calledElement="orders.child"')
    }
  )

  test.each(['2026.orders', 'other:orders.child', 'missing:orders.child', ' orders.child '])(
    'rejects invalid calledElement %s on import',
    (calledElement) => {
      expect(
        parseBpmnXml(document(`<callActivity id="call" calledElement="${calledElement}"/>`)).success
      ).toBe(false)
    }
  )

  test('reopens an explicitly cleared calledElement as an incomplete draft', () => {
    const flow = parsed(document('<callActivity id="call" calledElement=""/>'))
    expect(parsed(generateBpmnXml(flow)).nodes[0].properties.calledElement).toBe('')
    expect(new BpmnValidator(flow.nodes, []).validateNodeRules()).toContainEqual(
      expect.objectContaining({ code: 'bpmn.callActivity.missingCalledElement' })
    )
  })

  test('rejects an incompatible ID or child code without renaming it', () => {
    const flow = parsed(document('<callActivity id="call" calledElement="orders.child"/>'))
    const call = flow.nodes[0]
    call.properties.calledElement = '2026.orders'
    expect(new BpmnValidator(flow.nodes, []).validateNodeRules()).toEqual(
      expect.arrayContaining([
        expect.objectContaining({
          elementId: 'call',
          code: 'bpmn.callActivity.invalidCalledElement',
        }),
      ])
    )
    expect(() => generateBpmnXml(flow)).toThrow('calledElement')
    call.properties.calledElement = 'orders.child'
    call.id = '1'
    expect(() => generateBpmnXml(flow)).toThrow('NCName')
    expect(call.id).toBe('1')
    expect(parseBpmnXml(document('<startEvent id="1"/>')).error?.message).toContain('NCName')
  })

  test.each(['approval', 'tns:approval', 'alias:approval'])(
    'resolves %s within the definitions namespace and survives reopening',
    (reference) => {
      const flow = parsed(document(`<receiveTask id="wait" messageRef="${reference}"/>`))
      expect(flow.nodes[0].properties.messageRef).toBe('approval')
      expect(parsed(generateBpmnXml(flow)).nodes[0].properties.messageRef).toBe('approval')
    }
  )

  test.each(['other:approval', 'missing:approval', 'tns:bad:approval', '\u00a0approval'])(
    'rejects invalid qualified message reference %s',
    (reference) => {
      expect(
        parseBpmnXml(document(`<receiveTask id="wait" messageRef="${reference}"/>`)).success
      ).toBe(false)
    }
  )

  test('uses the namespace binding in scope on the referring element', () => {
    const result = parseBpmnXml(
      document('<receiveTask xmlns:tns="urn:other" id="wait" messageRef="tns:approval"/>')
    )
    expect(result.success).toBe(false)
    expect(result.error?.message).toContain('targetNamespace')
  })

  test('accepts complete local or qualified incoming/outgoing references', () => {
    const xml = document(
      graph
        .replace(
          '<startEvent id="start"/>',
          '<startEvent id="start"><outgoing>tns:edge</outgoing></startEvent>'
        )
        .replace('<endEvent id="end"/>', '<endEvent id="end"><incoming>edge</incoming></endEvent>')
    )
    const flow = parsed(xml)
    expect(parsed(generateBpmnXml(flow)).connections).toHaveLength(1)
  })

  test.each([
    '<outgoing>missing</outgoing>',
    '<outgoing>edge</outgoing><outgoing>edge</outgoing>',
    '<incoming>edge</incoming>',
    '<outgoing>other:edge</outgoing>',
  ])('rejects contradictory endpoint declaration %s', (references) => {
    const result = parseBpmnXml(
      document(
        graph.replace(
          '<startEvent id="start"/>',
          `<startEvent id="start">${references}</startEvent>`
        )
      )
    )
    expect(result.success).toBe(false)
  })

  test.each([
    '<startEvent id="start"/><endEvent id="end"/><subProcess id="sub"><sequenceFlow id="edge" sourceRef="start" targetRef="end"/></subProcess>',
    '<subProcess id="sub"><startEvent id="start"/><endEvent id="end"/></subProcess><sequenceFlow id="edge" sourceRef="start" targetRef="end"/>',
    '<subProcess id="left"><startEvent id="start"/><endEvent id="end"/></subProcess><subProcess id="right"><sequenceFlow id="edge" sourceRef="start" targetRef="end"/></subProcess>',
  ])('rejects a sequence flow declared outside its endpoints container: %s', (body) => {
    const result = parseBpmnXml(document(body))
    expect(result.success).toBe(false)
    expect(result.data).toBeUndefined()
    expect(result.error?.message).toContain('declared outside its endpoints container')
  })

  test('rejects a partial reference list at a fork', () => {
    const result = parseBpmnXml(
      document(`<parallelGateway id="fork"><outgoing>left</outgoing></parallelGateway>
      <parallelGateway id="join"/>
      <sequenceFlow id="left" sourceRef="fork" targetRef="join"/>
      <sequenceFlow id="right" sourceRef="fork" targetRef="join"/>`)
    )
    expect(result.success).toBe(false)
    expect(result.error?.message).toContain('references must match exactly')
  })

  test('reports a conflicting exclusive priority with the gateway and both orders', () => {
    const result = parseBpmnXml(
      document(`<exclusiveGateway id="choose"><outgoing>normal</outgoing><outgoing>tns:vip</outgoing></exclusiveGateway>
      <endEvent id="a"/><endEvent id="b"/>
      <sequenceFlow id="vip" sourceRef="choose" targetRef="a"/>
      <sequenceFlow id="normal" sourceRef="choose" targetRef="b"/>`)
    )
    expect(result.success).toBe(false)
    expect(result.error?.message).toContain(
      'id=choose, outgoing=[normal, vip], sequenceFlow=[vip, normal]'
    )
  })

  test.each(['', '<outgoing>tns:vip</outgoing><outgoing>normal</outgoing>'])(
    'exports aligned outgoing and sequenceFlow orders in a subprocess with references %s',
    (references) => {
      const flow = parsed(
        document(`<subProcess id="sub"><startEvent id="s"/>
        <exclusiveGateway id="choose">${references}</exclusiveGateway><endEvent id="a"/><endEvent id="b"/>
        <sequenceFlow id="vip" sourceRef="choose" targetRef="a"/>
        <sequenceFlow id="entry" sourceRef="s" targetRef="choose"/>
        <sequenceFlow id="normal" sourceRef="choose" targetRef="b"/></subProcess>`)
      )
      const output = generateBpmnXml(flow)
      const dom = new DOMParser().parseFromString(output, 'text/xml')
      expect(
        Array.from(dom.getElementsByTagNameNS('*', 'outgoing'), (ref) => ref.textContent)
      ).toEqual(['vip', 'normal'])
      expect(
        parsed(output)
          .connections.filter((edge) => edge.sourceId === 'choose')
          .map((edge) => edge.id)
      ).toEqual(['vip', 'normal'])
    }
  )

  test('rejects backend catch events outside the editable subset without returning a lossy draft', () => {
    const result = parseBpmnXml(
      document(
        '<intermediateCatchEvent id="wait"><messageEventDefinition messageRef="approval"/></intermediateCatchEvent>'
      )
    )
    expect(result.success).toBe(false)
    expect(result.data).toBeUndefined()
    expect(result.error?.message).toContain('intermediateCatchEvent')
  })

  test.each(['conditionExpression', 'loopCondition'])(
    'requires xsi:type on %s with an explicit language',
    (element) => {
      const expression = `<${element} language="java">true</${element}>`
      const body =
        element === 'conditionExpression'
          ? graph.replace(
              '<sequenceFlow id="edge" sourceRef="start" targetRef="end"/>',
              `<sequenceFlow id="edge" sourceRef="start" targetRef="end">${expression}</sequenceFlow>`
            )
          : `<serviceTask id="task"><standardLoopCharacteristics>${expression}</standardLoopCharacteristics></serviceTask>`
      const result = parseBpmnXml(document(body))
      expect(result.success).toBe(false)
      expect(result.error?.message).toContain('language requires xsi:type')
      expect(
        parseBpmnXml(
          document(
            body.replace('language="java"', 'xsi:type="bpmn:tFormalExpression" language="java"')
          )
        ).success
      ).toBe(true)
    }
  )

  test.each(['conditionExpression', 'loopCondition'])(
    'accepts XML whitespace around the formal-expression QName on %s through save and reopen',
    (element) => {
      const expression = `<${element} xsi:type=" &#x9;bpmn:tFormalExpression&#xD;&#xA; " language="java">true</${element}>`
      const body =
        element === 'conditionExpression'
          ? graph.replace(
              '<sequenceFlow id="edge" sourceRef="start" targetRef="end"/>',
              `<sequenceFlow id="edge" sourceRef="start" targetRef="end">${expression}</sequenceFlow>`
            )
          : `<serviceTask id="task"><standardLoopCharacteristics>${expression}</standardLoopCharacteristics></serviceTask>`
      const flow = parsed(document(body))
      const restored = parsed(generateBpmnXml(flow))
      if (element === 'conditionExpression') {
        expect(restored.connections[0].condition).toBe('true')
      } else {
        expect(restored.nodes[0].properties.loopCharacteristics).toMatchObject({
          type: 'standard',
          loopCondition: 'true',
        })
      }
    }
  )

  test.each(['implementation', 'operationRef'])(
    'rejects the unsupported receiveTask %s attribute even when blank',
    (attribute) => {
      for (const value of ['', '   ']) {
        const result = parseBpmnXml(document(`<receiveTask id="wait" ${attribute}="${value}"/>`))
        expect(result.success).toBe(false)
        expect(result.data).toBeUndefined()
        expect(result.error?.message).toContain('implementation and operationRef')
      }
    }
  )
})

describe('BPMN gateway direction', () => {
  test.each(['exclusiveGateway', 'inclusiveGateway', 'parallelGateway'])(
    'preserves and validates direction on %s',
    (type) => {
      const flow = parsed(
        document(`<${type} id="gateway" gatewayDirection="Diverging"/>
        <endEvent id="left"/><endEvent id="right"/>
        <sequenceFlow id="a" sourceRef="gateway" targetRef="left"/>
        <sequenceFlow id="b" sourceRef="gateway" targetRef="right"/>`)
      )
      const restored = parsed(generateBpmnXml(flow))
      expect(restored.nodes[0].properties.gatewayDirection).toBe('Diverging')
      const issues = () =>
        new BpmnValidator(restored.nodes, restored.connections)
          .validateNodeRules()
          .map((issue) => issue.code)
      expect(issues()).not.toContain('bpmn.gateway.directionMismatch')
      restored.nodes[0].properties.gatewayDirection = 'Converging'
      expect(issues()).toContain('bpmn.gateway.directionMismatch')
      restored.nodes[0].properties.gatewayDirection = 'Unspecified'
      expect(issues()).not.toContain('bpmn.gateway.directionMismatch')
    }
  )

  test('rejects unknown gateway directions', () => {
    expect(
      parseBpmnXml(document('<parallelGateway id="gateway" gatewayDirection="Sideways"/>')).success
    ).toBe(false)
  })
})

describe('BPMNDI geometry authority', () => {
  const diagram = (
    points: string
  ) => `<bpmndi:BPMNDiagram id="diagram"><bpmndi:BPMNPlane id="plane" bpmnElement="process">
    <bpmndi:BPMNShape bpmnElement="start"><dc:Bounds x="0" y="0" width="36" height="36"/></bpmndi:BPMNShape>
    <bpmndi:BPMNShape bpmnElement="end"><dc:Bounds x="200" y="0" width="36" height="36"/></bpmndi:BPMNShape>
    <bpmndi:BPMNEdge bpmnElement="edge">${points}</bpmndi:BPMNEdge>
  </bpmndi:BPMNPlane></bpmndi:BPMNDiagram>`

  const withPi = (geometry: object) =>
    graph.replace(
      '<sequenceFlow id="edge" sourceRef="start" targetRef="end"/>',
      `<sequenceFlow id="edge" sourceRef="start" targetRef="end"><?workbench-edge ${JSON.stringify(geometry)}?></sequenceFlow>`
    )

  test('prefers DI bends and derived ports over conflicting PI through save and reopen', () => {
    const flow = parsed(
      document(
        withPi({ sourcePort: 'top', targetPort: 'bottom', waypoints: [{ x: 999, y: 999 }] }),
        diagram(
          '<di:waypoint x="36" y="18"/><di:waypoint x="100" y="50"/><di:waypoint x="200" y="18"/>'
        )
      )
    )
    const geometry = { sourcePort: 'right', targetPort: 'left', waypoints: [{ x: 100, y: 50 }] }
    expect(flow.connections[0]).toMatchObject(geometry)
    const saved = generateBpmnXml(flow)
    const pi = saved.match(/<\?workbench-edge (.*?)\?>/)![1]
    expect(JSON.parse(pi)).not.toHaveProperty('waypoints')
    expect(parsed(saved).connections[0]).toMatchObject(geometry)
  })

  test('PI supplements only ports that DI center endpoints cannot determine', () => {
    const flow = parsed(
      document(
        withPi({ sourcePort: 'top', targetPort: 'bottom' }),
        diagram('<di:waypoint x="18" y="18"/><di:waypoint x="218" y="18"/>')
      )
    )
    expect(flow.connections[0]).toMatchObject({
      sourcePort: 'top',
      targetPort: 'bottom',
      waypoints: [],
    })
    expect(parsed(generateBpmnXml(flow)).connections[0]).toMatchObject({
      sourcePort: 'top',
      targetPort: 'bottom',
      waypoints: [],
    })
  })

  test.each(['top', 'bottom', 'left', 'right'])(
    'preserves %s ports through repeated save and reopen for small positive node bounds',
    (port) => {
      const flow = parsed(document(graph))
      for (const node of flow.nodes) node.size = { width: 8, height: 8 }
      flow.connections[0].sourcePort = port
      flow.connections[0].targetPort = port

      const restored = parsed(generateBpmnXml(flow))
      expect(restored.connections[0]).toMatchObject({ sourcePort: port, targetPort: port })
      expect(parsed(generateBpmnXml(restored)).connections[0]).toMatchObject({
        sourcePort: port,
        targetPort: port,
      })
    }
  )

  test('rejects PI bends without an authoritative BPMNDI edge instead of dropping geometry', () => {
    const result = parseBpmnXml(document(withPi({ waypoints: [{ x: 50, y: 20 }] })))
    expect(result.success).toBe(false)
    expect(result.error?.message).toContain('waypoints require BPMNDI')
  })
})
