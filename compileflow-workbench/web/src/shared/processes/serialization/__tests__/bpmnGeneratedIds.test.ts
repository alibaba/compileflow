import { describe, expect, test } from 'vitest'

import type { BpmnProcessDefinition } from '../../types/flowDefinition'
import { parseBpmnXml } from '../bpmnXmlCodec'
import { generateProcessXml } from '../flowXml'

function definition(endId: string, definitionsId = 'defs'): BpmnProcessDefinition {
  const result = parseBpmnXml(`
    <bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
        targetNamespace="http://www.compileflow.org"${definitionsId ? ` id="${definitionsId}"` : ''}>
      <bpmn:process id="demo" isExecutable="true">
        <bpmn:startEvent id="start"/>
        <bpmn:endEvent id="${endId}"/>
        <bpmn:sequenceFlow id="flow" sourceRef="start" targetRef="${endId}"/>
      </bpmn:process>
    </bpmn:definitions>
  `)
  expect(result.success).toBe(true)
  if (!result.data) throw new Error('Expected a valid BPMN source')
  return result.data
}

function requireUniqueXmlIds(xml: string): Document {
  const document = new DOMParser().parseFromString(xml, 'text/xml')
  const ids = Array.from(document.querySelectorAll('[id]'), (element) => element.getAttribute('id'))
  expect(new Set(ids).size).toBe(ids.length)
  return document
}

describe('generated BPMN identities', () => {
  test.each([
    ['end', 'defs'],
    ['BPMNDiagram_demo', 'defs'],
    ['BPMNPlane_demo', 'defs'],
    ['BPMNShape_start', 'defs'],
    ['BPMNEdge_flow', 'defs'],
    ['Definitions_demo', ''],
  ])('keeps authored node %s distinct from generated XML IDs', (endId, definitionsId) => {
    const source = definition(endId, definitionsId)
    const before = structuredClone(source)
    const xml = generateProcessXml(source)
    requireUniqueXmlIds(xml)
    const reopened = parseBpmnXml(xml)
    expect(reopened.success).toBe(true)
    expect(reopened.data?.nodes.map((node) => node.id)).toEqual(['start', endId])
    expect(
      reopened.data?.connections.map(({ id, sourceId, targetId }) => ({ id, sourceId, targetId }))
    ).toEqual([{ id: 'flow', sourceId: 'start', targetId: endId }])
    expect(source).toEqual(before)
    expect(generateProcessXml(source)).toBe(xml)
  })

  test('reserves authored IDs before allocating a deterministic free suffix', () => {
    const source = definition('BPMNShape_start')
    source.messages = [
      { id: 'BPMNShape_start_1', name: 'first' },
      { id: 'BPMNShape_start_2', name: 'second' },
    ]
    const xml = generateProcessXml(source)
    const document = requireUniqueXmlIds(xml)
    const shape = Array.from(
      document.getElementsByTagNameNS('http://www.omg.org/spec/BPMN/20100524/DI', 'BPMNShape')
    ).find((element) => element.getAttribute('bpmnElement') === 'start')
    expect(shape?.getAttribute('id')).toBe('BPMNShape_start_3')
    expect(parseBpmnXml(xml).data?.messages).toEqual(source.messages)
  })

  test('preserves an explicitly authored definitions ID', () => {
    const source = definition('end', 'authored_definitions')
    const document = requireUniqueXmlIds(generateProcessXml(source))
    expect(document.documentElement.getAttribute('id')).toBe('authored_definitions')
  })
})
