import { describe, expect, it } from 'vitest'

import { findBuiltInExample } from '@/shared/api/builtInExamples'
import { readFlowDefinition } from '@/shared/processes/presentation/FlowPreview'
import { generateProcessXml } from '@/shared/processes/serialization/flowXml'

import { sourceLines } from '../sourceLines'

describe('source navigation', () => {
  it.each(['learn.tbbpm.parallel', 'learn.bpmn.branch-selection'])(
    'indexes actual declarations, not transitions or diagram shapes in %s',
    async (id) => {
      const example = findBuiltInExample(id)!
      const flow = (await readFlowDefinition(example.code!, example.modelType))!
      const xml = generateProcessXml(flow)
      const { byLine, byId } = sourceLines(xml, flow.nodes)
      expect(byLine.size).toBe(flow.nodes.length)
      for (const node of flow.nodes) {
        const line = byId.get(node.id)!
        expect(byLine.get(line)).toBe(node)
        expect(xml.split('\n')[line - 1]).toContain('id="' + node.id + '"')
      }
    }
  )

  it('uses both the escaped id and the element name, regardless of indentation', () => {
    const node = {
      type: 'scriptTask',
      id: 'a&b',
      name: 'Test',
      properties: {},
      position: { x: 40, y: 70 },
      size: { width: 120, height: 42 },
    } as const
    const { byLine, byId } = sourceLines(
      [
        '<transition id="a&amp;b"/>',
        '  <scriptTask id="a&amp;b2"/>',
        '      <scriptTask id="a&amp;b" name="Test"/>',
        '<bpmndi:BPMNShape id="a&amp;b"/>',
      ].join('\r\n'),
      [node]
    )
    expect([...byLine.keys()]).toEqual([3])
    expect(byId.get(node.id)).toBe(3)
  })
})
