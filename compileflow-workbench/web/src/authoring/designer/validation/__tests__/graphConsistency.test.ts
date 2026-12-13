import { describe, expect, it } from 'vitest'

import type { UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'
import type { TbbpmConnection, TbbpmNode } from '@/shared/processes/types/tbbpm'

import { validateProcessTopology } from '../ProcessTopologyValidator'
import { TbbpmValidator } from '../TbbpmValidator'

function flow(type: 'BPMN' | 'TBBPM'): UnifiedProcessDefinition {
  const common = {
    id: 'graph.consistency',
    code: 'graph.consistency',
    name: 'Graph consistency',
    connections: [{ id: 'valid', sourceId: 'start', targetId: 'end' }],
  }
  return type === 'BPMN'
    ? {
        ...common,
        type,
        nodes: [
          { id: 'start', type: 'bpmn:StartEvent', position: { x: 0, y: 0 }, properties: {} },
          { id: 'end', type: 'bpmn:EndEvent', position: { x: 100, y: 0 }, properties: {} },
        ],
      }
    : {
        ...common,
        type,
        nodes: [
          { id: 'start', type: 'start', position: { x: 0, y: 0 }, properties: {} },
          { id: 'end', type: 'end', position: { x: 100, y: 0 }, properties: {} },
        ],
      }
}

describe.each(['BPMN', 'TBBPM'] as const)('%s topology preserves invalid edge evidence', (type) => {
  it.each([
    { sourceId: 'start', targetId: 'absent' },
    { sourceId: 'absent', targetId: 'end' },
    { sourceId: 'missingSource', targetId: 'missingTarget' },
  ])('reports a dangling edge before container filtering: %j', (endpoints) => {
    const definition = flow(type)
    definition.connections.push({ id: 'dangling', ...endpoints })
    const authored = structuredClone(definition)

    const result = validateProcessTopology(definition)

    expect(result.valid).toBe(false)
    expect(result.issues.filter((issue) => issue.type === 'orphan-edge')).toEqual([
      expect.objectContaining({ nodeIds: [], connectionIds: ['dangling'], params: { count: 1 } }),
    ])
    expect(definition).toEqual(authored)
  })
})

it('reports a nested dangling edge exactly once while keeping valid scope boundaries', () => {
  const definition = flow('TBBPM')
  if (definition.type !== 'TBBPM') throw new Error('Expected TBBPM')
  definition.nodes.push(
    { id: 'scope', type: 'subBpm', position: { x: 50, y: 0 }, properties: {} },
    {
      id: 'innerStart',
      type: 'start',
      parentId: 'scope',
      position: { x: 0, y: 0 },
      properties: {},
    },
    { id: 'innerEnd', type: 'end', parentId: 'scope', position: { x: 10, y: 0 }, properties: {} }
  )
  definition.connections = [
    { id: 'enter', sourceId: 'start', targetId: 'scope' },
    { id: 'leave', sourceId: 'scope', targetId: 'end' },
    { id: 'inner', sourceId: 'innerStart', targetId: 'innerEnd' },
    { id: 'dangling', sourceId: 'innerStart', targetId: 'missing' },
  ]

  const result = validateProcessTopology(definition)

  expect(result.valid).toBe(false)
  expect(result.issues).toEqual([
    expect.objectContaining({ type: 'orphan-edge', connectionIds: ['dangling'] }),
  ])
})

it('keeps transitions attached to design-only notes invalid', () => {
  const definition = flow('TBBPM')
  if (definition.type !== 'TBBPM') throw new Error('Expected TBBPM')
  definition.nodes.push({ id: 'note', type: 'note', position: { x: 0, y: 0 }, properties: {} })
  definition.connections.push({ id: 'fromNote', sourceId: 'note', targetId: 'end' })

  expect(validateProcessTopology(definition)).toMatchObject({
    valid: false,
    issues: [expect.objectContaining({ type: 'orphan-edge', connectionIds: ['fromNote'] })],
  })
})

describe('repeated TBBPM validation observes current node identities', () => {
  it('recognizes an added endpoint and detects its subsequent removal', () => {
    const nodes: TbbpmNode[] = [
      { id: 'start', type: 'start', position: { x: 0, y: 0 }, properties: {} },
    ]
    const connections: TbbpmConnection[] = [{ id: 'edge', sourceId: 'start', targetId: 'end' }]
    const validator = new TbbpmValidator(nodes, connections)
    expect(validator.validateNodeRules().map((issue) => issue.code)).toContain('conn.missingTarget')

    nodes.push({ id: 'end', type: 'end', position: { x: 100, y: 0 }, properties: {} })
    expect(validator.validateNodeRules()).toEqual([])

    nodes.pop()
    expect(validator.validateNodeRules().map((issue) => issue.code)).toContain('conn.missingTarget')
  })

  it('does not retain the endpoint identity after a node is replaced', () => {
    const definition = flow('TBBPM')
    if (definition.type !== 'TBBPM') throw new Error('Expected TBBPM')
    const validator = new TbbpmValidator(definition.nodes, definition.connections)
    expect(validator.validateNodeRules()).toEqual([])

    definition.nodes[1] = { ...definition.nodes[1], id: 'replacement' }

    expect(validator.validateNodeRules().map((issue) => issue.code)).toContain('conn.missingTarget')
    definition.connections[0].targetId = 'replacement'
    expect(validator.validateNodeRules()).toEqual([])
  })
})
