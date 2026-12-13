import type { ProcessConnection, ProcessNode } from '@/shared/processes/types/flowDefinition'

export interface ConnectionGraph {
  type: 'BPMN' | 'TBBPM'
  nodes: ProcessNode[]
  connections: ProcessConnection[]
}

export function canStartConnection(graph: ConnectionGraph, node: ProcessNode): boolean {
  if (graph.type === 'BPMN') return node.type !== 'bpmn:EndEvent'
  if (node.type === 'break' || node.type === 'continue') {
    const condition = node.properties.condition
    return typeof condition === 'string' && condition.trim().length > 0
  }
  return node.type !== 'end' && node.type !== 'note'
}

export function canEndConnection(graph: ConnectionGraph, node: ProcessNode): boolean {
  return graph.type === 'BPMN'
    ? node.type !== 'bpmn:StartEvent'
    : !['start', 'note'].includes(node.type)
}

export function canConnectNodes(
  graph: ConnectionGraph,
  sourceId: string | undefined,
  targetId: string | undefined,
  editedConnectionId?: string
): boolean {
  const source = graph.nodes.find((node) => node.id === sourceId)
  const target = graph.nodes.find((node) => node.id === targetId)
  if (!source || !target || source.id === target.id) return false
  if (!canStartConnection(graph, source) || !canEndConnection(graph, target)) return false
  if (source.parentId !== target.parentId) return false
  return !(
    graph.type === 'BPMN' &&
    graph.connections.some(
      (connection) =>
        connection.id !== editedConnectionId &&
        connection.sourceId === source.id &&
        connection.targetId === target.id
    )
  )
}
