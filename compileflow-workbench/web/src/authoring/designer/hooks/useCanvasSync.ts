import { type Cell, Edge, type EdgeToolNativeItem, Graph, Node } from '@antv/x6'
import { type MutableRefObject, useEffect, useRef } from 'react'

import type { BaseConnection, BaseNode } from '@/shared/processes/types/flowDefinition'

import { scheduleInitialGraphFit } from '../canvas/graphViewport'
import type { GraphViewport } from '../store/documentPresentation'

const VERTEX_TOOL: EdgeToolNativeItem<'vertices'> = {
  name: 'vertices',
  args: {
    modifiers: 'shift',
    snapRadius: 10,
    removeRedundancies: false,
    stopPropagation: true,
    attrs: {
      r: 6,
      fill: 'var(--color-primary)',
      stroke: 'var(--color-bg-container)',
      'stroke-width': 2,
      cursor: 'move',
    },
    processHandle: (handle) => {
      handle.on('remove', ({ e }) => e.stopPropagation())
    },
  },
}

export interface UseCanvasSyncOptions<
  DesignerNode extends BaseNode,
  DesignerConnection extends BaseConnection,
> {
  nodes: DesignerNode[]
  connections: DesignerConnection[]
  selectedNodeId: string | null
  selectedEdgeId: string | null
  connectionScope?: string | null
  initialViewport?: GraphViewport | null
  viewportVisible?: boolean
  onViewportInitialized?: () => void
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

// Cache by actual X6 cell identity, never by ID alone. Redux/Immer preserves
// references to unchanged canonical records. A live cell change invalidates
// the cached record, even if the next model edit changes a different cell.
const MODEL_CELL_KEYS = new Set([
  'shape',
  'position',
  'size',
  'data',
  'source',
  'target',
  'vertices',
  'labels',
])

type SyncedRecords = WeakMap<Cell, BaseNode | BaseConnection>

function useSyncedRecords(graphRef: MutableRefObject<Graph | null>) {
  const records = useRef<SyncedRecords>(new WeakMap())
  useEffect(() => {
    const graph = graphRef.current
    const cache = new WeakMap<Cell, BaseNode | BaseConnection>()
    records.current = cache
    if (!graph) return
    const invalidate = ({ cell, key }: { cell: Cell; key: string }) => {
      if (MODEL_CELL_KEYS.has(key)) cache.delete(cell)
    }
    graph.on('cell:change:*', invalidate)
    return () => {
      graph.off('cell:change:*', invalidate)
      records.current = new WeakMap()
    }
  }, [graphRef])
  return records
}

function syncCanonicalNode<N extends BaseNode, C extends BaseConnection>(
  graph: Graph,
  node: N,
  records: SyncedRecords,
  options: UseCanvasSyncOptions<N, C>
) {
  const cell = graph.getCellById(node.id)
  if (cell?.isNode() && records.get(cell) === node) return
  const next = options.nodeToX6Cell(node)
  if (!cell) {
    graph.addNode(next)
  } else if (cell.isNode()) {
    if (typeof next.shape === 'string' && cell.shape !== next.shape) {
      graph.removeCell(cell)
      graph.addNode(next)
    } else {
      const previous = records.get(cell) as N | undefined
      // The visual predicate only covers rendered hints. Keep the complete
      // canonical properties current for graph operations, imports and undo.
      if (
        !previous ||
        previous.properties !== node.properties ||
        options.checkNodeChanged(cell, node)
      ) {
        options.syncNodeToCell(cell, node)
      }
    }
  }
  const current = graph.getCellById(node.id)
  if (current?.isNode()) records.set(current, node)
}

function syncCanonicalEdge<N extends BaseNode, C extends BaseConnection>(
  graph: Graph,
  connection: C,
  records: SyncedRecords,
  options: UseCanvasSyncOptions<N, C>
) {
  const edge = graph.getCellById(connection.id)
  if (edge?.isEdge() && records.get(edge) === connection) return
  if (!edge) graph.addEdge(options.connectionToX6Edge(connection))
  else if (edge.isEdge() && options.checkEdgeChanged(edge, connection))
    options.syncEdgeToCell(edge, connection)
  const current = graph.getCellById(connection.id)
  if (current?.isEdge()) records.set(current, connection)
}

function reconcileCanonicalGraph<N extends BaseNode, C extends BaseConnection>(
  graph: Graph,
  graphNodeIds: ReadonlySet<string>,
  selectedBefore: readonly Cell[],
  records: SyncedRecords,
  options: UseCanvasSyncOptions<N, C>
) {
  const { nodes, connections } = options
  const contextNodeIds = new Set(nodes.map((node) => node.id))
  const graphEdges = graph.getEdges()

  const contextConnIds = new Set(connections.map((connection) => connection.id))

  // Remove edges not in state.
  for (const edge of graphEdges) {
    if (!contextConnIds.has(edge.id)) graph.removeCell(edge)
  }

  // IDs may change kind when XML is applied. Free conflicting nodes before
  // adding edges, but retain other obsolete nodes until edges are reattached.
  for (const id of graphNodeIds) {
    if (contextConnIds.has(id)) {
      const node = graph.getCellById(id)
      if (node?.isNode()) graph.removeCell(node)
    }
  }
  for (const node of nodes) syncCanonicalNode(graph, node, records, options)

  // Keep structural reconciliation even for unchanged model references:
  // X6 can replace or cascade-remove a cell when a node's type changes.
  for (const connection of connections) {
    if (connection.id) syncCanonicalEdge(graph, connection, records, options)
  }

  // Remove obsolete nodes only after retained edges have been reattached.
  // X6 otherwise cascades removal of edges and can leave duplicate SVG views
  // when an atomic edit (such as undo of edge insertion) reuses an edge ID.
  graphNodeIds.forEach((id) => {
    if (!contextNodeIds.has(id)) {
      const cell = graph.getCellById(id)
      if (cell?.isNode()) graph.removeCell(cell)
    }
  })

  // X6 unselects removed cells, including incident edges. Restore only replacements,
  // without clearing the other cells in a multi-selection.
  for (const previous of selectedBefore) {
    const replacement = graph.getCellById(previous.id)
    if (replacement && replacement !== previous && replacement.isNode() === previous.isNode())
      graph.select(replacement)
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
  const { nodes, connections, selectedNodeId, selectedEdgeId, viewportVisible = true } = options

  const { connectionScope } = options
  const previousScope = useRef(connectionScope)
  const optionsRef = useRef(options)
  optionsRef.current = options
  const fittedGraphRef = useRef<Graph | null>(null)
  const initializedGraphRef = useRef<Graph | null>(null)
  const syncedRecords = useSyncedRecords(graphRef)

  useEffect(() => {
    const graph = graphRef.current
    if (!graph || isSyncingRef.current) return

    const records = syncedRecords.current

    isSyncingRef.current = true

    let cancelScheduledFit: (() => void) | undefined

    try {
      if (previousScope.current !== connectionScope) {
        previousScope.current = connectionScope
        // Drop old graph-only multi-selections too. Only Redux can establish
        // which TBBPM transition still belongs to the selected branch.
        const stale = graph
          .getSelectedCells()
          .filter((cell) => cell.isEdge() && cell.id !== optionsRef.current.selectedEdgeId)
        if (stale.length) graph.unselect(stale)
      }
      const selectedBefore = [...graph.getSelectedCells()]
      const graphNodes = graph.getNodes()
      const graphNodeIds = new Set(graphNodes.map((n) => n.id))

      if (nodes.length > 0 && initializedGraphRef.current !== graph) {
        initializedGraphRef.current = graph
        // Canvas gestures create cells before publishing them to state. Their
        // first position must stay at the drop point, while loaded content still fits.
        if (nodes.every((node) => graphNodeIds.has(node.id))) {
          fittedGraphRef.current = graph
          optionsRef.current.onViewportInitialized?.()
        }
      }

      reconcileCanonicalGraph(graph, graphNodeIds, selectedBefore, records, optionsRef.current)
    } finally {
      isSyncingRef.current = false
    }

    if (viewportVisible && nodes.length > 0 && fittedGraphRef.current !== graph) {
      cancelScheduledFit = scheduleInitialGraphFit(
        graph,
        () => {
          fittedGraphRef.current = graph
          optionsRef.current.onViewportInitialized?.()
        },
        optionsRef.current.initialViewport
      )
    }

    return () => cancelScheduledFit?.()
  }, [nodes, connections, connectionScope, graphRef, isSyncingRef, syncedRecords, viewportVisible])

  // Track cell identity across XML edits and undo. The Selection plugin owns
  // node outlines; selected edges expose endpoint and vertex controls.
  const selectedCellRef = useRef<Cell | null>(null)

  useEffect(() => {
    const graph = graphRef.current
    const selectedId = selectedNodeId ?? selectedEdgeId
    const cell = graph && selectedId ? graph.getCellById(selectedId) : null
    const nextCell = cell && (selectedNodeId ? cell.isNode() : cell.isEdge()) ? cell : null

    const previous = selectedCellRef.current
    if (previous === nextCell) return
    if (previous?.isEdge()) previous.removeTools()
    selectedCellRef.current = nextCell

    if (!graph || !nextCell) return
    syncGraphSelection(graph, isSyncingRef, nextCell.id)

    if (nextCell.isEdge()) {
      nextCell.addTools(['source-arrowhead', 'target-arrowhead', VERTEX_TOOL])
    }
  }, [nodes, connections, graphRef, isSyncingRef, selectedNodeId, selectedEdgeId])

  useEffect(
    () => () => {
      const previous = selectedCellRef.current
      if (previous?.isEdge()) previous.removeTools()
      selectedCellRef.current = null
    },
    []
  )
}
