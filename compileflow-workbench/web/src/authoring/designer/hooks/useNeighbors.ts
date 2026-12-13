import { useMemo } from 'react'

import { useAppSelector } from '@/app/hooks'
import type { ProcessConnection, ProcessNode } from '@/shared/processes/types/flowDefinition'

import { selectCurrentProcess } from '../store/editorSlice'

export type Hop = { edge: ProcessConnection; node: ProcessNode }

// Keep parallel edges distinct, even when both resolve to the same node.
export function useNeighbors() {
  const process = useAppSelector(selectCurrentProcess)
  const selectedNodeId = useAppSelector((state) => state.ui.selectedNodeId)
  const selectedEdgeId = useAppSelector((state) => state.ui.selectedEdgeId)
  return useMemo(() => {
    const upstream: Hop[] = []
    const downstream: Hop[] = []
    const nodes = new Map(process?.nodes.map((node) => [node.id, node]))
    for (const edge of process?.connections ?? []) {
      const source = nodes.get(edge.sourceId)
      const target = nodes.get(edge.targetId)
      if (!source || !target) continue
      if (selectedNodeId === edge.targetId || selectedEdgeId === edge.id)
        upstream.push({ edge, node: source })
      if (selectedNodeId === edge.sourceId || selectedEdgeId === edge.id)
        downstream.push({ edge, node: target })
    }
    return { upstream, downstream, selectedNodeId, selectedEdgeId }
  }, [process?.connections, process?.nodes, selectedNodeId, selectedEdgeId])
}
