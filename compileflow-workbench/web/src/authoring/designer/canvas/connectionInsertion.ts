import { BPMN_NODE_SIZES } from '@/shared/processes/types/bpmnNodeTypes'
import type {
  ProcessConnection,
  ProcessNode,
  UnifiedProcessDefinition,
} from '@/shared/processes/types/flowDefinition'
import { TBBPM_NODE_SIZES } from '@/shared/processes/types/tbbpm'
import { isBpmnNode, isTbbpmNode } from '@/shared/processes/types/typeGuards'

import { canConnectNodes } from './connectionRules'

const INSERTABLE = {
  TBBPM: ['autoTask', 'scriptTask', 'waitTask', 'timerTask'],
  BPMN: ['bpmn:ServiceTask', 'bpmn:ScriptTask', 'bpmn:ReceiveTask'],
} as const

export type InsertableNodeType = (typeof INSERTABLE)[keyof typeof INSERTABLE][number]
type Point = { x: number; y: number }
type Size = { width: number; height: number }
type Box = Point & Size

export interface ConnectionInsertion {
  connectionId: string
  nodeId: string
  outgoingId: string
  type: InsertableNodeType
  name: string
}
export type InsertionBlockReason = 'unavailable' | 'structured' | 'opaqueGeometry'
export function insertableTypes(
  model: UnifiedProcessDefinition['type']
): readonly InsertableNodeType[] {
  return INSERTABLE[model]
}

const STRUCTURAL_ENDPOINTS = new Set([
  'parallel',
  'inclusive',
  'break',
  'continue',
  'while',
  'foreach',
  'subBpm',
  'note',
  'bpmn:ParallelGateway',
  'bpmn:InclusiveGateway',
  'bpmn:SubProcess',
])

/**
 * Subdivision is deliberately conservative at structural fan-out/join boundaries.
 * Do not infer the engine's implicit join or reinterpret opaque path data.
 */
export function insertionBlockReason(
  process: UnifiedProcessDefinition,
  connectionId: string
): InsertionBlockReason | null {
  const edge = process.connections.find((item) => item.id === connectionId)
  if (!edge || !canConnectNodes(process, edge.sourceId, edge.targetId, edge.id))
    return 'unavailable'
  const source = process.nodes.find((node) => node.id === edge.sourceId)!
  const target = process.nodes.find((node) => node.id === edge.targetId)!
  if (
    STRUCTURAL_ENDPOINTS.has(source.type) ||
    STRUCTURAL_ENDPOINTS.has(target.type) ||
    process.connections.filter((item) => item.targetId === target.id).length !== 1
  )
    return 'structured'
  if ('g' in edge && edge.g !== undefined && (typeof edge.g !== 'string' || edge.g.trim() !== ''))
    return 'opaqueGeometry'
  if (source.parentId && !process.nodes.some((node) => node.id === source.parentId))
    return 'unavailable'
  return null
}

function sizeOf(node: ProcessNode): Size {
  return node.size ?? (isBpmnNode(node) ? BPMN_NODE_SIZES[node.type] : TBBPM_NODE_SIZES[node.type])
}
function boxOf(node: ProcessNode): Box {
  return { ...node.position, ...sizeOf(node) }
}
function center(box: Box): Point {
  return { x: box.x + box.width / 2, y: box.y + box.height / 2 }
}
function endpoint(box: Box, port: string | undefined): Point {
  const { x, y } = center(box)
  switch (port) {
    case 'left':
      return { x: box.x, y }
    case 'right':
      return { x: box.x + box.width, y }
    case 'top':
      return { x, y: box.y }
    case 'bottom':
      return { x, y: box.y + box.height }
    default:
      return { x, y }
  }
}

function routeMidpoint(points: readonly Point[]) {
  const lengths = points
    .slice(1)
    .map((point, i) => Math.hypot(point.x - points[i].x, point.y - points[i].y))
  let remaining = lengths.reduce((sum, length) => sum + length, 0) / 2
  for (let i = 0; i < lengths.length; i++) {
    if (remaining <= lengths[i] || i === lengths.length - 1) {
      const ratio = lengths[i] > 0 ? Math.min(1, remaining / lengths[i]) : 0
      const a = points[i],
        b = points[i + 1]
      return { point: { x: a.x + (b.x - a.x) * ratio, y: a.y + (b.y - a.y) * ratio }, split: i }
    }
    remaining -= lengths[i]
  }
  return { point: points[0], split: 0 }
}

