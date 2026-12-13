import type { Edge, EdgeView, Graph } from '@antv/x6'

import type { BaseConnection } from '@/shared/processes/types/graphTypes'

type Waypoints = NonNullable<BaseConnection['waypoints']>
const MIN_POINT_DISTANCE = 10

function matchesConnection(edge: Edge, connection: BaseConnection): boolean {
  if (
    edge.getSourceCellId() !== connection.sourceId ||
    edge.getTargetCellId() !== connection.targetId ||
    (connection.sourcePort !== undefined && edge.getSourcePortId() !== connection.sourcePort) ||
    (connection.targetPort !== undefined && edge.getTargetPortId() !== connection.targetPort)
  )
    return false

  const vertices = connection.waypoints ?? []
  const rendered = edge.getVertices()
  return (
    rendered.length === vertices.length &&
    rendered.every((point, index) => point.x === vertices[index].x && point.y === vertices[index].y)
  )
}

function routeIntervals(view: EdgeView, vertices: Waypoints) {
  const length = view.getConnectionLength()
  if (!Number.isFinite(length) || length < MIN_POINT_DISTANCE * 2) return []

  const positions = [0, length]
  for (const point of vertices) {
    const position = view.getClosestPointLength(point)
    if (position === null || !Number.isFinite(position)) return []
    positions.push(position)
  }
  positions.sort((a, b) => a - b)
  return positions
    .slice(1)
    .map((end, index) => ({ start: positions[index], end }))
    .filter(({ start, end }) => end - start >= MIN_POINT_DISTANCE * 2)
    .sort((a, b) => b.end - b.start - (a.end - a.start))
}

function insertOnRoute(view: EdgeView, vertices: Waypoints): Waypoints | null {
  const sourcePoint = view.getPointAtLength(0)
  const targetPoint = view.getPointAtLength(view.getConnectionLength())
  if (!sourcePoint || !targetPoint) return null
  const occupied = [...vertices, sourcePoint, targetPoint]

  for (const { start, end } of routeIntervals(view, vertices)) {
    const point = view.getPointAtLength((start + end) / 2)
    if (
      !point ||
      !Number.isFinite(point.x) ||
      !Number.isFinite(point.y) ||
      occupied.some(
        (existing) => Math.hypot(existing.x - point.x, existing.y - point.y) < MIN_POINT_DISTANCE
      )
    )
      continue

    const index = view.getVertexIndex(point.x, point.y)
    if (!Number.isInteger(index) || index < 0 || index > vertices.length) return null
    const next = vertices.map(({ x, y }) => ({ x, y }))
    next.splice(index, 0, { x: point.x, y: point.y })
    return next
  }

  return null
}

/** Insert a point on the rendered route without mutating the graph or document. */
export function createWaypointInsertion(
  graph: Graph,
  connection: BaseConnection
): Waypoints | null {
  const edge = graph.getCellById(connection.id)
  if (!edge?.isEdge() || !matchesConnection(edge, connection)) return null
  const view = graph.findViewByCell(edge)
  if (!view?.isEdgeView() || view.cell !== edge) return null
  return insertOnRoute(view, connection.waypoints ?? [])
}
