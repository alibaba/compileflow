import { describe, expect, it } from 'vitest'

import type { BaseConnection } from '@/shared/processes/types/graphTypes'
import { createConnectionRouteFixture } from '@/test/connectionRouteFixture'

import { createWaypointInsertion } from '../connectionWaypoints'

function routeFixture(length = 480, waypoints: NonNullable<BaseConnection['waypoints']> = []) {
  const connection: BaseConnection = {
    id: 'route',
    sourceId: 'source',
    targetId: 'target',
    waypoints: waypoints.length ? waypoints : undefined,
  }
  return { connection, ...createConnectionRouteFixture(connection, length) }
}

describe('createWaypointInsertion', () => {
  it('places a point on the rendered route rather than the endpoints rectangle center', () => {
    const { connection, edge, graph } = routeFixture()
    expect(createWaypointInsertion(graph, connection)).toEqual([{ x: 80, y: 160 }])
    expect(connection.waypoints).toBeUndefined()
    expect(edge.getVertices()).toEqual([])
  })

  it('inserts into the longest available interval in connection order', () => {
    const { connection, edge, graph } = routeFixture(480, [{ x: 0, y: 160 }])
    expect(createWaypointInsertion(graph, connection)).toEqual([
      { x: 0, y: 160 },
      { x: 160, y: 160 },
    ])
    expect(edge.getVertices()).toEqual([{ x: 0, y: 160 }])
  })

  it('keeps repeated additions separate and uses the current canonical vertices', () => {
    const { connection, edge, graph } = routeFixture()
    for (let index = 0; index < 8; index += 1) {
      const next = createWaypointInsertion(graph, connection)
      expect(next).not.toBeNull()
      expect(next).toHaveLength(index + 1)
      connection.waypoints = next!
      edge.setVertices(next!)
    }
    const points = connection.waypoints!
    for (let index = 0; index < points.length; index += 1) {
      for (const other of points.slice(index + 1)) {
        expect(
          Math.hypot(points[index].x - other.x, points[index].y - other.y)
        ).toBeGreaterThanOrEqual(10)
      }
    }
  })

  it('uses the point supplied by a curved edge view', () => {
    const { connection, view, graph } = routeFixture()
    view.getPointAtLength = (position: number) => {
      if (position === 0) return { x: 0, y: 0 }
      if (position === 480) return { x: 300, y: 0 }
      return { x: 150, y: 180 }
    }
    expect(createWaypointInsertion(graph, connection)).toEqual([{ x: 150, y: 180 }])
  })

  it('rejects a preview that no longer matches the document geometry', () => {
    const { connection, edge, graph } = routeFixture()
    edge.setVertices([{ x: 20, y: 40 }])
    expect(createWaypointInsertion(graph, connection)).toBeNull()
    expect(connection.waypoints).toBeUndefined()
    expect(edge.getVertices()).toEqual([{ x: 20, y: 40 }])
  })

  it('rejects a reconnected or replaced edge view', () => {
    const { connection, edge, view, graph } = routeFixture()
    edge.setTarget({ cell: 'another-target' })
    expect(createWaypointInsertion(graph, connection)).toBeNull()
    edge.setTarget({ cell: connection.targetId })
    view.cell = { ...edge }
    expect(createWaypointInsertion(graph, connection)).toBeNull()
  })

  it.each([0, 8])('does not add a point to a route with no usable interval: %s', (length) => {
    const { connection, graph } = routeFixture(length)
    expect(createWaypointInsertion(graph, connection)).toBeNull()
  })
})