function intersects(a: Box, b: Box, padding = 12) {
  return (
    a.x < b.x + b.width + padding &&
    a.x + a.width + padding > b.x &&
    a.y < b.y + b.height + padding &&
    a.y + a.height + padding > b.y
  )
}

/** Preserve every existing node position; search a bounded neighborhood around the chosen edge. */
function insertionPosition(
  process: UnifiedProcessDefinition,
  source: ProcessNode,
  midpoint: Point,
  size: Size
): Point | null {
  const peers = process.nodes.filter((node) => node.parentId === source.parentId).map(boxOf)
  const base = {
    x: Math.round(midpoint.x - size.width / 2),
    y: Math.round(midpoint.y - size.height / 2),
  }
  for (let ring = 0; ring <= 4; ring++) {
    for (let y = -ring; y <= ring; y++) {
      for (let x = -ring; x <= ring; x++) {
        if (ring > 0 && Math.abs(x) !== ring && Math.abs(y) !== ring) continue
        const candidate = { x: base.x + x * (size.width + 24), y: base.y + y * (size.height + 24) }
        if (!peers.some((peer) => intersects({ ...candidate, ...size }, peer))) return candidate
      }
    }
  }
  return null
}

function geometry(
  process: UnifiedProcessDefinition,
  edge: ProcessConnection,
  source: ProcessNode,
  target: ProcessNode,
  size: Size
) {
  const bends = edge.waypoints ?? []
  if (bends.length > 2000) return null
  const points = [
    endpoint(boxOf(source), edge.sourcePort),
    ...bends,
    endpoint(boxOf(target), edge.targetPort),
  ]
  if (points.some((point) => !Number.isFinite(point.x) || !Number.isFinite(point.y))) return null
  const { point, split } = routeMidpoint(points)
  const position = insertionPosition(process, source, point, size)
  if (!position) return null
  const before = bends.slice(0, split),
    after = bends.slice(split)
  return {
    position,
    before: before.length ? before : undefined,
    after: after.length ? after : undefined,
  }
}

function newIdsAvailable(process: UnifiedProcessDefinition, input: ConnectionInsertion): boolean {
  const ids = new Set(
    [...process.nodes, ...process.connections, ...(process.messages ?? [])].map((item) => item.id)
  )
  return Boolean(
    input.nodeId.trim() &&
    input.outgoingId.trim() &&
    input.nodeId !== input.outgoingId &&
    !ids.has(input.nodeId) &&
    !ids.has(input.outgoingId)
  )
}

/**
 * A graph edit, not an executable shortcut. Keep the incoming edge identity,
 * label, condition and order; BPMN default references remain intact.
 */
export function planConnectionInsertion(
  process: UnifiedProcessDefinition,
  input: ConnectionInsertion
) {
  if (
    insertionBlockReason(process, input.connectionId) ||
    !insertableTypes(process.type).includes(input.type) ||
    !newIdsAvailable(process, input)
  )
    return null
  const edge = process.connections.find((item) => item.id === input.connectionId)!
  const source = process.nodes.find((item) => item.id === edge.sourceId)!
  const target = process.nodes.find((item) => item.id === edge.targetId)!
  const type = input.type
  const size = type.startsWith('bpmn:')
    ? BPMN_NODE_SIZES[type as keyof typeof BPMN_NODE_SIZES]
    : TBBPM_NODE_SIZES[type as keyof typeof TBBPM_NODE_SIZES]
  const placement = geometry(process, edge, source, target, size)
  if (!placement) return null
  const node = {
    id: input.nodeId,
    type,
    name: input.name,
    parentId: source.parentId,
    position: placement.position,
    size: { ...size },
    properties: {},
  }
  if (process.type === 'BPMN' ? !isBpmnNode(node) : !isTbbpmNode(node)) return null
  const incoming = {
    ...edge,
    targetId: node.id,
    targetPort: undefined,
    waypoints: placement.before,
  }
  const outgoing = {
    id: input.outgoingId,
    sourceId: node.id,
    targetId: target.id,
    targetPort: edge.targetPort,
    waypoints: placement.after,
  }
  return { node, incoming, outgoing }
}
