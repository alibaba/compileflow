import type { Graph } from '@antv/x6'
import { useEffect, useState } from 'react'

interface GraphStatus {
  zoom: number
  nodeCount: number
  edgeCount: number
}

const EMPTY_STATUS: GraphStatus = { zoom: 1, nodeCount: 0, edgeCount: 0 }
const STRUCTURE_EVENTS = ['node:added', 'node:removed', 'edge:added', 'edge:removed'] as const

function readCounts(graph: Graph) {
  return { nodeCount: graph.getNodes().length, edgeCount: graph.getEdges().length }
}

export function useGraphStatus(graph: Graph | null): GraphStatus {
  const [snapshot, setSnapshot] = useState<{ graph: Graph; status: GraphStatus } | null>(null)

  useEffect(() => {
    if (!graph) {
      setSnapshot(null)
      return
    }

    let status: GraphStatus = { zoom: graph.zoom(), ...readCounts(graph) }
    setSnapshot({ graph, status })
    let countsDirty = false
    let zoomDirty = false
    let frame: number | null = null

    const flush = () => {
      frame = null
      const next = {
        zoom: zoomDirty ? graph.zoom() : status.zoom,
        ...(countsDirty
          ? readCounts(graph)
          : { nodeCount: status.nodeCount, edgeCount: status.edgeCount }),
      }
      countsDirty = false
      zoomDirty = false
      if (
        next.zoom === status.zoom &&
        next.nodeCount === status.nodeCount &&
        next.edgeCount === status.edgeCount
      )
        return
      status = next
      setSnapshot({ graph, status })
    }
    const schedule = () => {
      if (frame === null) frame = requestAnimationFrame(flush)
    }
    const onStructure = () => {
      countsDirty = true
      schedule()
    }
    const onScale = () => {
      zoomDirty = true
      schedule()
    }

    // A reconciliation can emit hundreds of events before the next paint.
    // Read the final graph once; camera-only changes never enumerate cells.
    for (const event of STRUCTURE_EVENTS) graph.on(event, onStructure)
    graph.on('scale', onScale)
    return () => {
      for (const event of STRUCTURE_EVENTS) graph.off(event, onStructure)
      graph.off('scale', onScale)
      if (frame !== null) cancelAnimationFrame(frame)
    }
  }, [graph])

  // Never show the previous document's counts while its replacement initializes.
  return graph && snapshot?.graph === graph ? snapshot.status : EMPTY_STATUS
}
