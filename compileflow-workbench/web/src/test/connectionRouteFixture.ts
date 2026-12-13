import type { Graph } from '@antv/x6'

import type { BaseConnection } from '@/shared/processes/types/graphTypes'

type Waypoints = NonNullable<BaseConnection['waypoints']>

/** A controlled EdgeView contract; production browser tests cover X6 rendering. */
export function createConnectionRouteFixture(connection: BaseConnection, length = 480) {
  let vertices = (connection.waypoints ?? []).map((point) => ({ ...point }))
  const { sourceId, sourcePort, targetPort } = connection
  let targetId = connection.targetId
  const pointLength = ({ x, y }: Waypoints[number]) => (x === 0 ? y : 160 + x)
  const edge = {
    id: connection.id,
    isEdge: () => true,
    getSourceCellId: () => sourceId,
    getTargetCellId: () => targetId,
    getSourcePortId: () => sourcePort,
    getTargetPortId: () => targetPort,
    getVertices: () => vertices,
    setVertices: (next: Waypoints) => {
      vertices = next.map((point) => ({ ...point }))
    },
    setTarget: ({ cell }: { cell: string }) => {
      targetId = cell
    },
  }
  const view = {
    cell: edge,
    isEdgeView: () => true,
    getConnectionLength: () => length,
    getPointAtLength: (position: number) =>
      position <= 160 ? { x: 0, y: position } : { x: position - 160, y: 160 },
    getClosestPointLength: pointLength,
    getVertexIndex: (x: number, y: number) => {
      const position = pointLength({ x, y })
      const index = vertices.findIndex((point) => pointLength(point) > position)
      return index < 0 ? vertices.length : index
    },
  }
  const graph = {
    getCellById: (id: string) => (id === edge.id ? edge : null),
    findViewByCell: (cell: typeof edge) => (cell === edge ? view : null),
  } as unknown as Graph
  return { edge, view, graph }
}
