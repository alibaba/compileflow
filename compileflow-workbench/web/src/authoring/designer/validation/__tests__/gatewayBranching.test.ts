import { describe, expect, test } from 'vitest'

import type { BpmnNode, UnifiedProcessDefinition } from '@/shared/processes/types/flowDefinition'
import type { TbbpmConnection, TbbpmNode } from '@/shared/processes/types/tbbpm'

import { BpmnValidator } from '../BpmnValidator'
import { validateDesignerProcess } from '../designerProcessValidation'
import { validateProcessTopology, ValidationLevel } from '../ProcessTopologyValidator'
import { TbbpmValidator } from '../TbbpmValidator'

type Gateway = 'exclusive' | 'parallel' | 'inclusive'
type Format = 'TBBPM' | 'BPMN'

const gatewayTypes = {
  exclusive: 'bpmn:ExclusiveGateway',
  parallel: 'bpmn:ParallelGateway',
  inclusive: 'bpmn:InclusiveGateway',
} as const

function gatewayIssues(
  format: Format,
  gateway: Gateway,
  incoming: number,
  outgoing: number,
  conditions: string[] = []
) {
  const nodes: TbbpmNode[] = [
    { id: 'route', type: gateway, position: { x: 0, y: 0 }, properties: {} },
    ...Array.from({ length: incoming }, (_, index): TbbpmNode => ({
      id: `source-${index}`,
      type: 'start',
      position: { x: 0, y: 0 },
      properties: {},
    })),
    ...Array.from({ length: outgoing }, (_, index): TbbpmNode => ({
      id: `target-${index}`,
      type: 'end',
      position: { x: 0, y: 0 },
      properties: {},
    })),
  ]
  const connections: TbbpmConnection[] = [
    ...Array.from({ length: incoming }, (_, index) => ({
      id: `in-${index}`,
      sourceId: `source-${index}`,
      targetId: 'route',
    })),
    ...Array.from({ length: outgoing }, (_, index) => ({
      id: `out-${index}`,
      sourceId: 'route',
      targetId: `target-${index}`,
      condition: conditions[index],
    })),
  ]
  if (format === 'TBBPM') {
    return new TbbpmValidator(nodes, connections)
      .validateNodeRules()
      .filter((issue) => issue.elementId === 'route')
      .map((issue) => issue.code)
  }
  const bpmnNodes: BpmnNode[] = nodes.map((node) => ({
    ...node,
    type:
      node.id === 'route'
        ? gatewayTypes[gateway]
        : node.type === 'start'
          ? 'bpmn:StartEvent'
          : 'bpmn:EndEvent',
    properties:
      node.id === 'route' && outgoing > 1 && gateway !== 'parallel'
        ? { default: `out-${outgoing - 1}` }
        : {},
  }))
  return new BpmnValidator(bpmnNodes, connections)
    .validateNodeRules()
    .filter((issue) => issue.elementId === 'route')
    .map((issue) => issue.code)
}

