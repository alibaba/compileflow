import { describe, expect, it } from 'vitest'

import type { BpmnNode } from '@/shared/processes/types/flowDefinition'
import type { TbbpmNode } from '@/shared/processes/types/tbbpm'

import { BpmnValidator } from '../BpmnValidator'
import { TbbpmValidator } from '../TbbpmValidator'

function chain(size: number) {
  let endpointReads = 0
  const connections = Array.from({ length: size - 1 }, (_, index) => ({
    id: `edge-${index}`,
    get sourceId() {
      endpointReads++
      return `n${index}`
    },
    get targetId() {
      endpointReads++
      return `n${index + 1}`
    },
  }))
  return { connections, reads: () => endpointReads }
}
const action = { actionType: 'class' as const, className: 'example.Handler', method: 'run' }

describe('format validation adjacency scaling', () => {
  it.each(['BPMN', 'TBBPM'] as const)(
    '%s visits connection endpoints linearly while validating a valid 1000-node chain',
    (dialect) => {
      const counts = [100, 1000].map((size) => {
        const graph = chain(size)
        const base = (index: number) => ({ id: `n${index}`, position: { x: index, y: 0 } })
        const validator =
          dialect === 'BPMN'
            ? new BpmnValidator(
                Array.from({ length: size }, (_, index): BpmnNode => ({
                  ...base(index),
                  type:
                    index === 0
                      ? 'bpmn:StartEvent'
                      : index === size - 1
                        ? 'bpmn:EndEvent'
                        : 'bpmn:ServiceTask',
                  properties: index > 0 && index < size - 1 ? { action } : {},
                })),
                graph.connections
              )
            : new TbbpmValidator(
                Array.from({ length: size }, (_, index): TbbpmNode => ({
                  ...base(index),
                  type: index === 0 ? 'start' : index === size - 1 ? 'end' : 'autoTask',
                  properties: index > 0 && index < size - 1 ? { action } : {},
                })),
                graph.connections
              )
        expect(validator.validateNodeRules()).toEqual([])
        return graph.reads()
      })
      // A 10x graph must not perform the ~100x endpoint reads of per-node edge scans.
      expect(counts[1]).toBeLessThan(counts[0] * 12)
      expect(counts[1]).toBeLessThan(1000 * 30)
    }
  )

  it('keeps ordered diagnostics for duplicates, self loops and dangling edges across repeated validation', () => {
    const nodes: TbbpmNode[] = [
      { id: 's', type: 'start', position: { x: 0, y: 0 }, properties: {} },
      { id: 'e', type: 'end', position: { x: 1, y: 0 }, properties: {} },
    ]
    const connections = [
      { id: 'self', sourceId: 's', targetId: 's', condition: 'enabled' as string | undefined },
      { id: 'missing', sourceId: 's', targetId: 'absent' },
    ]
    const validator = new TbbpmValidator(nodes, connections)
    const issues = validator.validateNodeRules()
    expect(issues.map(({ elementId, code }) => [elementId, code])).toEqual([
      ['s', 'start.shouldNotHaveIncoming'],
      ['s', 'node.requiresExplicitGateway'],
      ['s', 'node.conditionRequiresGateway'],
      ['e', 'end.mustHaveIncoming'],
      ['self', 'conn.selfLoop'],
      ['missing', 'conn.missingTarget'],
    ])
    expect(validator.validateNodeRules()).toEqual(issues)
    connections.splice(0, connections.length, { id: 'valid', sourceId: 's', targetId: 'e' })
    expect(validator.validateNodeRules()).toEqual([])
  })
})
