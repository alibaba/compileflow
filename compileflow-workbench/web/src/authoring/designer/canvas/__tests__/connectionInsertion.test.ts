import { describe, expect, it } from 'vitest'

import { parseBpmnXml } from '@/shared/processes/serialization/bpmnXmlCodec'
import { generateProcessXml } from '@/shared/processes/serialization/flowXml'
import { parseTbbpmXml } from '@/shared/processes/serialization/tbbpmXmlCodec'
import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'

import {
  insertionBlockReason,
  planConnectionInsertion,
  type ConnectionInsertion,
} from '../connectionInsertion'

const tbbpm = () =>
  parseTbbpmXml(
    '<bpm code="routing"><start id="start"><transition to="decision"/></start><exclusive id="decision" g="100,100,100,100"><transition name="Approved" condition="approved" to="yes"/><transition name="Fallback" to="no"/></exclusive><scriptTask id="yes" g="600,100,200,100"><action type="script" language="qlexpress"><code>1</code></action><transition to="end"/></scriptTask><scriptTask id="no" g="600,350,200,100"><action type="script" language="qlexpress"><code>0</code></action><transition to="end"/></scriptTask><end id="end" g="1000,100,80,80"/></bpm>'
  ).data!
const bpmn = () => {
  const result = parseBpmnXml(
    '<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance" targetNamespace="urn:test"><process id="routing" isExecutable="true"><startEvent id="start"/><exclusiveGateway id="decision" default="fallback"/><scriptTask id="yes" scriptFormat="qlexpress"><script>1</script></scriptTask><scriptTask id="no" scriptFormat="qlexpress"><script>0</script></scriptTask><endEvent id="end"/><sequenceFlow id="entry" sourceRef="start" targetRef="decision"/><sequenceFlow id="condition" name="Approved" sourceRef="decision" targetRef="yes"><conditionExpression xsi:type="tFormalExpression" language="java">approved</conditionExpression></sequenceFlow><sequenceFlow id="fallback" name="Fallback" sourceRef="decision" targetRef="no"/><sequenceFlow id="yesEnd" sourceRef="yes" targetRef="end"/><sequenceFlow id="noEnd" sourceRef="no" targetRef="end"/></process></definitions>'
  )
  if (!result.data) throw new Error(result.error?.message ?? 'Invalid BPMN fixture')
  return result.data
}
function input(flow: UnifiedProcessDefinition, target = 'yes'): ConnectionInsertion {
  return {
    connectionId: flow.connections.find((edge) => edge.targetId === target)!.id,
    nodeId: 'inserted',
    outgoingId: 'outgoing',
    type: flow.type === 'TBBPM' ? 'scriptTask' : 'bpmn:ScriptTask',
    name: 'Added task',
  }
}
describe('safe connection subdivision', () => {
  it('preserves TBBPM transition identity, condition, label and original graph data', () => {
    const flow = tbbpm()
    const command = input(flow)
    const before = structuredClone(flow)
    const edit = planConnectionInsertion(flow, command)!
    expect(edit.incoming).toMatchObject({
      id: command.connectionId,
      sourceId: 'decision',
      targetId: 'inserted',
      condition: 'approved',
      name: 'Approved',
    })
    expect(edit.outgoing).toMatchObject({ sourceId: 'inserted', targetId: 'yes' })
    expect(edit.outgoing).not.toHaveProperty('condition')
    expect(edit.outgoing).not.toHaveProperty('name')
    expect(flow).toEqual(before)
    expect(edit.node.properties).toEqual({})
    expect(edit.node.position.x).toBeGreaterThan(200)
    expect(edit.node.position.x + edit.node.size.width).toBeLessThan(600)
  })
  it('preserves the BPMN default edge reference and round-trips the resulting topology', () => {
    const flow = bpmn()
    const edit = planConnectionInsertion(flow, input(flow, 'no'))!
    expect(edit.incoming).toMatchObject({
      id: 'fallback',
      sourceId: 'decision',
      targetId: 'inserted',
      name: 'Fallback',
    })
    expect(edit.outgoing).not.toHaveProperty('condition')
    // Draft tasks follow the same defaults as palette nodes. Configure the script before execution.
    const updated = {
      ...flow,
      nodes: [
        ...flow.nodes,
        {
          ...edit.node,
          type: 'bpmn:ScriptTask' as const,
          properties: { scriptFormat: 'qlexpress', script: '1' },
        },
      ],
      connections: [
        ...flow.connections.map((edge) => (edge.id === edit.incoming.id ? edit.incoming : edge)),
        edit.outgoing,
      ],
    }
    const xml = generateProcessXml(updated)
    const parsed = parseBpmnXml(xml).data!
    expect(parsed.nodes.find((node) => node.id === 'decision')?.properties.default).toBe('fallback')
    expect(parsed.connections.find((edge) => edge.id === 'fallback')).toMatchObject({
      targetId: 'inserted',
      name: 'Fallback',
    })
    expect(parsed.connections.find((edge) => edge.id === 'outgoing')).toMatchObject({
      sourceId: 'inserted',
      targetId: 'no',
    })
  })
  it('keeps port ownership and ordered bends when splitting declared editor geometry', () => {
    const flow = tbbpm()
    const command = input(flow)
    const edge = flow.connections.find((edge) => edge.id === command.connectionId)!
    edge.sourcePort = 'right'
    edge.targetPort = 'left'
    edge.waypoints = [
      { x: 250, y: 150 },
      { x: 400, y: 150 },
      { x: 550, y: 150 },
    ]
    const edit = planConnectionInsertion(flow, command)!
    expect(edit.incoming.sourcePort).toBe('right')
    expect(edit.incoming.targetPort).toBeUndefined()
    expect(edit.outgoing.targetPort).toBe('left')
    expect([...(edit.incoming.waypoints ?? []), ...(edit.outgoing.waypoints ?? [])]).toEqual(
      edge.waypoints
    )
  })
  it('inherits the exact parent scope; refuses cross-scope or missing parents', () => {
    const flow = tbbpm()
    const command = input(flow)
    flow.nodes.push({
      id: 'scope',
      type: 'while',
      position: { x: 0, y: 0 },
      size: { width: 1200, height: 800 },
      properties: { condition: 'true' },
    })
    for (const id of ['decision', 'yes', 'no'])
      flow.nodes.find((node) => node.id === id)!.parentId = 'scope'
    expect(planConnectionInsertion(flow, command)?.node.parentId).toBe('scope')
    flow.nodes.find((node) => node.id === 'yes')!.parentId = undefined
    expect(planConnectionInsertion(flow, command)).toBeNull()
    flow.nodes.find((node) => node.id === 'yes')!.parentId = 'scope'
    flow.nodes = flow.nodes.filter((node) => node.id !== 'scope')
    expect(planConnectionInsertion(flow, command)).toBeNull()
  })
  it('fails closed for joins, structural gateways, opaque geometry and invalid IDs or types', () => {
    const flow = tbbpm()
    const command = input(flow)
    expect(
      insertionBlockReason(flow, flow.connections.find((edge) => edge.targetId === 'end')!.id)
    ).toBe('structured')
    expect(planConnectionInsertion(flow, { ...command, nodeId: 'yes' })).toBeNull()
    expect(planConnectionInsertion(flow, { ...command, outgoingId: 'inserted' })).toBeNull()
    expect(planConnectionInsertion(flow, { ...command, type: 'bpmn:ServiceTask' })).toBeNull()
    const edge = flow.connections.find((edge) => edge.id === command.connectionId)!
    edge.g = 'opaque path data'
    expect(insertionBlockReason(flow, command.connectionId)).toBe('opaqueGeometry')
    delete edge.g
    flow.nodes.find((node) => node.id === 'decision')!.type = 'parallel'
    expect(insertionBlockReason(flow, command.connectionId)).toBe('structured')
  })
})
