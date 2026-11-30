import { type Cell, Edge, Graph, Node } from '@antv/x6'
import { type MutableRefObject, useEffect, useRef } from 'react'

import { scheduleInitialGraphFit } from '../canvas/graphViewport'
import type { BaseConnection, BaseNode } from '../types/flowDefinition'

export interface UseCanvasSyncOptions<
  DesignerNode extends BaseNode,
  DesignerConnection extends BaseConnection,
> {
  nodes: DesignerNode[]
  connections: DesignerConnection[]
  selectedNodeId: string | null
  selectedEdgeId: string | null
  nodeToX6Cell: (node: DesignerNode) => Record<string, unknown>
  connectionToX6Edge: (connection: DesignerConnection) => Record<string, unknown>
  checkNodeChanged: (cell: Node, node: DesignerNode) => boolean
  syncNodeToCell: (cell: Node, node: DesignerNode) => void
  checkEdgeChanged: (edge: Edge, connection: DesignerConnection) => boolean
  syncEdgeToCell: (edge: Edge, connection: DesignerConnection) => void
}

export function syncGraphSelection(
  graph: Graph,
  isSyncingRef: MutableRefObject<boolean>,
  selectedCellId: string | null
): void {
  if (!selectedCellId || isSyncingRef.current) return
  const cell = graph.getCellById(selectedCellId)
  if (!cell || graph.getSelectedCells().some((selected) => selected.id === selectedCellId)) return

  isSyncingRef.current = true
  try {
    graph.resetSelection(cell)
  } finally {
    isSyncingRef.current = false
  }
}

export function useCanvasSync<
  DesignerNode extends BaseNode,
  DesignerConnection extends BaseConnection,
>(
  graphRef: MutableRefObject<Graph | null>,
  isSyncingRef: MutableRefObject<boolean>,
  options: UseCanvasSyncOptions<DesignerNode, DesignerConnection>
): void {
  const { nodes, connections, selectedNodeId, selectedEdgeId } = options

  const optionsRef = useRef(options)
  optionsRef.current = options
  const fittedGraphRef = useRef<Graph | null>(null)
  const initializedGraphRef = useRef<Graph | null>(null)

  useEffect(() => {
    const graph = graphRef.current
    if (!graph || isSyncingRef.current) return

    const {
      nodeToX6Cell,
      connectionToX6Edge,
      checkNodeChanged,
      syncNodeToCell,
      checkEdgeChanged,
      syncEdgeToCell,
    } = optionsRef.current

    isSyncingRef.current = true

    let cancelScheduledFit: (() => void) | undefined

    try {
      const selectedBefore = [...graph.getSelectedCells()]
      const graphNodes = graph.getNodes()
      const graphNodeIds = new Set(graphNodes.map((n) => n.id))

      if (nodes.length > 0 && initializedGraphRef.current !== graph) {
        initializedGraphRef.current = graph
        // Canvas gestures create cells before publishing them to state. Their
        // first position must stay at the drop point, while loaded content still fits.
        if (nodes.every((node) => graphNodeIds.has(node.id))) fittedGraphRef.current = graph
      }

      const nodeMap = new Map<string, DesignerNode>()
      nodes.forEach((n) => nodeMap.set(n.id, n))
      const contextNodeIds = new Set(nodeMap.keys())

      // Remove nodes not in state
      graphNodeIds.forEach((id) => {
        if (!contextNodeIds.has(id)) {
          const cell = graph.getCellById(id)
          if (cell) graph.removeCell(cell)
        }
      })

      // Add or update nodes
      contextNodeIds.forEach((id) => {
        const node = nodeMap.get(id)!
        if (!graphNodeIds.has(id)) {
          if (!graph.getCellById(id)) graph.addNode(nodeToX6Cell(node))
        } else {
          const cell = graph.getCellById(id)
          if (cell?.isNode()) {
            const nextCell = nodeToX6Cell(node)
            if (typeof nextCell.shape === 'string' && cell.shape !== nextCell.shape) {
              graph.removeCell(cell)
              graph.addNode(nextCell)
            } else if (checkNodeChanged(cell, node)) {
              syncNodeToCell(cell, node)
            }
          }
        }
      })

      const graphEdges = graph.getEdges()
      const graphEdgeIds = new Set(graphEdges.map((e) => e.id))

      const connMap = new Map<string, DesignerConnection>()
      connections.forEach((c) => {
        if (c.id) connMap.set(c.id, c)
      })
      const contextConnIds = new Set(connMap.keys())

      // Remove edges not in state
      graphEdgeIds.forEach((id) => {
        if (!contextConnIds.has(id)) {
          const cell = graph.getCellById(id)
          if (cell) graph.removeCell(cell)
        }
      })

      // Add or update edges
      contextConnIds.forEach((id) => {
        const conn = connMap.get(id)!
        if (!graphEdgeIds.has(id)) {
          graph.addEdge(connectionToX6Edge(conn))
        } else {
          const edge = graph.getCellById(id)
          if (edge?.isEdge() && checkEdgeChanged(edge, conn)) {
            syncEdgeToCell(edge, conn)
          }
        }
      })

      // X6 unselects removed cells, including incident edges. Restore only replacements,
      // without clearing the other cells in a multi-selection.
      for (const previous of selectedBefore) {
        const replacement = graph.getCellById(previous.id)
        if (replacement && replacement !== previous) graph.select(replacement)
      }
    } finally {
      isSyncingRef.current = false
    }

    if (nodes.length > 0 && fittedGraphRef.current !== graph) {
      cancelScheduledFit = scheduleInitialGraphFit(graph, () => {
        fittedGraphRef.current = graph
      })
    }

    return () => cancelScheduledFit?.()
  }, [nodes, connections, graphRef, isSyncingRef])

  // Track the actual cell, not just its ID: XML edits and undo can replace a cell
  // without changing the selected ID.
  const selectedToolCellRef = useRef<Cell | null>(null)

  useEffect(() => {
    const graph = graphRef.current
    const selectedId = selectedNodeId ?? selectedEdgeId
    const cell = graph && selectedId ? graph.getCellById(selectedId) : null
    const nextCell = cell && (selectedNodeId ? cell.isNode() : cell.isEdge()) ? cell : null

    if (selectedToolCellRef.current === nextCell) return
    selectedToolCellRef.current?.removeTools()
    selectedToolCellRef.current = nextCell

    if (!graph || !nextCell) return
    syncGraphSelection(graph, isSyncingRef, nextCell.id)

    if (nextCell.isNode()) {
      nextCell.addTools([
        {
          name: 'boundary',
          args: {
            attrs: {
              fill: '#1677ff',
              stroke: '#1677ff',
              'stroke-width': 2,
              'fill-opacity': 0.1,
            },
          },
        },
      ])
    } else {
      nextCell.addTools(['source-arrowhead', 'target-arrowhead'])
    }
  }, [nodes, connections, graphRef, isSyncingRef, selectedNodeId, selectedEdgeId])

  useEffect(
    () => () => {
      selectedToolCellRef.current?.removeTools()
      selectedToolCellRef.current = null
    },
    []
  )
}
