import { describe, expect, test } from 'vitest'

import { generateBpmnXml, parseBpmnXml } from '../bpmnXmlCodec'

function chainWithExplicitReferences(size: number): string {
  const nodes = Array.from({ length: size }, (_, index) => {
    const type = index === 0 ? 'startEvent' : index === size - 1 ? 'endEvent' : 'serviceTask'
    const incoming = index > 0 ? `<incoming>tns:e${index - 1}</incoming>` : ''
    const outgoing = index < size - 1 ? `<outgoing>e${index}</outgoing>` : ''
    return `<${type} id="n${index}">${incoming}${outgoing}</${type}>`
  })
  const flows = Array.from(
    { length: size - 1 },
    (_, index) => `<sequenceFlow id="e${index}" sourceRef="n${index}" targetRef="n${index + 1}"/>`
  )
  return `<definitions xmlns="http://www.omg.org/spec/BPMN/20100524/MODEL"
    xmlns:tns="urn:reference-scale" targetNamespace="urn:reference-scale">
    <process id="scale" isExecutable="true">${nodes.join('')}${flows.join('')}</process>
    </definitions>`
}

describe('BPMN explicit sequence-flow reference validation', () => {
  test.each([100, 500])(
    'indexes endpoint declarations without rescanning every edge for %i nodes',
    (size) => {
      // Count endpoint reads, not machine-dependent wall-clock time. Do not retain
      // the arguments of every DOM operation while measuring a large document.
      const original = Element.prototype.getAttribute
      let endpointReads = 0
      Element.prototype.getAttribute = function (name: string) {
        if (name === 'sourceRef' || name === 'targetRef') endpointReads++
        return original.call(this, name)
      }
      try {
        const parsed = parseBpmnXml(chainWithExplicitReferences(size))
        expect(parsed.success, parsed.error?.message).toBe(true)
        expect(parsed.data?.nodes).toHaveLength(size)
        expect(parsed.data?.connections).toHaveLength(size - 1)
        expect(
          endpointReads,
          'Sequence-flow endpoint reads should scale with edge count'
        ).toBeLessThanOrEqual(8 * (size - 1))
      } finally {
        Element.prototype.getAttribute = original
      }
    }
  )

  test('retains the complete ordered graph through a large explicitly referenced XML round trip', () => {
    const source = parseBpmnXml(chainWithExplicitReferences(500))
    expect(source.success, source.error?.message).toBe(true)
    const reopened = parseBpmnXml(generateBpmnXml(source.data!))
    expect(reopened.success, reopened.error?.message).toBe(true)
    expect(
      reopened.data?.connections.map(({ id, sourceId, targetId }) => ({ id, sourceId, targetId }))
    ).toEqual(
      source.data?.connections.map(({ id, sourceId, targetId }) => ({ id, sourceId, targetId }))
    )
    expect(reopened.data?.nodes.map(({ id, type, parentId }) => ({ id, type, parentId }))).toEqual(
      source.data?.nodes.map(({ id, type, parentId }) => ({ id, type, parentId }))
    )
  })
})