describe.each<Format>(['TBBPM', 'BPMN'])('%s gateway branching', (format) => {
  const prefix = format === 'BPMN' ? 'bpmn.' : ''

  test.each([
    [0, 2, false],
    [1, 0, false],
    [1, 1, false],
    [1, 2, true],
    [2, 0, false],
    [2, 1, true],
    [2, 2, true],
    [3, 2, true],
  ] as const)(
    'exclusive gateway with %i incoming and %i outgoing has valid shape: %s',
    (incoming, outgoing, valid) => {
      expect(
        gatewayIssues(format, 'exclusive', incoming, outgoing).includes(
          `${prefix}gateway.invalidShape`
        )
      ).toBe(!valid)
    }
  )

  test.each<Gateway>(['parallel', 'inclusive'])('keeps mixed %s gateways invalid', (gateway) => {
    expect(gatewayIssues(format, gateway, 2, 2)).toContain(`${prefix}gateway.invalidShape`)
  })

  test('still validates duplicate conditions on mixed exclusive gateways', () => {
    expect(gatewayIssues(format, 'exclusive', 2, 3, ['enabled', 'enabled'])).toContain(
      format === 'BPMN' ? 'bpmn.gateway.duplicateCondition' : 'exclusive.duplicateCondition'
    )
  })

  test('still rejects conditions on an exclusive join exit', () => {
    expect(gatewayIssues(format, 'exclusive', 2, 1, ['enabled'])).toContain(
      `${prefix}gateway.joinConditionUnsupported`
    )
  })

  test('accepts sequential exclusive decisions with mixed routing and shared activities', () => {
    const tbbpmNodes: TbbpmNode[] = [
      { id: 'start', type: 'start', position: { x: 0, y: 0 }, properties: {} },
      { id: 'first', type: 'exclusive', position: { x: 0, y: 0 }, properties: {} },
      { id: 'mixed', type: 'exclusive', position: { x: 0, y: 0 }, properties: {} },
      ...['left', 'right', 'positive', 'negative', 'shared'].map((id): TbbpmNode => ({
        id,
        type: 'autoTask',
        position: { x: 0, y: 0 },
        properties: {
          action: { actionType: 'class', className: 'example.Action', method: 'run' },
        },
      })),
      { id: 'end', type: 'end', position: { x: 0, y: 0 }, properties: {} },
    ]
    const connections: TbbpmConnection[] = [
      { id: 'begin', sourceId: 'start', targetId: 'first' },
      { id: 'firstCondition', sourceId: 'first', targetId: 'left', condition: 'enabled' },
      { id: 'firstDefault', sourceId: 'first', targetId: 'right' },
      { id: 'fromLeft', sourceId: 'left', targetId: 'mixed' },
      { id: 'fromRight', sourceId: 'right', targetId: 'mixed' },
      { id: 'mixedCondition', sourceId: 'mixed', targetId: 'positive', condition: 'accepted' },
      { id: 'mixedDefault', sourceId: 'mixed', targetId: 'negative' },
      { id: 'positiveResult', sourceId: 'positive', targetId: 'shared' },
      { id: 'negativeResult', sourceId: 'negative', targetId: 'shared' },
      { id: 'finish', sourceId: 'shared', targetId: 'end' },
    ]
    const bpmnNodes: BpmnNode[] = tbbpmNodes.map((node) => ({
      ...node,
      type:
        node.type === 'start'
          ? 'bpmn:StartEvent'
          : node.type === 'end'
            ? 'bpmn:EndEvent'
            : node.type === 'exclusive'
              ? 'bpmn:ExclusiveGateway'
              : 'bpmn:ServiceTask',
      properties:
        node.type === 'exclusive'
          ? { default: node.id === 'first' ? 'firstDefault' : 'mixedDefault' }
          : node.type === 'autoTask'
            ? { action: node.properties.action }
            : {},
    }))
    const common = {
      id: 'mixed-xor',
      code: 'mixed-xor',
      name: 'Mixed exclusive routing',
      connections,
    }
    const definition: UnifiedProcessDefinition =
      format === 'TBBPM'
        ? { ...common, type: 'TBBPM', nodes: tbbpmNodes }
        : { ...common, type: 'BPMN', nodes: bpmnNodes }
    const rules =
      format === 'TBBPM'
        ? new TbbpmValidator(tbbpmNodes, connections).validateNodeRules()
        : new BpmnValidator(bpmnNodes, connections).validateNodeRules()
    expect(rules.filter((issue) => issue.severity === 'error')).toEqual([])
    expect(
      validateProcessTopology(definition).issues.filter(
        (issue) => issue.level === ValidationLevel.ERROR
      )
    ).toEqual([])
  })
})

type DefinitionFor<F extends Format> = Extract<UnifiedProcessDefinition, { type: F }>

function conditionalParallelDefinition<FormatType extends Format>(
  format: FormatType,
  mergeAlternatives = false
): DefinitionFor<FormatType> {
  const nodes: TbbpmNode[] = [
    { id: 'start', type: 'start', position: { x: 0, y: 0 }, properties: {} },
    { id: 'fork', type: 'parallel', position: { x: 0, y: 0 }, properties: {} },
    { id: 'choose', type: 'exclusive', position: { x: 0, y: 0 }, properties: {} },
    ...['left', 'right'].map((id): TbbpmNode => ({
      id,
      type: 'autoTask',
      position: { x: 0, y: 0 },
      properties: {
        action: { actionType: 'class', className: 'example.Action', method: 'run' },
      },
    })),
    { id: 'join', type: 'parallel', position: { x: 0, y: 0 }, properties: {} },
    { id: 'end', type: 'end', position: { x: 0, y: 0 }, properties: {} },
  ]
  if (mergeAlternatives) {
    nodes.push({ id: 'merge', type: 'exclusive', position: { x: 0, y: 0 }, properties: {} })
  }
  const branchExit = mergeAlternatives ? 'merge' : 'join'
  const connections: TbbpmConnection[] = [
    { id: 'begin', sourceId: 'start', targetId: 'fork' },
    { id: 'forkLeft', sourceId: 'fork', targetId: 'choose' },
    { id: 'forkRight', sourceId: 'fork', targetId: 'right' },
    { id: 'selected', sourceId: 'choose', targetId: branchExit, condition: 'ready' },
    { id: 'fallback', sourceId: 'choose', targetId: 'left' },
    { id: 'leftDone', sourceId: 'left', targetId: branchExit },
    { id: 'rightDone', sourceId: 'right', targetId: 'join' },
    { id: 'finish', sourceId: 'join', targetId: 'end' },
  ]
  if (mergeAlternatives) {
    connections.push({ id: 'mergeDone', sourceId: 'merge', targetId: 'join' })
  }
  const common = {
    id: 'conditional-parallel',
    code: 'conditional-parallel',
    name: 'Parallel',
    connections,
  }
  if (format === 'TBBPM') return { ...common, type: 'TBBPM', nodes } as DefinitionFor<FormatType>
  const bpmnNodes: BpmnNode[] = nodes.map((node) => ({
    ...node,
    type:
      node.type === 'start'
        ? 'bpmn:StartEvent'
        : node.type === 'end'
          ? 'bpmn:EndEvent'
          : node.type === 'parallel'
            ? 'bpmn:ParallelGateway'
            : node.type === 'exclusive'
              ? 'bpmn:ExclusiveGateway'
              : 'bpmn:ServiceTask',
    properties:
      node.id === 'choose'
        ? { default: 'fallback' }
        : node.type === 'autoTask'
          ? { action: node.properties.action }
          : {},
  }))
  return { ...common, type: 'BPMN', nodes: bpmnNodes } as DefinitionFor<FormatType>
}

describe.each<Format>(['TBBPM', 'BPMN'])('%s parallel convergence semantics', (format) => {
  test('validates an incoming condition at its exclusive source', () => {
    const definition = conditionalParallelDefinition(format)
    const rules =
      definition.type === 'BPMN'
        ? new BpmnValidator(definition.nodes, definition.connections).validateNodeRules()
        : new TbbpmValidator(definition.nodes, definition.connections).validateNodeRules()
    expect(rules.filter((issue) => issue.severity === 'error')).toEqual([])
  })

  test('distinguishes logical branch completion from BPMN incoming-flow tokens', () => {
    const result = validateDesignerProcess(conditionalParallelDefinition(format))
    if (format === 'BPMN') {
      expect(result.issues).toContainEqual(
        expect.objectContaining({
          level: ValidationLevel.ERROR,
          code: 'bpmn.gateway.parallelJoinBranchMismatch',
          nodeIds: ['fork', 'join'],
        })
      )
    } else {
      expect(result.issues.filter((issue) => issue.level === ValidationLevel.ERROR)).toEqual([])
    }
  })

  test('accepts exclusive alternatives merged before the parallel join', () => {
    expect(validateDesignerProcess(conditionalParallelDefinition(format, true)).valid).toBe(true)
  })
})

describe('BPMN parallel incoming-flow identity', () => {
  test('accepts multiple distinct empty branches directly from the fork to its join', () => {
    const definition = conditionalParallelDefinition('BPMN', true)
    const retained = new Set(['start', 'fork', 'right', 'join', 'end'])
    definition.nodes = definition.nodes.filter((node) => retained.has(node.id))
    definition.connections = [
      ...definition.connections.filter(
        (connection) => retained.has(connection.sourceId) && retained.has(connection.targetId)
      ),
      { id: 'emptyOne', sourceId: 'fork', targetId: 'join' },
      { id: 'emptyTwo', sourceId: 'fork', targetId: 'join' },
    ]
    expect(validateDesignerProcess(definition).valid).toBe(true)
  })

  test('rejects shared nonempty branches even when fork and join edge counts match', () => {
    const definition = conditionalParallelDefinition('BPMN')
    definition.connections.push({ id: 'duplicateBranch', sourceId: 'fork', targetId: 'choose' })
    expect(validateProcessTopology(definition).issues).toContainEqual(
      expect.objectContaining({ code: 'bpmn.gateway.parallelJoinBranchMismatch' })
    )
  })

  test('does not apply parallel incoming-token rules to inclusive convergence', () => {
    const definition = conditionalParallelDefinition('BPMN')
    for (const node of definition.nodes) {
      if (node.id === 'fork' || node.id === 'join') node.type = 'bpmn:InclusiveGateway'
    }
    expect(validateProcessTopology(definition).valid).toBe(true)
  })

  test('does not treat an end event as a parallel join', () => {
    const definition = conditionalParallelDefinition('BPMN')
    definition.nodes = definition.nodes.filter((node) => node.id !== 'join')
    definition.connections = definition.connections
      .filter((connection) => connection.sourceId !== 'join')
      .map((connection) => ({
        ...connection,
        targetId: connection.targetId === 'join' ? 'end' : connection.targetId,
      }))
    expect(validateDesignerProcess(definition).valid).toBe(true)
  })
})
